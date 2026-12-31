package com.opensource.i2pradio.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.opensource.i2pradio.MainActivity
import com.opensource.i2pradio.R
import com.opensource.i2pradio.ui.connection.ConnectionModel
import com.opensource.i2pradio.ui.connection.ConnectionPage
import com.opensource.i2pradio.ui.connection.ConnectionPages
import com.opensource.i2pradio.ui.library.LibraryModel
import com.opensource.i2pradio.ui.schedule.ScheduleModel
import com.opensource.i2pradio.ui.settings.PrivacyModel
import com.opensource.i2pradio.ui.settings.PrivacyPart
import com.opensource.i2pradio.ui.settings.SettingsModel
import com.opensource.i2pradio.ui.settings.SettingsPage
import com.opensource.i2pradio.ui.settings.SettingsPages
import com.opensource.i2pradio.ui.settings.Work
import com.opensource.i2pradio.ui.settings.Working
import com.opensource.i2pradio.ui.shell.Place
import com.opensource.i2pradio.ui.state.RadioStates
import com.opensource.i2pradio.ui.theme.Look
import com.opensource.i2pradio.ui.theme.RadioTheme
import kotlinx.coroutines.launch

/** The place of the settings: their list and pages, see [SettingsPages], and over them the pages about the connection. */
class SettingsFragment : Fragment(R.layout.fragment_settings), Place {
    private val pages: SettingsModel by activityViewModels()
    private val privacy: PrivacyModel by activityViewModels()
    private val connections: ConnectionModel by activityViewModels()
    private val schedules: ScheduleModel by activityViewModels()
    private val library: LibraryModel by activityViewModels()

    private val scroll get() = connections.scroll ?: pages.scroll
    override val scrolledBy get() = scroll.value
    override val canGoBack get() = connections.page != null || pages.page != null
    override val hidesDock get() = connections.page != null || pages.page?.hidesDock == true
    override val isSecret get() = connections.page == null && pages.page?.isSecret == true
    override fun goBack() = connections.goBack() || pages.goBack()
    override fun scrollToTop() {
        viewLifecycleOwner.lifecycleScope.launch { scroll.scrollTo(0) }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val view = super.onCreateView(inflater, container, savedInstanceState)!!
        openRequestedSection()
        showPages(view)
        return view
    }

    private fun showPages(view: View) {
        val screen = requireActivity() as MainActivity
        val look = Look.stored(screen)
        val states = RadioStates.get(screen)
        fun show(id: Int, content: @Composable () -> Unit) = view.findViewById<ComposeView>(id).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent { RadioTheme(look, content = content) }
        }
        val settings = show(R.id.settingsPages) {
            val route by states.route.collectAsStateWithLifecycle()
            val playback by states.playback.collectAsStateWithLifecycle()
            val alarms by screen.alarms.items.collectAsStateWithLifecycle()
            SettingsPages(
                pages, privacy, schedules, screen, route, library.page?.stations, playback.sleepEndsAt, screen.recordingFolderName(),
                alarms.orEmpty().mapNotNull { it.next }.minOrNull(), !alarms.isNullOrEmpty(), screen::openAlarms, connections::openRules
            )
            // Whatever is on the screen: the library can't be used now.
            privacy.work?.let { if (it != Work.CHECKING) Working(it, library.page?.stations?.size) }
        }
        val connection = show(R.id.connectionPages) {
            val route by states.route.collectAsStateWithLifecycle()
            val playback by states.playback.collectAsStateWithLifecycle()
            ConnectionPages(connections, route, playback.phase.active, screen::doAboutTor, screen::openRoute)
        }
        // Not as an effect of the page: this changes views and the window, and belongs on the main thread whoever runs the page.
        viewLifecycleOwner.lifecycleScope.launch {
            snapshotFlow { listOf(scrolledBy, canGoBack, hidesDock, isSecret) }.collect { screen.placeChanged() }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            snapshotFlow { connections.page to pages.page }.collect { (page, below) ->
                privacy.shows(below)
                // What is covered can neither be touched nor read aloud.
                settings.visibility = if (page == null) View.VISIBLE else View.INVISIBLE
                connection.visibility = if (page == null) View.GONE else View.VISIBLE
                if (page != ConnectionPage.PROXY) WindowCompat.getInsetsController(screen.window, connection).hide(WindowInsetsCompat.Type.ime())
            }
        }
    }

    /** Whoever comes next must not find a password. */
    override fun onStop() {
        super.onStop()
        if (!requireActivity().isChangingConfigurations) privacy.forget()
    }

    /**
     * If the activity's intent names a settings section, from the notification of the first
     * connection of Android Auto or from [MainActivity], open its page. The extra is taken, so
     * that this does not happen again when the screen is turned.
     */
    fun openRequestedSection() {
        val intent = activity?.intent ?: return
        val section = intent.getStringExtra(MainActivity.EXTRA_SETTINGS_SECTION) ?: return
        intent.removeExtra(MainActivity.EXTRA_SETTINGS_SECTION)
        when (section) {
            MainActivity.SETTINGS_SECTION_TOR -> connections.openRules()
            MainActivity.SETTINGS_SECTION_PROXY -> connections.openProxy()
            else -> connections.leave()
        }
        when (section) {
            MainActivity.SETTINGS_SECTION_ANDROID_AUTO -> pages.open(SettingsPage.ANDROID_AUTO)
            MainActivity.SETTINGS_SECTION_APPEARANCE -> pages.open(SettingsPage.APPEARANCE)
            MainActivity.SETTINGS_SECTION_RECORDINGS -> pages.open(SettingsPage.RECORDINGS)
            MainActivity.SETTINGS_SECTION_PRIVACY -> openPrivacy(PrivacyPart.CONTACTS)
            MainActivity.SETTINGS_SECTION_RECOVERY -> pages.open(SettingsPage.RECOVERY)
            MainActivity.SETTINGS_SECTION_FINGER -> pages.open(SettingsPage.FINGER)
            MainActivity.SETTINGS_SECTION_ENCRYPTION -> pages.open(SettingsPage.ENCRYPT)
            MainActivity.SETTINGS_SECTION_HISTORY -> openPrivacy(PrivacyPart.HISTORY)
        }
    }

    private fun openPrivacy(part: PrivacyPart) {
        pages.wanted = part
        pages.open(SettingsPage.PRIVACY)
    }
}
