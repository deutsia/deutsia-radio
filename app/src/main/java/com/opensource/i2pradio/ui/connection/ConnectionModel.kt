package com.opensource.i2pradio.ui.connection

import android.app.Application
import androidx.compose.foundation.ScrollState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.opensource.i2pradio.net.ProxySettings
import com.opensource.i2pradio.tor.TorManager
import com.opensource.i2pradio.ui.PasswordQuestion
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.ui.state.AppRule
import com.opensource.i2pradio.util.appScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

enum class ConnectionPage { RULES, PROXY }

/** The pages about the connection. They outlive the screen when it is turned. */
class ConnectionModel(private val app: Application) : AndroidViewModel(app) {
    /** Null while the list of the settings is shown. */
    var page by mutableStateOf<ConnectionPage?>(null)
        private set
    private var rulesScroll = ScrollState(0)
    private var proxyScroll = ScrollState(0)
    val scroll get() = when (page) {
        null -> null
        ConnectionPage.RULES -> rulesScroll
        ConnectionPage.PROXY -> proxyScroll
    }

    /** What is typed. It waits here if a link leads away from its page. */
    var form by mutableStateOf(ProxyForm())
        private set
    private var began = ProxyForm()

    /** Only after somebody has tried to save or test. */
    var errors by mutableStateOf(emptyMap<ProxyField, Int>())
        private set

    /** Counted, because the page goes to the first error again with every try. */
    var tries by mutableStateOf(0)
        private set
    var asksToDiscard by mutableStateOf(false)
        private set

    var checking by mutableStateOf<Job?>(null)
        private set
    private var lastCheck by mutableStateOf<ProxyCheck?>(null)

    /** The chosen rule needs a Tor that is not there. The screen shows how to start it. */
    var missesTor by mutableStateOf(false)
        private set
    private var waiting: Job? = null

    fun openRules() {
        rulesScroll = ScrollState(0)
        page = ConnectionPage.RULES
    }

    fun openProxy() {
        proxyScroll = ScrollState(0)
        read()
        page = ConnectionPage.PROXY
    }

    /** What is stored. Not over something that was typed. */
    private fun read() {
        if (form != began) return
        began = ProxyForm.of(PreferencesHelper.getCustomProxy(app), PreferencesHelper.getCustomProxyPasswordOrNull(app))
        form = began
        errors = emptyMap()
        tries = 0
    }

    /** Only what was typed waits for the login. */
    fun libraryLocked() {
        lastCheck = null
        if (form != began) return
        began = ProxyForm()
        form = began
    }

    fun libraryOpened() {
        if (page == ConnectionPage.PROXY) read()
    }

    fun leave() {
        page = null
    }

    /** From the proxy to the rules, and from there to the list. False if that is already shown. */
    fun goBack(): Boolean {
        when (page) {
            null -> return false
            ConnectionPage.RULES -> page = null
            ConnectionPage.PROXY -> if (form == began) page = ConnectionPage.RULES else asksToDiscard = !asksToDiscard
        }
        return true
    }

    fun keepEditing() {
        asksToDiscard = false
    }

    fun discard() {
        asksToDiscard = false
        form = began
        errors = emptyMap()
        page = ConnectionPage.RULES
    }

    fun choose(rule: AppRule) {
        if (rule == AppRule.of(PreferencesHelper.getForceFlags(app))) {
            Connections.choose(app, rule)
            return
        }
        // It may be on its way without the Tor that the new rule asks for.
        checking?.cancel()
        waiting?.cancel()
        missesTor = false
        Connections.choose(app, rule)
        if (rule.usesProxy && PreferencesHelper.getCustomProxyHost(app).isBlank()) openProxy()
        if (rule.needsTor) waiting = viewModelScope.launch {
            // A Tor that runs is found at once.
            withTimeoutOrNull(2_000) { while (!TorManager.isConnected()) delay(50) }
            missesTor = !TorManager.isConnected()
        }
    }

    fun toldOfTor() {
        missesTor = false
    }

    fun change(form: ProxyForm) {
        this.form = form
        // An error goes when it is corrected. New ones wait for the next try.
        if (errors.isNotEmpty()) errors = form.errors().let { now -> errors.filter { (field, text) -> now[field] == text } }
    }

    private fun isValid(): Boolean {
        errors = form.errors()
        tries++
        return errors.isEmpty()
    }

    /** What [save] did. All else is saved even if the password could not be, and [PasswordQuestion] tells the user. */
    var passwordSaved = true
        private set

    /** False if something has to be corrected first. */
    fun save(): Boolean {
        if (!isValid()) return false
        val proxy = form.settings()
        passwordSaved = Connections.setProxy(app, proxy, keepsPassword = began.password == null && form.password.isNullOrEmpty())
        // Not in this page's scope, which can end now.
        if (!passwordSaved) appScope.launch(Dispatchers.Main) {
            PasswordQuestion.notSaved(app) {
                // If there is another proxy meanwhile, the password is not for that one
                PreferencesHelper.getCustomProxy(app).copy(password = proxy.password) != proxy || Connections.setProxy(app, proxy)
            }
        }
        began = form
        page = ConnectionPage.RULES
        return true
    }

    /** The rule stays: without a proxy it blocks, and nothing goes out directly. */
    fun clear() {
        Connections.setProxy(app, NO_PROXY)
        lastCheck = null
        began = ProxyForm()
        form = began
        errors = emptyMap()
    }

    /** Tries what is typed, before it is saved. */
    fun check() {
        if (checking != null || !isValid()) return
        // The proxy would see the IP address that the rule hides.
        if (AppRule.of(PreferencesHelper.getForceFlags(app)).needsTor) return
        val proxy = form.settings()
        checking = viewModelScope.launch {
            try {
                lastCheck = ProxyCheck.run(proxy)
            } finally {
                checking = null
            }
        }
    }

    /** What the last test said, if it was about this proxy. */
    fun checkOf(proxy: ProxySettings) = lastCheck?.takeIf { it.proxy == proxy }
    fun checkOfForm() = lastCheck?.takeIf { form.errors().isEmpty() && it.proxy == form.settings() }
}
