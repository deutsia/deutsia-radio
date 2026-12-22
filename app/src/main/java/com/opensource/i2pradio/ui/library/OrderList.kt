package com.opensource.i2pradio.ui.library

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.opensource.i2pradio.R
import com.opensource.i2pradio.ui.parts.Glyph
import com.opensource.i2pradio.ui.parts.PrimaryButton
import com.opensource.i2pradio.ui.parts.RadioIcons
import com.opensource.i2pradio.ui.parts.RowAction
import com.opensource.i2pradio.ui.parts.StationRow
import com.opensource.i2pradio.ui.state.RouteUiState
import com.opensource.i2pradio.ui.theme.RadioText
import com.opensource.i2pradio.ui.theme.RadioTheme
import com.opensource.i2pradio.ui.theme.RadioType
import com.opensource.i2pradio.ui.theme.radioString

/** "3 of 12" */
@Composable
internal fun placeOf(at: Int, count: Int) = radioString(R.string.player_position, (at + 1).toString(), count.toString())

/** The row under the finger. The others make room for it as it passes their middle. */
private class Moving(private val list: LazyListState, private val move: (Int, Int) -> Unit, private val placeOf: (Long) -> Int) {
    var id by mutableStateOf<Long?>(null)
        private set

    /** Where the upper edge of the row belongs, in the list. */
    private var top by mutableFloatStateOf(0f)

    private fun row(id: Long?) = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == id }

    fun start(id: Long) {
        top = row(id)?.offset?.toFloat() ?: return
        this.id = id
    }

    fun drag(by: Float) {
        if (id == null) return
        top += by
        settle()
    }

    fun end() {
        id = null
    }

    /** How far the row is from the place that it has in the list now. */
    fun shift(id: Long): Float = if (id != this.id) 0f else row(id)?.let { top - it.offset } ?: 0f

    private fun settle() {
        val me = row(id) ?: return
        // The last move is not on the screen yet.
        if (placeOf(me.key as Long) != me.index) return
        val rows = list.layoutInfo.visibleItemsInfo
        val to = rows.lastOrNull { it.index > me.index && top + me.size > it.offset + it.size / 2 }
            ?: rows.firstOrNull { it.index < me.index && top < it.offset + it.size / 2 } ?: return
        // Or the list would follow the row that it began with.
        if (minOf(me.index, to.index) <= list.firstVisibleItemIndex) {
            list.requestScrollToItem(list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset)
        }
        move(me.index, to.index)
    }

    /** At the upper and lower edge the list goes on by itself. */
    suspend fun scrollAtTheEdges(edge: Float) {
        while (id != null) {
            withFrameNanos {}
            val me = row(id) ?: continue
            val above = list.layoutInfo.viewportStartOffset + edge - top
            val below = top + me.size - (list.layoutInfo.viewportEndOffset - edge)
            val by = if (above > 0) -above else if (below > 0) below else continue
            list.scrollBy((by / 4).coerceIn(-edge / 2, edge / 2))
            settle()
        }
    }
}

@Composable
internal fun OrderList(model: LibraryModel, onRadio: OnRadio, route: RouteUiState, list: LazyListState) {
    val stations = model.order ?: return
    val moving = remember(list) {
        Moving(list, model::move) { id -> model.order.orEmpty().indexOfFirst { it.id == id } }
    }
    val drop = {
        moving.end()
        model.saveOrder()
    }
    val edge = with(LocalDensity.current) { 48.dp.toPx() }
    LaunchedEffect(moving.id) { if (moving.id != null) moving.scrollAtTheEdges(edge) }
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(start = 20.dp, end = 12.dp, top = 6.dp, bottom = 8.dp),
            Arrangement.spacedBy(12.dp), Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                RadioText(radioString(R.string.lib_your_order), Modifier.semantics { heading() }, RadioType.heading)
                RadioText(radioString(R.string.lib_order_follow), style = RadioType.meta, color = RadioTheme.colors.ink2)
            }
            PrimaryButton(radioString(R.string.lib_done), model::endOrder)
        }
        // Where the arrows have put a station is only seen, so it is said too.
        var moved by remember { mutableStateOf<Long?>(null) }
        val at = stations.indexOfFirst { it.id == moved }
        val said = if (at < 0) "" else stations[at].name + radioString(R.string.list_separator) + placeOf(at, stations.size)
        Box(Modifier.size(1.dp).testTag("moved").semantics { liveRegion = LiveRegionMode.Polite; contentDescription = said })
        val up = radioString(R.string.lib_move_up)
        val down = radioString(R.string.lib_move_down)
        LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("order"), list, PaddingValues(top = 4.dp, bottom = 20.dp)) {
            itemsIndexed(stations, { _, it -> it.id }) { at, station ->
                val lifted = moving.id == station.id
                StationRow(
                    station, wayOf(station, onRadio, route), null,
                    // Always the same parts: a gesture ends when its modifier is made anew.
                    Modifier.animateItem(null, if (lifted) null else spring(stiffness = Spring.StiffnessMediumLow, visibilityThreshold = IntOffset.VisibilityThreshold), null)
                        .zIndex(if (lifted) 1f else 0f)
                        .graphicsLayer {
                            translationY = moving.shift(station.id)
                            scaleX = if (lifted) 1.015f else 1f
                            scaleY = scaleX
                        }
                        .pointerInput(station.id) {
                            detectDragGesturesAfterLongPress(
                                { moving.start(station.id) }, { drop() }, { drop() }, { change, by -> change.consume(); moving.drag(by.y) }
                            )
                        },
                    now = onRadio.nowOf(station), about = "", lifted = lifted, state = placeOf(at, stations.size), wholeName = true,
                    actions = listOf(
                        RowAction(up, RadioIcons.arrowUp, enabled = at > 0) { model.moveBy(station.id, -1); moved = station.id },
                        RowAction(down, RadioIcons.arrowDown, enabled = at < stations.lastIndex) { model.moveBy(station.id, 1); moved = station.id }
                    ),
                    lead = {
                        Box(
                            Modifier.size(40.dp, 52.dp).testTag("handle").pointerInput(station.id) {
                                detectVerticalDragGestures(
                                    { moving.start(station.id) }, { drop() }, { drop() }, { change, by -> change.consume(); moving.drag(by) }
                                )
                            },
                            Alignment.Center
                        ) { Glyph(RadioIcons.grip, 22.dp, RadioTheme.colors.ink2) }
                    }
                )
            }
        }
    }
}
