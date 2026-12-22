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

/**
 * What discovery mode knows about one station directory.
 *
 * @param complete Whether every section of it has stations.
 * @param error Why a section could not be loaded, already translated.
 */
class DirectoryStatus(val hasStations: Boolean, val complete: Boolean, val loading: Boolean, val error: String?) {
    /** Sections are missing because the last load failed. An old station list is not missing. */
    val failed: Boolean get() = error != null && !loading && !complete
}

/**
 * What discovery mode shows besides its lists.
 *
 * @param state For the whole page.
 * @param error Why [state] is an error.
 * @param privacyRadioError Why Privacy Radio lacks stations, when only that part of the page needs to say so.
 */
data class DiscoveryState(val state: BrowseState, val error: String?, val privacyRadioError: String?)

/**
 * The directories are different services, so a failure of one is shown even while the other
 * has stations. While Tor is missing, that explains every failure.
 *
 * @param privacyRadio The Radio Registry, or null when it is switched off.
 */
fun discoveryState(radioBrowser: DirectoryStatus, privacyRadio: DirectoryStatus?, torBlocked: Boolean): DiscoveryState {
    if (!torBlocked && radioBrowser.failed) return DiscoveryState(BrowseState.ERROR, radioBrowser.error, null)
    val privacyRadioFailed = !torBlocked && privacyRadio?.failed == true
    val state = browseState(
        hasStations = radioBrowser.hasStations || privacyRadio?.hasStations == true,
        torBlocked = torBlocked,
        loading = radioBrowser.loading || privacyRadio?.loading == true,
        failed = privacyRadioFailed
    )
    val error = privacyRadio?.error.takeIf { privacyRadioFailed }
    return if (state == BrowseState.ERROR) DiscoveryState(state, error, null) else DiscoveryState(state, null, error)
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

/** The room a list needs at its end so that this banner, shown over it, does not cover the last row. */
internal fun View.bannerSpace(gap: Int): Int = if (visibility == View.VISIBLE && height > 0) height + gap else 0

/** The sheet that explains the Tor connection and can start it. */
internal fun Fragment.showTorSheet() {
    val manager = requireActivity().supportFragmentManager
    if (manager.isStateSaved || manager.findFragmentByTag(TorQuickControlBottomSheet.TAG) != null) return
    TorQuickControlBottomSheet.newInstance().show(manager, TorQuickControlBottomSheet.TAG)
}
