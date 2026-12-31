package com.opensource.i2pradio.net

import com.opensource.i2pradio.data.ProxyAuthType
import com.opensource.i2pradio.data.ProxyProtocol
import com.opensource.i2pradio.data.ProxyType
import com.opensource.i2pradio.utils.DigestAuthenticator
import okhttp3.Credentials
import okhttp3.Dns
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import java.io.IOException
import java.net.Authenticator
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.PasswordAuthentication
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import java.net.UnknownHostException

/** Turns a [StreamRoute] into OkHttp settings. The only code that does so. */
object StreamHttpClient {

    /**
     * Keeps DNS inside the SOCKS proxy: OkHttp gets a placeholder address, so
     * the name is never looked up on this device.
     */
    private val SOCKS_DNS = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> =
            listOf(InetAddress.getByAddress(hostname, byteArrayOf(0, 0, 0, 0)))
    }

    /**
     * A direct stream can still lead to a hidden service through a redirect or an
     * HLS playlist. Those names must not be sent to the network's DNS server.
     */
    private val CLEARNET_ONLY_DNS = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            if (StreamRouter.isHiddenServiceHost(hostname)) {
                throw UnknownHostException("Hidden service host refused on a direct connection")
            }
            return Dns.SYSTEM.lookup(hostname)
        }
    }

    /**
     * If Android itself has a proxy, OkHttp gives it every name and never asks [CLEARNET_ONLY_DNS].
     * With no proxy for a hidden service, that is asked again and refuses.
     */
    private val CLEARNET_ONLY_PROXIES = object : ProxySelector() {
        override fun select(uri: URI?): List<Proxy> {
            val host = uri?.host
            if (host == null || StreamRouter.isHiddenServiceHost(host)) return listOf(Proxy.NO_PROXY)
            // Asked for anew: Android replaces it when its settings change.
            return getDefault()?.select(uri).orEmpty().ifEmpty { listOf(Proxy.NO_PROXY) }
        }

        override fun connectFailed(uri: URI?, address: SocketAddress?, failure: IOException?) {
            getDefault()?.connectFailed(uri, address, failure)
        }
    }

    /**
     * If the proxy does not answer, Android 7 throws a NullPointerException where
     * others throw an IOException. OkHttp lets it end the app.
     */
    private val SOCKS_FAILURES = Interceptor { chain ->
        try {
            chain.proceed(chain.request())
        } catch (e: NullPointerException) {
            if (e.stackTrace.none { it.className == "java.net.SocksSocketImpl" }) throw e
            throw IOException("SOCKS proxy cannot be reached", e)
        }
    }

    /**
     * OkHttp names a thread after the server while it waits for that, and Android writes the names of all
     * threads into its report if the app hangs. OkHttp puts back the name from before.
     */
    private val NAMELESS = Interceptor { chain ->
        // A call that is not queued runs on a thread of the app, which has a name of its own
        Thread.currentThread().run { if (name.startsWith("OkHttp ")) name = "OkHttp" }
        chain.proceed(chain.request())
    }

    /** With HTTP/2 a thread has the name of the server as long as the connection is there, and nothing can change that. */
    @Volatile var hidesServers: () -> Boolean = { false }

    private fun OkHttpClient.Builder.nameless() = apply {
        interceptors().add(0, NAMELESS)
        if (hidesServers()) protocols(listOf(Protocol.HTTP_1_1))
    }

    /** @throws IllegalStateException for a blocked route: there is no client for it. */
    fun apply(builder: OkHttpClient.Builder, route: StreamRoute): OkHttpClient.Builder {
        when (route) {
            is StreamRoute.Blocked -> throw IllegalStateException("No client for a blocked route: ${route.reason}")
            is StreamRoute.Direct -> builder.dns(CLEARNET_ONLY_DNS).proxySelector(CLEARNET_ONLY_PROXIES)
            is StreamRoute.Proxied -> applyProxy(builder, route)
        }
        return builder.nameless()
    }

    /** A client that fails every request, for callers that must always have one. */
    fun blocked(): OkHttpClient = OkHttpClient.Builder().nameless()
        .addInterceptor { throw IOException("Stream blocked: no permitted route") }
        .build()

    private fun applyProxy(builder: OkHttpClient.Builder, route: StreamRoute.Proxied) {
        val settings = route.proxy
        val javaType = when (route.type) {
            ProxyType.TOR -> Proxy.Type.SOCKS
            ProxyType.I2P -> Proxy.Type.HTTP
            ProxyType.CUSTOM -> ProxyProtocol.fromString(settings.protocol).toJavaProxyType()
            ProxyType.NONE -> throw IllegalStateException("Proxied route without a proxy type")
        }
        // Unresolved: this also runs on the main thread, and OkHttp looks the proxy up when it connects.
        builder.proxy(Proxy(javaType, InetSocketAddress.createUnresolved(settings.host, settings.port)))
        if (javaType == Proxy.Type.SOCKS) {
            builder.dns(SOCKS_DNS)
            builder.addInterceptor(SOCKS_FAILURES)
        }
        if (!settings.hasLogin) return

        if (javaType == Proxy.Type.SOCKS) {
            SocksLogin.install()
            builder.addInterceptor { chain -> SocksLogin.with(settings) { chain.proceed(chain.request()) } }
        } else {
            // OkHttp keeps Proxy-Authorization when it follows a redirect. An https
            // request travels in a tunnel, so the radio server would get the login
            // and not the proxy. The CONNECT request is separate and unaffected.
            builder.addNetworkInterceptor { chain ->
                val request = chain.request()
                chain.proceed(
                    if (request.isHttps) request.newBuilder().removeHeader("Proxy-Authorization").build()
                    else request
                )
            }
            builder.proxyAuthenticator { _, response ->
                when {
                    wasRefused(response) -> null
                    ProxyAuthType.fromString(settings.authType) == ProxyAuthType.DIGEST ->
                        DigestAuthenticator.authenticate(response, settings.username, settings.password)
                    else -> response.request.newBuilder()
                        .header("Proxy-Authorization", Credentials.basic(settings.username, settings.password))
                        .build()
                }
            }
        }
    }

    /**
     * Whether the login was already tried for this very request. After a redirect OkHttp still sends
     * the one of the address before, and a Digest login is only good for one address.
     */
    private fun wasRefused(response: Response): Boolean {
        if (response.request.header("Proxy-Authorization") == null) return false
        if (response.request.method == "CONNECT") return true
        val before = response.priorResponse ?: return true
        return before.code == 407 && before.request.url == response.request.url
    }

    /**
     * OkHttp leaves the SOCKS handshake to java.net.Socket, which asks the
     * process-wide [Authenticator] for the login. OkHttp connects on the thread
     * that runs the interceptors, so the login is held per thread and only
     * offered to the proxy it belongs to.
     */
    private object SocksLogin : Authenticator() {
        private val current = ThreadLocal<ProxySettings>()

        fun install() = setDefault(this)

        fun <T> with(settings: ProxySettings, block: () -> T): T {
            val previous = current.get()
            current.set(settings)
            try {
                return block()
            } finally {
                if (previous == null) current.remove() else current.set(previous)
            }
        }

        override fun getPasswordAuthentication(): PasswordAuthentication? {
            val login = current.get() ?: return null
            if (requestingProtocol != "SOCKS5" || requestingPort != login.port ||
                !requestingHost.equals(login.host, ignoreCase = true)
            ) return null
            return PasswordAuthentication(login.username, login.password.toCharArray())
        }
    }
}
