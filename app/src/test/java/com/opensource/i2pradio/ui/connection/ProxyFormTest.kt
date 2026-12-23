package com.opensource.i2pradio.ui.connection

import com.opensource.i2pradio.R
import com.opensource.i2pradio.data.ProxyAuthType
import com.opensource.i2pradio.data.ProxyProtocol
import com.opensource.i2pradio.net.ProxySettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProxyFormTest {
    private val saved = ProxySettings("192.168.1.20", 1080, "SOCKS5", "me", "secret", "DIGEST", 45)
    private val form = ProxyForm(ProxyProtocol.SOCKS5, "192.168.1.20", "1080", "me", "secret", ProxyAuthType.DIGEST, "45")

    @Test
    fun whatIsStoredComesBackUnchanged() {
        assertEquals(form, ProxyForm.of(saved))
        assertEquals(saved, ProxyForm.of(saved).settings())
    }

    @Test
    fun withoutAProxyTheFormIsEmptyWhateverElseIsStored() {
        assertEquals(ProxyForm(), ProxyForm.of(NO_PROXY))
        // The protocol that is read when nothing was ever stored.
        assertEquals(ProxyForm(), ProxyForm.of(ProxySettings(port = 8080, protocol = "HTTPS")))
    }

    @Test
    fun errorsNameWhatIsWrong() {
        assertEquals(emptyMap<ProxyField, Int>(), form.errors())
        assertEquals(mapOf(ProxyField.HOST to R.string.error_proxy_host_required), form.copy(host = " ").errors())
        for (port in listOf("", "0", "65536", "-1", "80a", "99999999999"))
            assertEquals(port, mapOf(ProxyField.PORT to R.string.error_proxy_port_invalid), form.copy(port = port).errors())
        for (timeout in listOf("0", "3601", "-5", "x", "99999999999"))
            assertEquals(timeout, mapOf(ProxyField.TIMEOUT to R.string.conn_timeout_invalid), form.copy(timeout = timeout).errors())
    }

    @Test
    fun spacesAroundAreNotStoredAndNoTimeoutIsTheUsualOne() {
        val typed = form.copy(host = " 192.168.1.20 ", port = " 1080", timeout = "")
        assertEquals(emptyMap<ProxyField, Int>(), typed.errors())
        assertEquals(saved.copy(connectionTimeoutSeconds = 30), typed.settings())
    }

    @Test
    fun onlyWaysToLogInThatAreInEffectCanBeChosen() {
        // Sent as Basic, see StreamHttpClientTest.
        assertEquals(ProxyAuthType.BASIC, ProxyAuthType.NONE.inEffect)
        assertEquals(LOGIN_WAYS, LOGIN_WAYS.map { it.inEffect })
        assertEquals(LOGIN_WAYS.size, LOGIN_WAYS.map { it.label }.toSet().size)
        for (protocol in listOf(ProxyProtocol.HTTP, ProxyProtocol.HTTPS)) {
            assertFalse(asksForLoginWay(protocol, "", ""))
            assertTrue(asksForLoginWay(protocol, "me", ""))
            assertTrue(asksForLoginWay(protocol, "", "secret"))
        }
        for (protocol in listOf(ProxyProtocol.SOCKS4, ProxyProtocol.SOCKS5)) assertFalse(asksForLoginWay(protocol, "me", "secret"))
    }

    @Test
    fun theLoginIsNotPrinted() {
        assertFalse("secret" in form.toString() || "me" in form.toString())
    }
}
