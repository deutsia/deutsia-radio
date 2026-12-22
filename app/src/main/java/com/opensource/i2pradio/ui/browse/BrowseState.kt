package com.opensource.i2pradio.ui.browse

import android.view.View
import android.widget.Button
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.RecyclerView
import com.opensource.i2pradio.R
import com.opensource.i2pradio.ui.TorQuickControlBottomSheet

/** What a place for stations shows. */
enum class BrowseState { LIST, TOR_BLOCKED, LOADING, ERROR, EMPTY }

/**
 * Stations that are there stay usable whatever happens to the next request. Without any,
 * the reason comes first that explains the others: a blocked request also fails, and
 * nothing is known about the result while it loads.
 */
fun browseState(hasStations: Boolean, torBlocked: Boolean, loading: Boolean, failed: Boolean): BrowseState = when {
    hasStations -> BrowseState.LIST
    torBlocked -> BrowseState.TOR_BLOCKED
    loading -> BrowseState.LOADING
    failed -> BrowseState.ERROR
    else -> BrowseState.EMPTY
}

/** Shows [BrowseState] in view_browse_state.xml, or hides [root] while there is a list or it loads. */
class BrowseStateView(private val root: View, onRetry: () -> Unit, onConnectTor: () -> Unit) {

    private val title: TextView = root.findViewById(R.id.stateTitle)
    private val message: TextView = root.findViewById(R.id.stateMessage)
    private val retryButton: Button = root.findViewById(R.id.stateRetryButton)
    private val torButton: Button = root.findViewById(R.id.stateTorButton)

    val isShown: Boolean get() = root.visibility == View.VISIBLE

    init {
        retryButton.setOnClickListener { onRetry() }
        torButton.setOnClickListener { onConnectTor() }
    }

    /**
     * @param error Why the load failed, already translated.
     * @param isSearch Whether the user can get other stations with other words or filters.
     */
    fun show(state: BrowseState, error: String?, isSearch: Boolean) {
        val text = root.context
        when (state) {
            BrowseState.LIST, BrowseState.LOADING -> Unit
            BrowseState.TOR_BLOCKED -> {
                title.setText(R.string.tor_status_tor_required)
                message.setText(R.string.tor_required_warning)
            }
            BrowseState.ERROR -> {
                title.setText(R.string.browse_load_failed)
                message.text = error
            }
            BrowseState.EMPTY -> {
                title.setText(R.string.browse_no_results)
                message.text = if (isSearch) text.getString(R.string.browse_no_results_hint) else null
            }
        }
        message.showIf(!message.text.isNullOrEmpty())
        torButton.showIf(state == BrowseState.TOR_BLOCKED)
        retryButton.showIf(state == BrowseState.ERROR || (state == BrowseState.EMPTY && !isSearch))
        root.showIf(state != BrowseState.LIST && state != BrowseState.LOADING)
    }
}

internal fun View.showIf(visible: Boolean) {
    visibility = if (visible) View.VISIBLE else View.GONE
}

internal fun Fragment.resultsCountText(state: BrowseState, count: Int): String = when (state) {
    BrowseState.LIST, BrowseState.EMPTY -> getString(R.string.browse_results_format, count)
    BrowseState.LOADING -> getString(R.string.browse_results_count) // "Loading…"
    BrowseState.TOR_BLOCKED, BrowseState.ERROR -> "" // unknown, not 0
}

/** Show [stations], else placeholders while [loading], else nothing that would keep moving. */
internal fun RecyclerView.showCarousel(stations: RecyclerView.Adapter<*>?, loading: Boolean) {
    val current = adapter
    val placeholders = current as? SkeletonCarouselAdapter
    val next = stations ?: if (loading) placeholders ?: SkeletonCarouselAdapter(itemCount = 4) else null
    if (next === current) return
    placeholders?.stopAllShimmers()
    adapter = next
}

/** The sheet that explains the Tor connection and can start it. */
internal fun Fragment.showTorSheet() {
    val manager = requireActivity().supportFragmentManager
    if (manager.isStateSaved || manager.findFragmentByTag(TorQuickControlBottomSheet.TAG) != null) return
    TorQuickControlBottomSheet.newInstance().show(manager, TorQuickControlBottomSheet.TAG)
}
