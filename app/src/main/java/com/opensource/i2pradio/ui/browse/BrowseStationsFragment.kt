package com.opensource.i2pradio.ui.browse

import com.google.android.material.dialog.MaterialAlertDialogBuilder
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.view.MotionEvent
import android.view.GestureDetector
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.core.content.ContextCompat
import androidx.core.widget.NestedScrollView
import androidx.core.view.updateLayoutParams
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.fragment.app.viewModels
import androidx.lifecycle.LiveData
import androidx.lifecycle.lifecycleScope
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import com.google.android.material.card.MaterialCardView
import com.google.android.material.chip.Chip
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.opensource.i2pradio.MainActivity
import com.opensource.i2pradio.R
import com.opensource.i2pradio.PlayIntentFactory
import com.opensource.i2pradio.data.radiobrowser.BrowseCategory
import com.opensource.i2pradio.data.radiobrowser.RadioBrowserRepository
import com.opensource.i2pradio.data.radiobrowser.RadioBrowserResult
import com.opensource.i2pradio.data.radiobrowser.RadioBrowserStation
import com.opensource.i2pradio.data.radiobrowser.TagInfo
import com.opensource.i2pradio.data.radioregistry.RadioRegistryStation
import com.opensource.i2pradio.ui.RadioViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Fragment for browsing and searching RadioBrowser stations.
 * Features a two-mode UI:
 * - Discovery mode: Visual browsing with genre chips and carousels
 * - Results mode: Search and filtered list view
 */
class BrowseStationsFragment : Fragment() {

    // Discovery mode views
    private lateinit var discoveryContainer: NestedScrollView
    private lateinit var discoveryContentContainer: LinearLayout
    private lateinit var discoverySearchBar: MaterialCardView
    private lateinit var genreChipsRow1: LinearLayout
    private lateinit var genreChipsRow2: LinearLayout
    private lateinit var genreSeeAll: TextView
    private lateinit var usaRecyclerView: RecyclerView
    private lateinit var usaSeeAll: TextView
    private lateinit var germanyRecyclerView: RecyclerView
    private lateinit var germanySeeAll: TextView
    private lateinit var spanishRecyclerView: RecyclerView
    private lateinit var spanishSeeAll: TextView
    private lateinit var frenchRecyclerView: RecyclerView
    private lateinit var frenchSeeAll: TextView
    private lateinit var trendingRecyclerView: RecyclerView
    private lateinit var trendingSeeAll: TextView
    private lateinit var topVotedPreviewRecyclerView: RecyclerView
    private lateinit var topVotedSeeAll: TextView
    private lateinit var popularRecyclerView: RecyclerView
    private lateinit var popularSeeAll: TextView
    private lateinit var newStationsRecyclerView: RecyclerView
    private lateinit var newStationsSeeAll: TextView

    // Privacy Radio (API) views
    private lateinit var privacyRadioSection: LinearLayout
    private lateinit var torStationsRecyclerView: RecyclerView
    private lateinit var torStationsSeeAll: TextView
    private lateinit var i2pStationsRecyclerView: RecyclerView
    private lateinit var i2pStationsSeeAll: TextView

    // Genre chips that depend on Radio Registry API (hidden when disabled)
    private var torGenreChip: Chip? = null
    private var i2pGenreChip: Chip? = null

    // Results mode views
    private lateinit var resultsContainer: LinearLayout
    private lateinit var btnBackToDiscovery: ImageButton
    private lateinit var resultsSearchInputLayout: MaterialCardView
    private lateinit var resultsSearchInput: android.widget.EditText
    private lateinit var btnClearSearch: ImageButton
    private lateinit var categoryFilterChip: Chip
    private lateinit var countryFilterChip: Chip
    private lateinit var genreFilterChip: Chip
    private lateinit var languageFilterChip: Chip
    private lateinit var addFilterChip: Chip
    private lateinit var resultsCount: TextView
    private lateinit var swipeRefresh: SwipeRefreshLayout
    private lateinit var stationsRecyclerView: RecyclerView

    // Shared views
    private lateinit var loadingContainer: FrameLayout
    private lateinit var resultsStateScroll: View
    private lateinit var resultsState: BrowseStateView
    private lateinit var discoveryState: BrowseStateView
    private lateinit var privacyRadioState: BrowseStateView
    private lateinit var torWarningBanner: MaterialCardView

    // Adapters
    private lateinit var stationsAdapter: BrowseStationsAdapter
    private lateinit var usaAdapter: BrowseCarouselAdapter
    private lateinit var germanyAdapter: BrowseCarouselAdapter
    private lateinit var spanishAdapter: BrowseCarouselAdapter
    private lateinit var frenchAdapter: BrowseCarouselAdapter
    private lateinit var trendingAdapter: BrowseCarouselAdapter
    private lateinit var topVotedPreviewAdapter: BrowseCarouselAdapter
    private lateinit var popularAdapter: BrowseCarouselAdapter
    private lateinit var newStationsAdapter: BrowseCarouselAdapter

    // Privacy Radio adapters
    private lateinit var torStationsAdapter: PrivacyRadioCarouselAdapter
    private lateinit var i2pStationsAdapter: PrivacyRadioCarouselAdapter

    /** A carousel of discovery mode with its header. */
    private class Section(
        val header: View,
        val list: RecyclerView,
        val adapter: RecyclerView.Adapter<*>,
        val isPrivacyRadio: Boolean,
        val hasStations: () -> Boolean
    )

    private var sections = emptyList<Section>()

    private val viewModel: BrowseViewModel by viewModels()
    // The library is asked before a station starts. Only the last one tapped may start.
    private var playJob: Job? = null
    private val radioViewModel: RadioViewModel by activityViewModels()
    private lateinit var repository: RadioBrowserRepository

    private var searchDebounceRunnable: Runnable? = null
    private val searchDebounceDelay = 800L
    private var isSearchPending = false
    private var isManualSearchClear = false
    private var isInResultsMode = false

    // System Back leaves the results before it leaves the app
    private val backToDiscovery = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = switchToDiscoveryMode()
    }

    // Current results mode category (for display)
    private var currentResultsTitle = ""

    // Miniplayer spacing for dynamic bottom padding
    private var miniplayerSpacing = 0
    private var browseBasePadding = 0
    private var isMiniplayerVisible = false

    // Genre chips data
    private data class GenreChipData(val tag: String, val displayName: Int)
    private val genreChipsRow1Data = listOf(
        GenreChipData("pop", R.string.genre_pop),
        GenreChipData("rock", R.string.genre_rock),
        GenreChipData("jazz", R.string.genre_jazz),
        GenreChipData("classical", R.string.genre_classical),
        GenreChipData("hip hop", R.string.genre_hip_hop),
        GenreChipData("electronic", R.string.genre_electronic),
        GenreChipData("edm", R.string.genre_edm)
    )
    private val genreChipsRow2Data = listOf(
        GenreChipData("country", R.string.genre_country),
        GenreChipData("latin", R.string.genre_latin),
        GenreChipData("r&b", R.string.genre_r_and_b),
        GenreChipData("news", R.string.genre_news),
        GenreChipData("talk", R.string.genre_talk),
        GenreChipData("sports", R.string.genre_sports),
        GenreChipData("i2p", R.string.genre_i2p),
        GenreChipData("tor", R.string.genre_tor)
    )

    /**
     * Normalize genre name for matching purposes.
     * Maps known variants (e.g., "hip hop", "hip-hop", "hiphop") to a canonical form.
     * This must match the normalization in BrowseViewModel.normalizeGenreName().
     */
    private fun normalizeGenreName(name: String): String {
        val lower = name.lowercase().trim()
        return when {
            lower in listOf("hip hop", "hip-hop", "hiphop") -> "hiphop"
            lower in listOf("k-pop", "kpop") -> "kpop"
            lower in listOf("lo-fi", "lofi") -> "lofi"
            lower in listOf("r&b", "r and b", "rnb") -> "rnb"
            else -> lower
        }
    }

    // Broadcast receiver for like state changes from other views
    private val likeStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == MainActivity.BROADCAST_LIKE_STATE_CHANGED) {
                viewModel.refreshLikedAndSavedUuids()
                // Also refresh carousel adapters
                refreshCarouselLikeStates()
            }
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? {
        val view = inflater.inflate(R.layout.fragment_browse_stations, container, false)

        repository = RadioBrowserRepository(requireContext())

        findViews(view)
        setupDiscoveryMode()
        setupResultsMode()
        setupSharedViews()
        observeViewModel()
        observeDiscoveryData()
        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, backToDiscovery)

        return view
    }

    private fun findViews(view: View) {
        // Get miniplayer spacing dimensions
        miniplayerSpacing = resources.getDimensionPixelSize(R.dimen.miniplayer_spacing)
        browseBasePadding = resources.getDimensionPixelSize(R.dimen.browse_base_padding)

        // Discovery mode views
        discoveryContainer = view.findViewById(R.id.discoveryContainer)
        discoveryContentContainer = view.findViewById(R.id.discoveryContentContainer)
        discoverySearchBar = view.findViewById(R.id.discoverySearchBar)
        genreChipsRow1 = view.findViewById(R.id.genreChipsRow1)
        genreChipsRow2 = view.findViewById(R.id.genreChipsRow2)
        genreSeeAll = view.findViewById(R.id.genreSeeAll)
        usaRecyclerView = view.findViewById(R.id.usaRecyclerView)
        usaSeeAll = view.findViewById(R.id.usaSeeAll)
        germanyRecyclerView = view.findViewById(R.id.germanyRecyclerView)
        germanySeeAll = view.findViewById(R.id.germanySeeAll)
        spanishRecyclerView = view.findViewById(R.id.spanishRecyclerView)
        spanishSeeAll = view.findViewById(R.id.spanishSeeAll)
        frenchRecyclerView = view.findViewById(R.id.frenchRecyclerView)
        frenchSeeAll = view.findViewById(R.id.frenchSeeAll)
        trendingRecyclerView = view.findViewById(R.id.trendingRecyclerView)
        trendingSeeAll = view.findViewById(R.id.trendingSeeAll)
        topVotedPreviewRecyclerView = view.findViewById(R.id.topVotedPreviewRecyclerView)
        topVotedSeeAll = view.findViewById(R.id.topVotedSeeAll)
        popularRecyclerView = view.findViewById(R.id.popularRecyclerView)
        popularSeeAll = view.findViewById(R.id.popularSeeAll)
        newStationsRecyclerView = view.findViewById(R.id.newStationsRecyclerView)
        newStationsSeeAll = view.findViewById(R.id.newStationsSeeAll)

        // Privacy Radio views
        privacyRadioSection = view.findViewById(R.id.privacyRadioSection)
        torStationsRecyclerView = view.findViewById(R.id.torStationsRecyclerView)
        torStationsSeeAll = view.findViewById(R.id.torStationsSeeAll)
        i2pStationsRecyclerView = view.findViewById(R.id.i2pStationsRecyclerView)
        i2pStationsSeeAll = view.findViewById(R.id.i2pStationsSeeAll)

        // Results mode views
        resultsContainer = view.findViewById(R.id.resultsContainer)
        btnBackToDiscovery = view.findViewById(R.id.btnBackToDiscovery)
        resultsSearchInputLayout = view.findViewById(R.id.resultsSearchInputLayout)
        resultsSearchInput = view.findViewById(R.id.resultsSearchInput)
        btnClearSearch = view.findViewById(R.id.btnClearSearch)
        categoryFilterChip = view.findViewById(R.id.categoryFilterChip)
        countryFilterChip = view.findViewById(R.id.countryFilterChip)
        genreFilterChip = view.findViewById(R.id.genreFilterChip)
        languageFilterChip = view.findViewById(R.id.languageFilterChip)
        addFilterChip = view.findViewById(R.id.addFilterChip)
        resultsCount = view.findViewById(R.id.resultsCount)
        swipeRefresh = view.findViewById(R.id.swipeRefresh)
        stationsRecyclerView = view.findViewById(R.id.stationsRecyclerView)

        // Shared views
        loadingContainer = view.findViewById(R.id.loadingContainer)
        resultsStateScroll = view.findViewById(R.id.resultsStateScroll)
        resultsState = BrowseStateView(resultsStateScroll, { viewModel.refresh() }, ::showTorSheet)
        discoveryState = BrowseStateView(view.findViewById(R.id.discoveryState), viewModel::retryDiscovery, ::showTorSheet)
        privacyRadioState = BrowseStateView(view.findViewById(R.id.privacyRadioState), viewModel::retryDiscovery, ::showTorSheet)
        torWarningBanner = view.findViewById(R.id.torWarningBanner)
    }

    private fun setupDiscoveryMode() {
        // Search bar tap -> switch to results mode with search focus
        discoverySearchBar.setOnClickListener {
            switchToResultsMode(focusSearch = true)
        }

        // Genre See All -> show full genre selection dialog
        genreSeeAll.setOnClickListener {
            showFullGenreDialog()
        }

        // Set up genre chips
        setupGenreChips()

        // Set up carousels
        setupCarousels()

        // Country/Language carousel See All buttons
        usaSeeAll.setOnClickListener {
            currentResultsTitle = getString(R.string.browse_popular_usa)
            switchToResultsMode()
            viewModel.loadByCountryCode("US")
        }

        germanySeeAll.setOnClickListener {
            currentResultsTitle = getString(R.string.browse_popular_germany)
            switchToResultsMode()
            viewModel.loadByCountryCode("DE")
        }

        spanishSeeAll.setOnClickListener {
            currentResultsTitle = getString(R.string.browse_spanish_radio)
            switchToResultsMode()
            viewModel.loadByLanguage("spanish")
        }

        frenchSeeAll.setOnClickListener {
            currentResultsTitle = getString(R.string.browse_french_radio)
            switchToResultsMode()
            viewModel.loadByLanguage("french")
        }

        // See All buttons
        trendingSeeAll.setOnClickListener {
            currentResultsTitle = getString(R.string.browse_trending)
            switchToResultsMode()
            viewModel.loadRandom() // Uses recently changed as "trending"
        }

        topVotedSeeAll.setOnClickListener {
            currentResultsTitle = getString(R.string.browse_top_voted)
            switchToResultsMode()
            viewModel.loadTopVoted()
        }

        popularSeeAll.setOnClickListener {
            currentResultsTitle = getString(R.string.browse_popular)
            switchToResultsMode()
            viewModel.loadTopClicked()
        }

        newStationsSeeAll.setOnClickListener {
            currentResultsTitle = getString(R.string.browse_new_stations)
            switchToResultsMode()
            viewModel.loadRandom() // Recently changed stations
        }

        // Privacy Radio See All buttons
        torStationsSeeAll.setOnClickListener {
            currentResultsTitle = getString(R.string.browse_tor_stations)
            switchToResultsMode()
            viewModel.loadApiTorStations()
        }

        i2pStationsSeeAll.setOnClickListener {
            currentResultsTitle = getString(R.string.browse_i2p_stations)
            switchToResultsMode()
            viewModel.loadApiI2pStations()
        }
    }

    private fun setupGenreChips() {
        // Row 1
        genreChipsRow1Data.forEach { genreData ->
            val chip = createGenreChip(genreData)
            genreChipsRow1.addView(chip)
        }

        // Row 2
        genreChipsRow2Data.forEach { genreData ->
            val chip = createGenreChip(genreData)
            genreChipsRow2.addView(chip)
        }

        // Set up touch handling for the HorizontalScrollViews
        (genreChipsRow1.parent as? android.widget.HorizontalScrollView)?.let {
            setupGenreScrollTouchHandling(it)
        }
        (genreChipsRow2.parent as? android.widget.HorizontalScrollView)?.let {
            setupGenreScrollTouchHandling(it)
        }
    }

    private fun createGenreChip(genreData: GenreChipData): Chip {
        val chip = Chip(requireContext()).apply {
            text = getString(genreData.displayName)
            isCheckable = false
            isClickable = true
            setChipBackgroundColorResource(R.color.chip_background_selector)
            setTextColor(ContextCompat.getColorStateList(context, R.color.chip_text_selector))
            chipStrokeWidth = 0f

            val params = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            params.marginEnd = resources.getDimensionPixelSize(R.dimen.chip_margin)
            layoutParams = params
        }

        chip.setOnClickListener {
            currentResultsTitle = getString(R.string.browse_all_stations)
            switchToResultsMode()

            // Special handling for I2P and Tor chips - load from API
            when (genreData.tag.lowercase()) {
                "i2p" -> {
                    currentResultsTitle = getString(R.string.browse_i2p_stations)
                    viewModel.loadApiI2pStations()
                }
                "tor" -> {
                    currentResultsTitle = getString(R.string.browse_tor_stations)
                    viewModel.loadApiTorStations()
                }
                else -> {
                    // Normal genre chip handling
                    // Find the tag in loaded tags using normalized comparison
                    // This handles variants like "hip hop", "hip-hop", "hiphop" all matching the same tag
                    val tags = viewModel.tags.value
                    val normalizedChipTag = normalizeGenreName(genreData.tag)
                    val tagInfo = tags?.find { normalizeGenreName(it.name) == normalizedChipTag }

                    if (tagInfo != null) {
                        viewModel.addTagFilter(tagInfo)
                        viewModel.loadAllStations()
                    } else {
                        // Search by tag name directly if TagInfo not available
                        viewModel.search(genreData.tag)
                    }
                }
            }
        }

        // Track tor/i2p chips so we can hide them when Radio Registry API is disabled
        when (genreData.tag.lowercase()) {
            "tor" -> torGenreChip = chip
            "i2p" -> i2pGenreChip = chip
        }

        return chip
    }

    /**
     * Set up touch handling for genre chip HorizontalScrollViews to work with ViewPager2.
     * When touching the scroll view, immediately claim the gesture for horizontal scrolling.
     * Only release to ViewPager2 if the swipe turns out to be clearly vertical.
     * This matches the approach used for carousels.
     */
    private fun setupGenreScrollTouchHandling(scrollView: android.widget.HorizontalScrollView) {
        var startX = 0f
        var startY = 0f
        val touchSlop = android.view.ViewConfiguration.get(requireContext()).scaledTouchSlop

        scrollView.setOnTouchListener { v, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    startX = event.x
                    startY = event.y
                    // Immediately claim gesture - genre chips get priority
                    v.parent?.requestDisallowInterceptTouchEvent(true)
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = kotlin.math.abs(event.x - startX)
                    val dy = kotlin.math.abs(event.y - startY)
                    // Only release to ViewPager2 if swipe is clearly vertical
                    if (dy > touchSlop && dy > dx * 2) {
                        v.parent?.requestDisallowInterceptTouchEvent(false)
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.parent?.requestDisallowInterceptTouchEvent(false)
                }
            }
            false // Don't consume the event, let HorizontalScrollView handle it
        }
    }

    /**
     * Set up touch handling for horizontal RecyclerViews to work with ViewPager2.
     * When touching a carousel, immediately claim the gesture for carousel scrolling.
     * Only release to ViewPager2 if the swipe turns out to be clearly vertical.
     */
    private fun setupCarouselTouchHandling(recyclerView: RecyclerView) {
        recyclerView.addOnItemTouchListener(object : RecyclerView.OnItemTouchListener {
            private var startX = 0f
            private var startY = 0f
            private val touchSlop = android.view.ViewConfiguration.get(requireContext()).scaledTouchSlop

            override fun onInterceptTouchEvent(rv: RecyclerView, e: MotionEvent): Boolean {
                when (e.action) {
                    MotionEvent.ACTION_DOWN -> {
                        startX = e.x
                        startY = e.y
                        // Immediately claim gesture - carousel gets priority
                        rv.parent?.requestDisallowInterceptTouchEvent(true)
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = kotlin.math.abs(e.x - startX)
                        val dy = kotlin.math.abs(e.y - startY)
                        // Only release to ViewPager2 if swipe is clearly vertical
                        if (dy > touchSlop && dy > dx * 2) {
                            rv.parent?.requestDisallowInterceptTouchEvent(false)
                        }
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        rv.parent?.requestDisallowInterceptTouchEvent(false)
                    }
                }
                return false // Don't consume the event
            }

            override fun onTouchEvent(rv: RecyclerView, e: MotionEvent) {}
            override fun onRequestDisallowInterceptTouchEvent(disallowIntercept: Boolean) {}
        })
    }

    private fun setupCarousels() {
        // Create real adapters first
        usaAdapter = BrowseCarouselAdapter(
            onStationClick = { station -> playStation(station) },
            onLikeClick = { station -> likeStation(station) },
            showRankBadge = false
        )
        germanyAdapter = BrowseCarouselAdapter(
            onStationClick = { station -> playStation(station) },
            onLikeClick = { station -> likeStation(station) },
            showRankBadge = false
        )
        spanishAdapter = BrowseCarouselAdapter(
            onStationClick = { station -> playStation(station) },
            onLikeClick = { station -> likeStation(station) },
            showRankBadge = false
        )
        frenchAdapter = BrowseCarouselAdapter(
            onStationClick = { station -> playStation(station) },
            onLikeClick = { station -> likeStation(station) },
            showRankBadge = false
        )
        trendingAdapter = BrowseCarouselAdapter(
            onStationClick = { station -> playStation(station) },
            onLikeClick = { station -> likeStation(station) },
            showRankBadge = true
        )
        topVotedPreviewAdapter = BrowseCarouselAdapter(
            onStationClick = { station -> playStation(station) },
            onLikeClick = { station -> likeStation(station) },
            showRankBadge = true
        )
        popularAdapter = BrowseCarouselAdapter(
            onStationClick = { station -> playStation(station) },
            onLikeClick = { station -> likeStation(station) },
            showRankBadge = false
        )
        newStationsAdapter = BrowseCarouselAdapter(
            onStationClick = { station -> playStation(station) },
            onLikeClick = { station -> likeStation(station) },
            showRankBadge = false
        )

        // Privacy Radio adapters
        torStationsAdapter = PrivacyRadioCarouselAdapter(
            onStationClick = { station -> playPrivacyStation(station) },
            onLikeClick = { station -> likePrivacyStation(station) },
            showRankBadge = false
        )
        i2pStationsAdapter = PrivacyRadioCarouselAdapter(
            onStationClick = { station -> playPrivacyStation(station) },
            onLikeClick = { station -> likePrivacyStation(station) },
            showRankBadge = false
        )

        sections = listOf(
            section(usaSeeAll, usaRecyclerView, usaAdapter, viewModel.usaStations),
            section(germanySeeAll, germanyRecyclerView, germanyAdapter, viewModel.germanyStations),
            section(spanishSeeAll, spanishRecyclerView, spanishAdapter, viewModel.spanishStations),
            section(frenchSeeAll, frenchRecyclerView, frenchAdapter, viewModel.frenchStations),
            section(torStationsSeeAll, torStationsRecyclerView, torStationsAdapter, viewModel.privacyTorStations),
            section(i2pStationsSeeAll, i2pStationsRecyclerView, i2pStationsAdapter, viewModel.privacyI2pStations),
            section(trendingSeeAll, trendingRecyclerView, trendingAdapter, viewModel.trendingStations),
            section(topVotedSeeAll, topVotedPreviewRecyclerView, topVotedPreviewAdapter, viewModel.topVotedPreviewStations),
            section(popularSeeAll, popularRecyclerView, popularAdapter, viewModel.popularStations),
            section(newStationsSeeAll, newStationsRecyclerView, newStationsAdapter, viewModel.newStations)
        )
        sections.forEach {
            it.list.layoutManager = LinearLayoutManager(requireContext(), LinearLayoutManager.HORIZONTAL, false)
            setupCarouselTouchHandling(it.list)
        }
    }

    private fun section(
        seeAll: View,
        list: RecyclerView,
        adapter: RecyclerView.Adapter<*>,
        stations: LiveData<out List<*>>
    ) = Section(seeAll.parent as View, list, adapter, adapter is PrivacyRadioCarouselAdapter) {
        !stations.value.isNullOrEmpty()
    }

    /** The only place that decides what discovery mode shows. */
    private fun renderDiscovery() {
        val blocked = viewModel.showTorWarning.value == true
        val hasPrivacyRadio = viewModel.isRadioRegistryApiDisabled.value != true
        val loadsPrivacyRadio = hasPrivacyRadio && viewModel.isPrivacyRadioLoading.value == true
        val loadsStations = viewModel.isDiscoveryLoading.value == true

        sections.forEach {
            val hasStations = it.hasStations()
            val loading = !blocked && if (it.isPrivacyRadio) loadsPrivacyRadio else loadsStations
            val visible = (hasPrivacyRadio || !it.isPrivacyRadio) && (hasStations || loading)
            it.header.showIf(visible)
            it.list.showIf(visible)
            it.list.showCarousel(if (hasStations) it.adapter else null, loading = visible)
        }

        fun status(isPrivacyRadio: Boolean, loading: Boolean, error: String?): DirectoryStatus {
            val filled = sections.filter { it.isPrivacyRadio == isPrivacyRadio }.map { it.hasStations() }
            return DirectoryStatus(filled.any { it }, filled.all { it }, loading, error)
        }
        val shown = discoveryState(
            radioBrowser = status(false, loadsStations, viewModel.discoveryError.value),
            privacyRadio = if (hasPrivacyRadio) status(true, loadsPrivacyRadio, viewModel.privacyRadioError.value) else null,
            torBlocked = blocked
        )
        discoveryState.show(shown.state, shown.error, isSearch = false)
        privacyRadioState.show(
            if (shown.privacyRadioError != null) BrowseState.ERROR else BrowseState.LIST,
            shown.privacyRadioError,
            isSearch = false
        )
        privacyRadioSection.showIf(
            privacyRadioState.isShown || sections.any { it.isPrivacyRadio && it.list.visibility == View.VISIBLE }
        )
        renderTorBanner()
    }

    /** The banner says the same as the state view, so it is only needed over a list. */
    private fun renderTorBanner() {
        val stateIsShown = if (isInResultsMode) resultsState.isShown else discoveryState.isShown
        torWarningBanner.showIf(viewModel.showTorWarning.value == true && !stateIsShown)
        updateBottomPadding()
    }

    private fun setupResultsMode() {
        // Back button
        btnBackToDiscovery.setOnClickListener {
            switchToDiscoveryMode()
        }

        // Search input
        setupResultsSearch()

        // Main stations list
        stationsAdapter = BrowseStationsAdapter(
            onStationClick = { station -> playStation(station) },
            onAddClick = { station -> saveStation(station) },
            onRemoveClick = { station -> removeStation(station) },
            onLikeClick = { station -> likeStation(station) }
        )
        stationsRecyclerView.adapter = stationsAdapter
        stationsRecyclerView.layoutManager = LinearLayoutManager(requireContext())

        // Pagination
        stationsRecyclerView.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                super.onScrolled(recyclerView, dx, dy)
                val layoutManager = recyclerView.layoutManager as LinearLayoutManager
                val totalItemCount = layoutManager.itemCount
                val lastVisibleItem = layoutManager.findLastVisibleItemPosition()

                if (totalItemCount > 0 && lastVisibleItem >= totalItemCount - 5) {
                    viewModel.loadMore()
                }
            }
        })

        // Swipe refresh
        swipeRefresh.setOnRefreshListener {
            viewModel.refresh()
        }
        // The list is not a direct child, so the swipe has to be told when it can still scroll up
        swipeRefresh.setOnChildScrollUpCallback { _, _ ->
            val shown = if (resultsState.isShown) resultsStateScroll else stationsRecyclerView
            shown.canScrollVertically(-1)
        }

        // Filter chips
        setupFilterChips()
    }

    private fun setupResultsSearch() {
        resultsSearchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                // Show/hide clear button based on text content
                btnClearSearch.visibility = if (s.isNullOrEmpty()) View.GONE else View.VISIBLE

                searchDebounceRunnable?.let { resultsSearchInput.removeCallbacks(it) }

                val query = s?.toString()?.trim() ?: ""
                // Show "Searching..." indicator when typing (2+ chars)
                if (query.length >= 2) {
                    isSearchPending = true
                    resultsCount.text = getString(R.string.searching)
                }

                searchDebounceRunnable = Runnable {
                    isSearchPending = false
                    if (query.length >= 2) {
                        currentResultsTitle = "\"$query\""
                        viewModel.search(query)
                        updateCategoryChip()
                    } else if (query.isEmpty() && !isManualSearchClear) {
                        // Reset to all stations when search is cleared
                        currentResultsTitle = getString(R.string.browse_all_stations)
                        viewModel.loadAllStations()
                        updateCategoryChip()
                    }
                    isManualSearchClear = false
                    renderResults()
                }
                resultsSearchInput.postDelayed(searchDebounceRunnable!!, searchDebounceDelay)
            }
        })

        resultsSearchInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                // Cancel pending debounce when user presses Enter
                searchDebounceRunnable?.let { resultsSearchInput.removeCallbacks(it) }
                isSearchPending = false

                val query = resultsSearchInput.text?.toString()?.trim() ?: ""
                if (query.isNotEmpty()) {
                    currentResultsTitle = "\"$query\""
                    viewModel.search(query)
                    updateCategoryChip()
                }
                hideKeyboard()
                true
            } else {
                false
            }
        }

        // Clear button click handler
        btnClearSearch.setOnClickListener {
            clearSearch()
            resultsSearchInput.requestFocus()
        }
    }

    private fun setupFilterChips() {
        // Category chip shows current browse mode
        categoryFilterChip.setOnClickListener {
            showCategoryMenu()
        }

        // Country filter
        countryFilterChip.setOnClickListener {
            showCountryFilterDialog()
        }
        countryFilterChip.setOnCloseIconClickListener {
            viewModel.clearCountryFilter()
            updateTitleAfterFilter()
        }

        // Genre filter
        genreFilterChip.setOnClickListener {
            showGenreFilterDialog()
        }
        genreFilterChip.setOnCloseIconClickListener {
            // Clear the appropriate filter based on current mode
            if (viewModel.isInPrivacyMode()) {
                viewModel.clearRegistryGenreFilter()
            } else {
                viewModel.clearTagFilter()
                updateTitleAfterFilter()
            }
            genreFilterChip.visibility = View.GONE
        }

        // Language filter
        languageFilterChip.setOnClickListener {
            showLanguageFilterDialog()
        }
        languageFilterChip.setOnCloseIconClickListener {
            viewModel.clearLanguageFilter()
            updateTitleAfterFilter()
        }

        // Add filter button
        addFilterChip.setOnClickListener {
            showAddFilterMenu()
        }
    }

    private fun setupSharedViews() {
        torWarningBanner.setOnClickListener { showTorSheet() }

        // Observe current station to dynamically adjust bottom padding for miniplayer
        radioViewModel.currentStation.observe(viewLifecycleOwner) { station ->
            isMiniplayerVisible = station != null
            updateBottomPadding()
        }
        // The height of the banner depends on the language and the font size
        torWarningBanner.addOnLayoutChangeListener { banner, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if (bottom - top != oldBottom - oldTop) banner.post { updateBottomPadding() }
        }
    }

    /**
     * Update bottom padding on scrollable containers based on miniplayer and Tor banner visibility.
     * When a station is playing, the miniplayer is visible and we need extra padding.
     * When nothing is playing, we still apply a small base padding for visual spacing.
     */
    private fun updateBottomPadding() {
        val bottomPadding = if (isMiniplayerVisible) miniplayerSpacing else browseBasePadding
        val listPadding = bottomPadding + torWarningBanner.bannerSpace(gap = browseBasePadding)

        // Update discovery container padding
        discoveryContentContainer.setPadding(
            discoveryContentContainer.paddingLeft,
            discoveryContentContainer.paddingTop,
            discoveryContentContainer.paddingRight,
            listPadding
        )

        // Update results list padding
        stationsRecyclerView.setPadding(
            stationsRecyclerView.paddingLeft,
            stationsRecyclerView.paddingTop,
            stationsRecyclerView.paddingRight,
            listPadding
        )

        resultsStateScroll.setPadding(0, 0, 0, bottomPadding)

        // The banner explains why nothing loads: it must not hide behind the miniplayer
        torWarningBanner.updateLayoutParams<ViewGroup.MarginLayoutParams> { bottomMargin = bottomPadding }
    }

    private fun observeViewModel() {
        viewModel.stations.observe(viewLifecycleOwner) { stations ->
            stationsAdapter.submitList(stations)
            renderResults()
        }
        viewModel.isLoading.observe(viewLifecycleOwner) { renderResults() }
        viewModel.loadError.observe(viewLifecycleOwner) { renderResults() }
        viewModel.showTorWarning.observe(viewLifecycleOwner) {
            renderResults()
            renderDiscovery()
        }

        viewModel.errorMessage.observe(viewLifecycleOwner) { error ->
            error?.let {
                // Without stations the state view says it, and does not disappear
                val hasStations = !viewModel.stations.value.isNullOrEmpty()
                if (hasStations && !com.opensource.i2pradio.ui.PreferencesHelper.isToastMessagesDisabled(requireContext())) {
                    Toast.makeText(requireContext(), it, Toast.LENGTH_SHORT).show()
                }
                viewModel.clearError()
            }
        }

        viewModel.savedStationUuids.observe(viewLifecycleOwner) { uuids ->
            stationsAdapter.updateSavedUuids(uuids)
        }

        viewModel.likedStationUuids.observe(viewLifecycleOwner) { uuids ->
            stationsAdapter.updateLikedUuids(uuids)
            // Update carousel adapters too
            usaAdapter.updateLikedUuids(uuids)
            germanyAdapter.updateLikedUuids(uuids)
            spanishAdapter.updateLikedUuids(uuids)
            frenchAdapter.updateLikedUuids(uuids)
            trendingAdapter.updateLikedUuids(uuids)
            topVotedPreviewAdapter.updateLikedUuids(uuids)
            popularAdapter.updateLikedUuids(uuids)
            newStationsAdapter.updateLikedUuids(uuids)
            // Privacy Radio adapters
            torStationsAdapter.updateLikedUuids(uuids)
            i2pStationsAdapter.updateLikedUuids(uuids)
        }

        viewModel.selectedCountry.observe(viewLifecycleOwner) { country ->
            if (country != null) {
                countryFilterChip.text = country.name
                countryFilterChip.visibility = View.VISIBLE
            } else {
                countryFilterChip.visibility = View.GONE
            }
        }

        viewModel.selectedTag.observe(viewLifecycleOwner) { tag ->
            if (tag != null) {
                genreFilterChip.text = translateGenreName(tag.name)
                genreFilterChip.visibility = View.VISIBLE
            } else {
                genreFilterChip.visibility = View.GONE
            }
        }

        viewModel.selectedLanguage.observe(viewLifecycleOwner) { language ->
            if (language != null) {
                languageFilterChip.text = language.name
                languageFilterChip.visibility = View.VISIBLE
            } else {
                languageFilterChip.visibility = View.GONE
            }
        }

        // Observe privacy mode for context-aware filtering
        viewModel.privacyStationMode.observe(viewLifecycleOwner) { mode ->
            val isPrivacyMode = mode != PrivacyStationMode.NONE
            // Hide country and language filters in privacy mode (not applicable)
            if (isPrivacyMode) {
                countryFilterChip.visibility = View.GONE
                languageFilterChip.visibility = View.GONE
                // Update search hint for privacy stations
                resultsSearchInput.hint = getString(R.string.search_privacy_stations)
            } else {
                // Restore normal search hint
                resultsSearchInput.hint = getString(R.string.search_radio_browser)
            }
        }

        // Observe selected registry genre for privacy station filtering
        viewModel.selectedRegistryGenre.observe(viewLifecycleOwner) { genre ->
            if (genre != null && viewModel.isInPrivacyMode()) {
                genreFilterChip.text = genre
                genreFilterChip.visibility = View.VISIBLE
            } else if (!viewModel.isInPrivacyMode() && viewModel.selectedTag.value == null) {
                // Only hide if we're not in privacy mode and no regular tag is selected
                genreFilterChip.visibility = View.GONE
            }
        }

        // Hide Privacy Radio section when Radio Registry API is disabled
        // Note: Other API states are handled by BrowseContainerFragment which swaps fragments
        viewModel.isRadioRegistryApiDisabled.observe(viewLifecycleOwner) { isDisabled ->
            torGenreChip?.showIf(!isDisabled)
            i2pGenreChip?.showIf(!isDisabled)
            renderDiscovery()
        }
    }

    private fun observeDiscoveryData() {
        fun <T> LiveData<List<T>>.showIn(submitList: (List<T>) -> Unit) = observe(viewLifecycleOwner) { stations ->
            submitList(stations)
            renderDiscovery()
        }
        viewModel.usaStations.showIn(usaAdapter::submitList)
        viewModel.germanyStations.showIn(germanyAdapter::submitList)
        viewModel.spanishStations.showIn(spanishAdapter::submitList)
        viewModel.frenchStations.showIn(frenchAdapter::submitList)
        viewModel.trendingStations.showIn(trendingAdapter::submitList)
        viewModel.topVotedPreviewStations.showIn(topVotedPreviewAdapter::submitList)
        viewModel.popularStations.showIn(popularAdapter::submitList)
        viewModel.newStations.showIn(newStationsAdapter::submitList)
        viewModel.privacyTorStations.showIn(torStationsAdapter::submitList)
        viewModel.privacyI2pStations.showIn(i2pStationsAdapter::submitList)

        viewModel.isDiscoveryLoading.observe(viewLifecycleOwner) { renderDiscovery() }
        viewModel.isPrivacyRadioLoading.observe(viewLifecycleOwner) { renderDiscovery() }
        viewModel.discoveryError.observe(viewLifecycleOwner) { renderDiscovery() }
        viewModel.privacyRadioError.observe(viewLifecycleOwner) { renderDiscovery() }
    }

    private fun refreshCarouselLikeStates() {
        val likedUuids = viewModel.likedStationUuids.value ?: emptySet()
        usaAdapter.updateLikedUuids(likedUuids)
        germanyAdapter.updateLikedUuids(likedUuids)
        spanishAdapter.updateLikedUuids(likedUuids)
        frenchAdapter.updateLikedUuids(likedUuids)
        trendingAdapter.updateLikedUuids(likedUuids)
        topVotedPreviewAdapter.updateLikedUuids(likedUuids)
        popularAdapter.updateLikedUuids(likedUuids)
        newStationsAdapter.updateLikedUuids(likedUuids)
        // Privacy Radio adapters
        torStationsAdapter.updateLikedUuids(likedUuids)
        i2pStationsAdapter.updateLikedUuids(likedUuids)
    }

    private fun switchToResultsMode(focusSearch: Boolean = false) {
        isInResultsMode = true
        backToDiscovery.isEnabled = true
        discoveryContainer.visibility = View.GONE
        resultsContainer.visibility = View.VISIBLE

        if (focusSearch) {
            resultsSearchInput.requestFocus()
            showKeyboard()
        }

        // If no category set, default to All Stations
        if (currentResultsTitle.isEmpty()) {
            currentResultsTitle = getString(R.string.browse_all_stations)
            viewModel.loadAllStations()
        }
        updateCategoryChip()
        renderResults()
    }

    private fun switchToDiscoveryMode() {
        isInResultsMode = false
        backToDiscovery.isEnabled = false
        hideKeyboard()
        resultsContainer.visibility = View.GONE
        discoveryContainer.visibility = View.VISIBLE

        // Clear search and filters
        clearSearch()
        viewModel.closeResults()
        currentResultsTitle = ""

        // Refresh discovery data (force refresh to get fresh content)
        viewModel.loadDiscoveryData(forceRefresh = true)
        renderDiscovery()
    }

    private fun updateCategoryChip() {
        categoryFilterChip.text = currentResultsTitle.ifEmpty { getString(R.string.browse_all_stations) }
    }

    /** Without its filter, a list by country, genre or language is the list of all stations. */
    private fun updateTitleAfterFilter() {
        if (viewModel.currentCategory.value != BrowseCategory.ALL_STATIONS) return
        currentResultsTitle = getString(R.string.browse_all_stations)
        updateCategoryChip()
    }

    /** The only place that decides what the results show. */
    private fun renderResults() {
        val count = viewModel.stations.value.orEmpty().size
        val loading = viewModel.isLoading.value == true
        val error = viewModel.loadError.value
        val state = browseState(count > 0, viewModel.showTorWarning.value == true, loading, error != null)

        stationsRecyclerView.showIf(state == BrowseState.LIST)
        loadingContainer.showIf(state == BrowseState.LOADING)
        swipeRefresh.isRefreshing = loading && state == BrowseState.LIST
        resultsState.show(state, error, isSearch = true)
        if (!isSearchPending) resultsCount.text = resultsCountText(state, count)
        renderTorBanner()
    }

    private fun clearSearch() {
        searchDebounceRunnable?.let { resultsSearchInput.removeCallbacks(it) }
        isManualSearchClear = true
        resultsSearchInput.setText("")
        btnClearSearch.visibility = View.GONE
    }

    private fun showKeyboard() {
        val imm = requireContext().getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.showSoftInput(resultsSearchInput, InputMethodManager.SHOW_IMPLICIT)
    }

    private fun hideKeyboard() {
        val imm = requireContext().getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(resultsSearchInput.windowToken, 0)
    }

    private fun showCategoryMenu() {
        // Check if we're in privacy mode - show different options
        if (viewModel.isInPrivacyMode()) {
            showPrivacyCategoryMenu()
            return
        }

        val categories = arrayOf(
            getString(R.string.browse_all_stations),
            getString(R.string.browse_top_voted),
            getString(R.string.browse_popular),
            getString(R.string.browse_trending),
            getString(R.string.browse_history)
        )

        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.browse_top_voted)
            .setItems(categories) { _, which ->
                clearSearch()
                when (which) {
                    0 -> {
                        currentResultsTitle = getString(R.string.browse_all_stations)
                        viewModel.loadAllStations()
                    }
                    1 -> {
                        currentResultsTitle = getString(R.string.browse_top_voted)
                        viewModel.loadTopVoted()
                    }
                    2 -> {
                        currentResultsTitle = getString(R.string.browse_popular)
                        viewModel.loadTopClicked()
                    }
                    3 -> {
                        currentResultsTitle = getString(R.string.browse_trending)
                        viewModel.loadRandom()
                    }
                    4 -> {
                        currentResultsTitle = getString(R.string.browse_history)
                        viewModel.loadHistory()
                    }
                }
                updateCategoryChip()
            }
            .show()
    }

    /**
     * Show category menu for privacy stations.
     * Shows "All Stations" which loads all privacy stations (Tor + I2P).
     */
    private fun showPrivacyCategoryMenu() {
        val currentNetwork = when (viewModel.privacyStationMode.value) {
            PrivacyStationMode.TOR -> getString(R.string.browse_tor_stations)
            PrivacyStationMode.I2P -> getString(R.string.browse_i2p_stations)
            PrivacyStationMode.ALL_PRIVACY -> getString(R.string.browse_all_stations)
            else -> getString(R.string.browse_all_stations)
        }

        val categories = arrayOf(
            getString(R.string.browse_all_stations)
        )

        MaterialAlertDialogBuilder(requireContext())
            .setTitle(currentNetwork)
            .setItems(categories) { _, which ->
                clearSearch()
                when (which) {
                    0 -> {
                        currentResultsTitle = getString(R.string.browse_all_stations)
                        // Load all privacy stations (both Tor and I2P)
                        viewModel.loadAllPrivacyStations()
                    }
                }
                updateCategoryChip()
            }
            .show()
    }

    /**
     * Show a full-screen genre dialog for discovery mode browsing.
     * Selecting a genre immediately switches to results mode filtered by that genre.
     */
    private fun showFullGenreDialog() {
        val tags = viewModel.tags.value ?: return
        if (tags.isEmpty()) {
            if (!com.opensource.i2pradio.ui.PreferencesHelper.isToastMessagesDisabled(requireContext())) {
                Toast.makeText(requireContext(), R.string.loading_genres, Toast.LENGTH_SHORT).show()
            }
            return
        }

        val context = requireContext()
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 8, 0, 0)
        }

        val searchInput = TextInputEditText(context).apply {
            hint = getString(R.string.search_genres)
            inputType = android.text.InputType.TYPE_CLASS_TEXT
        }

        val searchLayout = com.google.android.material.textfield.TextInputLayout(context).apply {
            boxBackgroundMode = com.google.android.material.textfield.TextInputLayout.BOX_BACKGROUND_FILLED
            isHintEnabled = true
            endIconMode = com.google.android.material.textfield.TextInputLayout.END_ICON_CLEAR_TEXT
            setStartIconDrawable(R.drawable.ic_search)
            addView(searchInput)
        }

        container.addView(searchLayout, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            setMargins(24, 0, 24, 8)
        })

        val divider = View(context).apply {
            val dividerColor = com.google.android.material.color.MaterialColors.getColor(
                this,
                com.google.android.material.R.attr.colorOutlineVariant
            )
            setBackgroundColor(dividerColor)
        }
        container.addView(divider, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            1
        ))

        val recyclerView = RecyclerView(context).apply {
            layoutManager = LinearLayoutManager(context)
            val maxHeight = (450 * resources.displayMetrics.density).toInt()
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                maxHeight
            )
            clipToPadding = false
            setPadding(0, 8, 0, 8)
        }

        var filteredTags = tags.toList()

        // Create the dialog first so we can dismiss it in the adapter
        val dialog = MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.browse_by_genre)
            .setView(container)
            .setNegativeButton(android.R.string.cancel, null)
            .create()

        // Adapter that dismisses dialog and navigates to genre on click
        val adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            private var items = filteredTags

            fun updateItems(newItems: List<com.opensource.i2pradio.data.radiobrowser.TagInfo>) {
                items = newItems
                notifyDataSetChanged()
            }

            inner class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
                val textView: TextView? = view.findViewById(android.R.id.text1)
            }

            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
                val view = LayoutInflater.from(parent.context).inflate(
                    R.layout.item_list_text, parent, false
                )
                return ViewHolder(view)
            }

            override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
                val tag = items[position]
                val displayName = translateGenreName(tag.name)
                (holder as ViewHolder).textView?.text = "$displayName (${tag.stationCount})"

                holder.itemView.setOnClickListener {
                    dialog.dismiss()
                    // Navigate to results with this genre
                    currentResultsTitle = getString(R.string.browse_all_stations)
                    switchToResultsMode()
                    viewModel.addTagFilter(tag)
                    viewModel.loadAllStations()
                }
            }

            override fun getItemCount() = items.size
        }

        recyclerView.adapter = adapter

        searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                val query = s?.toString() ?: ""
                filteredTags = if (query.isEmpty()) {
                    tags
                } else {
                    tags.filter { tag ->
                        val englishName = tag.name
                        val translatedName = translateGenreName(tag.name)
                        englishName.contains(query, ignoreCase = true) ||
                        translatedName.contains(query, ignoreCase = true)
                    }
                }
                adapter.updateItems(filteredTags)
            }
        })

        container.addView(recyclerView)
        dialog.show()
    }

    private fun showAddFilterMenu() {
        val filters = mutableListOf<String>()
        val actions = mutableListOf<() -> Unit>()
        val isPrivacyMode = viewModel.isInPrivacyMode()

        // Country filter - only for clearnet stations
        if (!isPrivacyMode && viewModel.selectedCountry.value == null) {
            filters.add(getString(R.string.filter_country))
            actions.add { showCountryFilterDialog() }
        }

        // Genre filter - use registry genre check for privacy mode
        if (isPrivacyMode) {
            if (viewModel.selectedRegistryGenre.value == null) {
                filters.add(getString(R.string.filter_genre))
                actions.add { showGenreFilterDialog() }
            }
        } else {
            if (viewModel.selectedTag.value == null) {
                filters.add(getString(R.string.filter_genre))
                actions.add { showGenreFilterDialog() }
            }
        }

        // Language filter - only for clearnet stations
        if (!isPrivacyMode && viewModel.selectedLanguage.value == null) {
            filters.add(getString(R.string.filter_language))
            actions.add { showLanguageFilterDialog() }
        }

        if (filters.isEmpty()) {
            if (!com.opensource.i2pradio.ui.PreferencesHelper.isToastMessagesDisabled(requireContext())) {
                Toast.makeText(requireContext(), getString(R.string.all_filters_applied), Toast.LENGTH_SHORT).show()
            }
            return
        }

        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.add_filter)
            .setItems(filters.toTypedArray()) { _, which ->
                actions[which]()
            }
            .show()
    }

    /**
     * Translate common genre names from English (RadioBrowser API) to localized strings.
     */
    private fun translateGenreName(englishName: String): String {
        val normalized = englishName.trim().lowercase()

        return when (normalized) {
            "alternative" -> getString(R.string.genre_alternative)
            "ambient" -> getString(R.string.genre_ambient)
            "blues" -> getString(R.string.genre_blues)
            "christian" -> getString(R.string.genre_christian)
            "classical" -> getString(R.string.genre_classical)
            "comedy" -> getString(R.string.genre_comedy)
            "country" -> getString(R.string.genre_country)
            "dance" -> getString(R.string.genre_dance)
            "edm" -> getString(R.string.genre_edm)
            "electronic" -> getString(R.string.genre_electronic)
            "folk" -> getString(R.string.genre_folk)
            "funk" -> getString(R.string.genre_funk)
            "gospel" -> getString(R.string.genre_gospel)
            "hip hop", "hip-hop", "hiphop" -> getString(R.string.genre_hip_hop)
            "indie" -> getString(R.string.genre_indie)
            "jazz" -> getString(R.string.genre_jazz)
            "k-pop", "kpop" -> getString(R.string.genre_k_pop)
            "latin" -> getString(R.string.genre_latin)
            "lo-fi", "lofi" -> getString(R.string.genre_lo_fi)
            "metal" -> getString(R.string.genre_metal)
            "news" -> getString(R.string.genre_news)
            "oldies" -> getString(R.string.genre_oldies)
            "pop" -> getString(R.string.genre_pop)
            "punk" -> getString(R.string.genre_punk)
            "r&b", "r and b", "rnb" -> getString(R.string.genre_r_and_b)
            "reggae" -> getString(R.string.genre_reggae)
            "rock" -> getString(R.string.genre_rock)
            "soul" -> getString(R.string.genre_soul)
            "sports" -> getString(R.string.genre_sports)
            "talk" -> getString(R.string.genre_talk)
            "world" -> getString(R.string.genre_world)
            "other" -> getString(R.string.genre_other)
            else -> englishName
        }
    }

    private fun playStation(station: RadioBrowserStation) {
        lifecycleScope.launch { repository.addToBrowseHistory(station) }
        playJob?.cancel()
        playJob = lifecycleScope.launch {
            // Use suspend function to check database for existing liked status
            val radioStation = repository.convertToRadioStationWithLikeStatus(station)
            radioViewModel.setCurrentStation(radioStation)
            radioViewModel.setBuffering(true)

            ContextCompat.startForegroundService(requireContext(), PlayIntentFactory.play(requireContext(), radioStation))
        }
    }

    /**
     * Play a privacy radio station (from Radio Registry API)
     */
    private fun playPrivacyStation(station: RadioRegistryStation) {
        playJob?.cancel()
        playJob = lifecycleScope.launch {
            // Convert to RadioBrowserStation to use shared like status checking
            val browserStation = RadioBrowserStation.fromRegistryStation(station)
            val radioStation = repository.convertToRadioStationWithLikeStatus(browserStation)
            radioViewModel.setCurrentStation(radioStation)
            radioViewModel.setBuffering(true)

            ContextCompat.startForegroundService(requireContext(), PlayIntentFactory.play(requireContext(), radioStation))
        }
    }

    /**
     * Like a privacy radio station (from Radio Registry API)
     * Converts to RadioBrowserStation and uses existing like logic
     */
    private fun likePrivacyStation(station: RadioRegistryStation) {
        val browserStation = RadioBrowserStation.fromRegistryStation(station)
        likeStation(browserStation)
    }

    private fun saveStation(station: RadioBrowserStation) {
        viewModel.saveStation(station)
        if (!com.opensource.i2pradio.ui.PreferencesHelper.isToastMessagesDisabled(requireContext())) {
            Toast.makeText(
                requireContext(),
                getString(R.string.station_saved, station.name),
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun removeStation(station: RadioBrowserStation) {
        viewModel.removeStation(station)
        if (!com.opensource.i2pradio.ui.PreferencesHelper.isToastMessagesDisabled(requireContext())) {
            Toast.makeText(
                requireContext(),
                getString(R.string.station_removed, station.name),
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun likeStation(station: RadioBrowserStation) {
        val wasLiked = viewModel.likedStationUuids.value?.contains(station.stationuuid) ?: false
        val wasSaved = viewModel.savedStationUuids.value?.contains(station.stationuuid) ?: false

        viewModel.toggleLike(station)

        lifecycleScope.launch {
            val updatedStation = repository.getStationInfoByUuid(station.stationuuid)

            if (!com.opensource.i2pradio.ui.PreferencesHelper.isToastMessagesDisabled(requireContext())) {
                if (!wasLiked) {
                    if (!wasSaved) {
                        Toast.makeText(
                            requireContext(),
                            getString(R.string.station_saved, station.name),
                            Toast.LENGTH_SHORT
                        ).show()
                    } else {
                        Toast.makeText(
                            requireContext(),
                            getString(R.string.station_added_to_favorites, station.name),
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                } else {
                    val stationAge = if (updatedStation != null) {
                        System.currentTimeMillis() - updatedStation.addedTimestamp
                    } else {
                        0L
                    }

                    val fiveMinutesInMillis = 5 * 60 * 1000
                    if (stationAge > fiveMinutesInMillis) {
                        Toast.makeText(
                            requireContext(),
                            getString(R.string.station_removed_from_favorites, station.name),
                            Toast.LENGTH_SHORT
                        ).show()
                    } else {
                        Toast.makeText(
                            requireContext(),
                            getString(R.string.station_removed, station.name),
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }

            radioViewModel.getCurrentStation()?.let { currentStation ->
                if (currentStation.radioBrowserUuid == station.stationuuid) {
                    // Use !wasLiked instead of querying database to avoid race condition
                    // (the database operation in viewModel.toggleLike is async)
                    radioViewModel.updateCurrentStationLikeState(!wasLiked)
                }
            }

            val broadcastIntent = Intent(MainActivity.BROADCAST_LIKE_STATE_CHANGED).apply {
                // Use !wasLiked to get the new state after toggle
                putExtra(MainActivity.EXTRA_IS_LIKED, !wasLiked)
                putExtra(MainActivity.EXTRA_STATION_ID, updatedStation?.id ?: -1L)
                putExtra(MainActivity.EXTRA_RADIO_BROWSER_UUID, station.stationuuid)
            }
            LocalBroadcastManager.getInstance(requireContext()).sendBroadcast(broadcastIntent)
        }
    }

    private fun showCountryFilterDialog() {
        val countries = viewModel.countries.value ?: return
        if (countries.isEmpty()) {
            if (!com.opensource.i2pradio.ui.PreferencesHelper.isToastMessagesDisabled(requireContext())) {
                Toast.makeText(requireContext(), R.string.loading_countries, Toast.LENGTH_SHORT).show()
            }
            return
        }

        val currentCountry = viewModel.selectedCountry.value
        var tempSelectedCountryIndex: Int? = if (currentCountry == null) {
            null
        } else {
            countries.indexOf(currentCountry).takeIf { it >= 0 }
        }

        val dialog = MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.select_country)
            .setView(createCountrySearchView(countries, tempSelectedCountryIndex) { selectedIndex ->
                tempSelectedCountryIndex = selectedIndex
            })
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                if (tempSelectedCountryIndex == null) {
                    viewModel.clearCountryFilter()
                    updateTitleAfterFilter()
                } else {
                    // Use addCountryFilter to keep current category (intelligent filtering)
                    viewModel.addCountryFilter(countries[tempSelectedCountryIndex!!])
                }
            }
            .create()

        dialog.show()
    }

    private fun showGenreFilterDialog() {
        // Check if we're in privacy mode - use Radio Registry genres instead
        if (viewModel.isInPrivacyMode()) {
            showRegistryGenreFilterDialog()
            return
        }

        val tags = viewModel.tags.value ?: return
        if (tags.isEmpty()) {
            if (!com.opensource.i2pradio.ui.PreferencesHelper.isToastMessagesDisabled(requireContext())) {
                Toast.makeText(requireContext(), R.string.loading_genres, Toast.LENGTH_SHORT).show()
            }
            return
        }

        val currentTag = viewModel.selectedTag.value
        var tempSelectedTagIndex: Int? = if (currentTag == null) {
            null
        } else {
            tags.indexOf(currentTag).takeIf { it >= 0 }
        }

        val dialog = MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.select_genre)
            .setView(createTagSearchView(tags, tempSelectedTagIndex) { selectedIndex ->
                tempSelectedTagIndex = selectedIndex
            })
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                if (tempSelectedTagIndex == null) {
                    viewModel.clearTagFilter()
                    updateTitleAfterFilter()
                } else {
                    // Use addTagFilter to keep current category (intelligent filtering)
                    viewModel.addTagFilter(tags[tempSelectedTagIndex!!])
                }
            }
            .create()

        dialog.show()
    }

    /**
     * Show genre filter dialog for privacy stations (Tor/I2P).
     * Uses Radio Registry genres instead of RadioBrowser tags.
     */
    private fun showRegistryGenreFilterDialog() {
        val genres = viewModel.registryGenres.value ?: return
        if (genres.isEmpty()) {
            if (!com.opensource.i2pradio.ui.PreferencesHelper.isToastMessagesDisabled(requireContext())) {
                Toast.makeText(requireContext(), R.string.loading_genres, Toast.LENGTH_SHORT).show()
            }
            return
        }

        val currentGenre = viewModel.selectedRegistryGenre.value
        var tempSelectedGenreIndex: Int? = if (currentGenre == null) {
            null
        } else {
            genres.indexOf(currentGenre).takeIf { it >= 0 }
        }

        val dialog = MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.select_genre)
            .setView(createRegistryGenreSearchView(genres, tempSelectedGenreIndex) { selectedIndex ->
                tempSelectedGenreIndex = selectedIndex
            })
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                if (tempSelectedGenreIndex == null) {
                    viewModel.clearRegistryGenreFilter()
                } else {
                    viewModel.filterByRegistryGenre(genres[tempSelectedGenreIndex!!])
                }
            }
            .create()

        dialog.show()
    }

    /**
     * Create a searchable view for Radio Registry genres.
     */
    private fun createRegistryGenreSearchView(
        genres: List<String>,
        selectedIndex: Int?,
        onGenreSelected: (Int?) -> Unit
    ): View {
        val context = requireContext()
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 8, 0, 0)
        }

        val searchInput = TextInputEditText(context).apply {
            hint = getString(R.string.search_genres)
            inputType = android.text.InputType.TYPE_CLASS_TEXT
        }

        val searchLayout = TextInputLayout(context).apply {
            boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_FILLED
            isHintEnabled = true
            endIconMode = TextInputLayout.END_ICON_CLEAR_TEXT
            setStartIconDrawable(R.drawable.ic_search)
            addView(searchInput)
        }

        container.addView(searchLayout, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            setMargins(24, 0, 24, 8)
        })

        val divider = View(context).apply {
            val dividerColor = com.google.android.material.color.MaterialColors.getColor(
                this,
                com.google.android.material.R.attr.colorOutlineVariant
            )
            setBackgroundColor(dividerColor)
        }
        container.addView(divider, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            1
        ))

        val recyclerView = RecyclerView(context).apply {
            layoutManager = LinearLayoutManager(context)
            val maxHeight = (400 * resources.displayMetrics.density).toInt()
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                maxHeight
            )
            clipToPadding = false
            setPadding(0, 8, 0, 0)
        }

        var filteredGenres = genres.toList()
        val adapter = RegistryGenreAdapter(filteredGenres, selectedIndex, onGenreSelected)
        recyclerView.adapter = adapter

        searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                val query = s?.toString() ?: ""
                filteredGenres = if (query.isEmpty()) {
                    genres
                } else {
                    genres.filter { it.contains(query, ignoreCase = true) }
                }
                adapter.updateGenres(filteredGenres)
            }
        })

        container.addView(recyclerView)
        return container
    }

    /**
     * Adapter for Radio Registry genres in the filter dialog.
     */
    private inner class RegistryGenreAdapter(
        private var genres: List<String>,
        private val initialSelectedIndex: Int?,
        private val onGenreSelected: (Int?) -> Unit
    ) : RecyclerView.Adapter<RegistryGenreAdapter.ViewHolder>() {

        private var selectedPosition: Int = -1
        private val originalGenres = genres

        init {
            selectedPosition = initialSelectedIndex ?: -1
        }

        inner class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
            val textView: TextView? = view.findViewById(android.R.id.text1)
            val radioButton: android.widget.RadioButton? = view.findViewById(R.id.radio_button)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val view = LayoutInflater.from(parent.context).inflate(
                R.layout.item_genre_choice, parent, false
            )
            return ViewHolder(view)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            if (position >= itemCount) return

            if (position == 0) {
                holder.textView?.text = getString(R.string.filter_all_genres)
                holder.radioButton?.isChecked = selectedPosition == -1

                holder.itemView.setOnClickListener {
                    selectedPosition = -1
                    notifyDataSetChanged()
                    onGenreSelected(null)
                }
            } else {
                val genre = genres[position - 1]
                holder.textView?.text = genre

                val originalIndex = originalGenres.indexOf(genre)
                holder.radioButton?.isChecked = selectedPosition == originalIndex

                holder.itemView.setOnClickListener {
                    selectedPosition = originalIndex
                    notifyDataSetChanged()
                    onGenreSelected(originalIndex)
                }
            }
        }

        override fun getItemCount() = genres.size + 1

        fun updateGenres(newGenres: List<String>) {
            genres = newGenres
            notifyDataSetChanged()
        }
    }

    private fun showLanguageFilterDialog() {
        val languages = viewModel.languages.value ?: return
        if (languages.isEmpty()) {
            if (!com.opensource.i2pradio.ui.PreferencesHelper.isToastMessagesDisabled(requireContext())) {
                Toast.makeText(requireContext(), R.string.loading_languages, Toast.LENGTH_SHORT).show()
            }
            return
        }

        val currentLanguage = viewModel.selectedLanguage.value
        var tempSelectedLanguageIndex: Int? = if (currentLanguage == null) {
            null
        } else {
            languages.indexOf(currentLanguage).takeIf { it >= 0 }
        }

        val dialog = MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.select_language)
            .setView(createLanguageSearchView(languages, tempSelectedLanguageIndex) { selectedIndex ->
                tempSelectedLanguageIndex = selectedIndex
            })
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                if (tempSelectedLanguageIndex == null) {
                    viewModel.clearLanguageFilter()
                    updateTitleAfterFilter()
                } else {
                    // Use addLanguageFilter to keep current category (intelligent filtering)
                    viewModel.addLanguageFilter(languages[tempSelectedLanguageIndex!!])
                }
            }
            .create()

        dialog.show()
    }

    private fun createCountrySearchView(
        countries: List<com.opensource.i2pradio.data.radiobrowser.CountryInfo>,
        selectedIndex: Int?,
        onCountrySelected: (Int?) -> Unit
    ): View {
        val context = requireContext()
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 8, 0, 0)
        }

        val searchInput = TextInputEditText(context).apply {
            hint = getString(R.string.search_countries)
            inputType = android.text.InputType.TYPE_CLASS_TEXT
        }

        val searchLayout = com.google.android.material.textfield.TextInputLayout(context).apply {
            boxBackgroundMode = com.google.android.material.textfield.TextInputLayout.BOX_BACKGROUND_FILLED
            isHintEnabled = true
            endIconMode = com.google.android.material.textfield.TextInputLayout.END_ICON_CLEAR_TEXT
            setStartIconDrawable(R.drawable.ic_search)
            addView(searchInput)
        }

        container.addView(searchLayout, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            setMargins(24, 0, 24, 8)
        })

        val divider = View(context).apply {
            val dividerColor = com.google.android.material.color.MaterialColors.getColor(
                this,
                com.google.android.material.R.attr.colorOutlineVariant
            )
            setBackgroundColor(dividerColor)
        }
        container.addView(divider, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            1
        ))

        val recyclerView = RecyclerView(context).apply {
            layoutManager = LinearLayoutManager(context)
            val maxHeight = (400 * resources.displayMetrics.density).toInt()
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                maxHeight
            )
            clipToPadding = false
            setPadding(0, 8, 0, 0)
        }

        var filteredCountries = countries.toList()
        val adapter = CountryAdapter(filteredCountries, selectedIndex, onCountrySelected)
        recyclerView.adapter = adapter

        searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                val query = s?.toString() ?: ""
                filteredCountries = if (query.isEmpty()) {
                    countries
                } else {
                    countries.filter { it.name.contains(query, ignoreCase = true) }
                }
                adapter.updateCountries(filteredCountries)
            }
        })

        container.addView(recyclerView)
        return container
    }

    private fun createTagSearchView(
        tags: List<com.opensource.i2pradio.data.radiobrowser.TagInfo>,
        selectedIndex: Int?,
        onTagSelected: (Int?) -> Unit
    ): View {
        val context = requireContext()
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 8, 0, 0)
        }

        val searchInput = TextInputEditText(context).apply {
            hint = getString(R.string.search_genres)
            inputType = android.text.InputType.TYPE_CLASS_TEXT
        }

        val searchLayout = com.google.android.material.textfield.TextInputLayout(context).apply {
            boxBackgroundMode = com.google.android.material.textfield.TextInputLayout.BOX_BACKGROUND_FILLED
            isHintEnabled = true
            endIconMode = com.google.android.material.textfield.TextInputLayout.END_ICON_CLEAR_TEXT
            setStartIconDrawable(R.drawable.ic_search)
            addView(searchInput)
        }

        container.addView(searchLayout, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            setMargins(24, 0, 24, 8)
        })

        val divider = View(context).apply {
            val dividerColor = com.google.android.material.color.MaterialColors.getColor(
                this,
                com.google.android.material.R.attr.colorOutlineVariant
            )
            setBackgroundColor(dividerColor)
        }
        container.addView(divider, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            1
        ))

        val recyclerView = RecyclerView(context).apply {
            layoutManager = LinearLayoutManager(context)
            val maxHeight = (400 * resources.displayMetrics.density).toInt()
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                maxHeight
            )
            clipToPadding = false
            setPadding(0, 8, 0, 0)
        }

        var filteredTags = tags.toList()
        val adapter = TagAdapter(filteredTags, selectedIndex, onTagSelected)
        recyclerView.adapter = adapter

        searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                val query = s?.toString() ?: ""
                filteredTags = if (query.isEmpty()) {
                    tags
                } else {
                    tags.filter { tag ->
                        val englishName = tag.name
                        val translatedName = translateGenreName(tag.name)
                        englishName.contains(query, ignoreCase = true) ||
                        translatedName.contains(query, ignoreCase = true)
                    }
                }
                adapter.updateTags(filteredTags)
            }
        })

        container.addView(recyclerView)
        return container
    }

    private fun createLanguageSearchView(
        languages: List<com.opensource.i2pradio.data.radiobrowser.LanguageInfo>,
        selectedIndex: Int?,
        onLanguageSelected: (Int?) -> Unit
    ): View {
        val context = requireContext()
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 8, 0, 0)
        }

        val searchInput = TextInputEditText(context).apply {
            hint = getString(R.string.search_languages)
            inputType = android.text.InputType.TYPE_CLASS_TEXT
        }

        val searchLayout = com.google.android.material.textfield.TextInputLayout(context).apply {
            boxBackgroundMode = com.google.android.material.textfield.TextInputLayout.BOX_BACKGROUND_FILLED
            isHintEnabled = true
            endIconMode = com.google.android.material.textfield.TextInputLayout.END_ICON_CLEAR_TEXT
            setStartIconDrawable(R.drawable.ic_search)
            addView(searchInput)
        }

        container.addView(searchLayout, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            setMargins(24, 0, 24, 8)
        })

        val divider = View(context).apply {
            val dividerColor = com.google.android.material.color.MaterialColors.getColor(
                this,
                com.google.android.material.R.attr.colorOutlineVariant
            )
            setBackgroundColor(dividerColor)
        }
        container.addView(divider, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            1
        ))

        val recyclerView = RecyclerView(context).apply {
            layoutManager = LinearLayoutManager(context)
            val maxHeight = (400 * resources.displayMetrics.density).toInt()
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                maxHeight
            )
            clipToPadding = false
            setPadding(0, 8, 0, 0)
        }

        var filteredLanguages = languages.toList()
        val adapter = LanguageAdapter(filteredLanguages, selectedIndex, onLanguageSelected)
        recyclerView.adapter = adapter

        searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                val query = s?.toString() ?: ""
                filteredLanguages = if (query.isEmpty()) {
                    languages
                } else {
                    languages.filter { it.name.contains(query, ignoreCase = true) }
                }
                adapter.updateLanguages(filteredLanguages)
            }
        })

        container.addView(recyclerView)
        return container
    }

    // Inner adapter classes for filter dialogs

    private inner class CountryAdapter(
        private var countries: List<com.opensource.i2pradio.data.radiobrowser.CountryInfo>,
        private val initialSelectedIndex: Int?,
        private val onCountrySelected: (Int?) -> Unit
    ) : RecyclerView.Adapter<CountryAdapter.ViewHolder>() {

        private var selectedPosition: Int = -1
        private val originalCountries = countries

        init {
            selectedPosition = initialSelectedIndex ?: -1
        }

        fun updateCountries(newCountries: List<com.opensource.i2pradio.data.radiobrowser.CountryInfo>) {
            countries = newCountries
            notifyDataSetChanged()
        }

        inner class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
            val textView: TextView? = view.findViewById(android.R.id.text1)
            val radioButton: android.widget.RadioButton? = view.findViewById(R.id.radio_button)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val view = LayoutInflater.from(parent.context).inflate(
                R.layout.item_genre_choice, parent, false
            )
            return ViewHolder(view)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            if (position >= itemCount) return

            if (position == 0) {
                holder.textView?.text = getString(R.string.filter_all_countries)
                holder.radioButton?.isChecked = selectedPosition == -1

                holder.itemView.setOnClickListener {
                    selectedPosition = -1
                    notifyDataSetChanged()
                    onCountrySelected(null)
                }
            } else {
                val country = countries[position - 1]
                holder.textView?.text = "${country.name} (${country.stationCount})"

                val originalIndex = originalCountries.indexOf(country)
                holder.radioButton?.isChecked = selectedPosition == originalIndex

                holder.itemView.setOnClickListener {
                    selectedPosition = originalIndex
                    notifyDataSetChanged()
                    onCountrySelected(originalIndex)
                }
            }
        }

        override fun getItemCount() = countries.size + 1
    }

    private inner class TagAdapter(
        private var tags: List<com.opensource.i2pradio.data.radiobrowser.TagInfo>,
        private val initialSelectedIndex: Int?,
        private val onTagSelected: (Int?) -> Unit
    ) : RecyclerView.Adapter<TagAdapter.ViewHolder>() {

        private var selectedPosition: Int = -1
        private val originalTags = tags

        init {
            selectedPosition = initialSelectedIndex ?: -1
        }

        fun updateTags(newTags: List<com.opensource.i2pradio.data.radiobrowser.TagInfo>) {
            tags = newTags
            notifyDataSetChanged()
        }

        inner class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
            val textView: TextView? = view.findViewById(android.R.id.text1)
            val radioButton: android.widget.RadioButton? = view.findViewById(R.id.radio_button)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val view = LayoutInflater.from(parent.context).inflate(
                R.layout.item_genre_choice, parent, false
            )
            return ViewHolder(view)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            if (position >= itemCount) return

            if (position == 0) {
                holder.textView?.text = getString(R.string.filter_all_genres)
                holder.radioButton?.isChecked = selectedPosition == -1

                holder.itemView.setOnClickListener {
                    selectedPosition = -1
                    notifyDataSetChanged()
                    onTagSelected(null)
                }
            } else {
                val tag = tags[position - 1]
                val displayName = translateGenreName(tag.name)
                holder.textView?.text = "$displayName (${tag.stationCount})"

                val originalIndex = originalTags.indexOf(tag)
                holder.radioButton?.isChecked = selectedPosition == originalIndex

                holder.itemView.setOnClickListener {
                    selectedPosition = originalIndex
                    notifyDataSetChanged()
                    onTagSelected(originalIndex)
                }
            }
        }

        override fun getItemCount() = tags.size + 1
    }

    private inner class LanguageAdapter(
        private var languages: List<com.opensource.i2pradio.data.radiobrowser.LanguageInfo>,
        private val initialSelectedIndex: Int?,
        private val onLanguageSelected: (Int?) -> Unit
    ) : RecyclerView.Adapter<LanguageAdapter.ViewHolder>() {

        private var selectedPosition: Int = -1
        private val originalLanguages = languages

        init {
            selectedPosition = initialSelectedIndex ?: -1
        }

        fun updateLanguages(newLanguages: List<com.opensource.i2pradio.data.radiobrowser.LanguageInfo>) {
            languages = newLanguages
            notifyDataSetChanged()
        }

        inner class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
            val textView: TextView? = view.findViewById(android.R.id.text1)
            val radioButton: android.widget.RadioButton? = view.findViewById(R.id.radio_button)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val view = LayoutInflater.from(parent.context).inflate(
                R.layout.item_genre_choice, parent, false
            )
            return ViewHolder(view)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            if (position >= itemCount) return

            if (position == 0) {
                holder.textView?.text = getString(R.string.filter_all_languages)
                holder.radioButton?.isChecked = selectedPosition == -1

                holder.itemView.setOnClickListener {
                    selectedPosition = -1
                    notifyDataSetChanged()
                    onLanguageSelected(null)
                }
            } else {
                val language = languages[position - 1]
                holder.textView?.text = "${language.name} (${language.stationCount})"

                val originalIndex = originalLanguages.indexOf(language)
                holder.radioButton?.isChecked = selectedPosition == originalIndex

                holder.itemView.setOnClickListener {
                    selectedPosition = originalIndex
                    notifyDataSetChanged()
                    onLanguageSelected(originalIndex)
                }
            }
        }

        override fun getItemCount() = languages.size + 1
    }

    override fun onResume() {
        super.onResume()
        val filter = IntentFilter(MainActivity.BROADCAST_LIKE_STATE_CHANGED)
        LocalBroadcastManager.getInstance(requireContext()).registerReceiver(likeStateReceiver, filter)

        // Refresh saved/liked state when returning to this fragment
        // This catches changes made in other screens (e.g., deleting a station in library)
        backToDiscovery.isEnabled = isInResultsMode
        viewModel.refreshLikedAndSavedUuids()
        refreshCarouselLikeStates()

        // Refresh API disabled status when returning from settings
        // This ensures UI adapts if user changed Network & API settings
        viewModel.refreshApiDisabledStatus()
        viewModel.refreshTorWarning()
    }

    override fun onPause() {
        super.onPause()
        backToDiscovery.isEnabled = false // the next tab stays started, and Back there is not for us
        LocalBroadcastManager.getInstance(requireContext()).unregisterReceiver(likeStateReceiver)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        searchDebounceRunnable?.let { resultsSearchInput.removeCallbacks(it) }

        sections.forEach { it.list.showCarousel(null, loading = false) }
    }
}
