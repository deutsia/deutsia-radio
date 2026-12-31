package com.opensource.i2pradio.ui.browse

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.opensource.i2pradio.MainActivity
import com.opensource.i2pradio.data.RadioDatabase
import com.opensource.i2pradio.ui.library.LibraryModel
import com.opensource.i2pradio.ui.parts.LocalLogoRoute
import com.opensource.i2pradio.ui.shell.Place
import com.opensource.i2pradio.ui.state.RadioStates
import com.opensource.i2pradio.ui.theme.Look
import com.opensource.i2pradio.ui.theme.RadioTheme
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** The place of the directories. What it shows is [BrowseScreen]. */
class BrowseFragment : Fragment(), Place {
    private val model: BrowseViewModel by activityViewModels()
    private val library: LibraryModel by activityViewModels()
    private val shown: LazyListState
        get() = when (model.page) {
            null -> model.list
            BrowsePage.PLACES -> model.placeList
            BrowsePage.PLAYED -> model.playedList
        }

    override val scrolledBy get() = shown.run { if (firstVisibleItemIndex > 0) Int.MAX_VALUE else firstVisibleItemScrollOffset }
    override val canGoBack get() = model.canGoBack
    override fun goBack() = model.goBack()
    override fun find(words: String) = model.find(words)
    override fun scrollToTop() {
        viewLifecycleOwner.lifecycleScope.launch { shown.scrollToItem(0) }
    }

    override fun onResume() {
        super.onResume()
        // Only the place that is seen is resumed, so nothing is asked for before Browse is opened. After the login it is resumed again.
        if (!RadioDatabase.isLocked(requireContext())) model.lists.start()
    }

    override fun onPause() {
        super.onPause()
        // An answer that comes later must not start a station in another place or while the app is away.
        if (!requireActivity().isChangingConfigurations) model.endSurprise()
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val screen = requireActivity() as MainActivity
        val states = RadioStates.get(screen)
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { states.playback.map { it.station?.streamUrl }.distinctUntilChanged().collect { model.hear(it) } }
                launch { states.route.map { it.torBeside }.distinctUntilChanged().collect {
                    // Before the login nothing is asked for.
                    if (it && !RadioDatabase.isLocked(screen)) model.torRunsBeside()
                } }
                states.route.map { it.directoryRoute }.distinctUntilChanged().collect { model.follow(it) }
            }
        }
        return ComposeView(screen).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                RadioTheme(remember { Look.stored(screen) }) {
                    val route by states.route.collectAsStateWithLifecycle()
                    val playback = states.playback.collectAsStateWithLifecycle()
                    LaunchedEffect(Unit) { snapshotFlow { scrolledBy to canGoBack }.collect { screen.placeChanged() } }
                    CompositionLocalProvider(LocalLogoRoute provides route.inputs) {
                        BrowseScreen(model, library, screen, playback, route)
                    }
                }
            }
        }
    }
}
