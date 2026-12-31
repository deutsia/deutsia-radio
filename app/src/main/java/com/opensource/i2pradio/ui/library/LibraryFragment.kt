package com.opensource.i2pradio.ui.library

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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.opensource.i2pradio.MainActivity
import com.opensource.i2pradio.ui.parts.LocalLogoRoute
import com.opensource.i2pradio.ui.shell.Place
import com.opensource.i2pradio.ui.state.RadioStates
import com.opensource.i2pradio.ui.theme.Look
import com.opensource.i2pradio.ui.theme.RadioTheme
import kotlinx.coroutines.launch

/** The place of the library. What it shows is [LibraryScreen]. */
class LibraryFragment : Fragment(), Place {
    private val model: LibraryModel by activityViewModels()
    private val list get() = model.list
    private val shown: LazyListState get() = if (model.order != null) model.orderList else list

    override val scrolledBy get() = shown.run { if (firstVisibleItemIndex > 0) Int.MAX_VALUE else firstVisibleItemScrollOffset }
    override val canGoBack get() = model.canGoBack
    override val hidesDock get() = model.selected != null
    override fun goBack() = model.goBack()
    override fun scrollToTop() {
        viewLifecycleOwner.lifecycleScope.launch { shown.scrollToItem(0) }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val screen = requireActivity() as MainActivity
        val states = RadioStates.get(screen)
        return ComposeView(screen).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                RadioTheme(remember { Look.stored(screen) }) {
                    val route by states.route.collectAsStateWithLifecycle()
                    val alarms by screen.alarms.items.collectAsStateWithLifecycle()
                    val playback = states.playback.collectAsStateWithLifecycle()
                    LaunchedEffect(Unit) { snapshotFlow { Triple(scrolledBy, canGoBack, hidesDock) }.collect { screen.placeChanged() } }
                    CompositionLocalProvider(LocalLogoRoute provides route.inputs) {
                        LibraryScreen(model, screen, playback, route, list, model.orderList, alarms.orEmpty().mapNotNull { it.next }.minOrNull())
                    }
                }
            }
        }
    }
}
