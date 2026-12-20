package com.iptv.bongda.tv.ui

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import coil.load
import com.iptv.bongda.tv.R
import com.iptv.bongda.tv.data.AggregatorRepository
import com.iptv.bongda.tv.databinding.ActivityMainBinding
import com.iptv.bongda.tv.model.FeedResult
import com.iptv.bongda.tv.model.FootballItem
import com.iptv.bongda.tv.model.FootballSubFilter
import com.iptv.bongda.tv.model.MainTab
import com.iptv.bongda.tv.model.SectionRow
import com.iptv.bongda.tv.model.SportType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var repo: AggregatorRepository
    private lateinit var sectionAdapter: SectionRowAdapter

    private var currentFeed: FeedResult? = null
    private var currentTab = MainTab.FOOTBALL
    private var currentFootballFilter = FootballSubFilter.ALL
    private var currentOtherSportFilter: SportType? = null // null = all other sports
    private var loadJob: Job? = null

    private val vnTz: TimeZone = TimeZone.getTimeZone("Asia/Ho_Chi_Minh")
    private val spotTimeFormat = SimpleDateFormat("HH:mm dd/MM", Locale.getDefault()).apply {
        timeZone = vnTz
    }
    private val spotHourFormat = SimpleDateFormat("HH:mm", Locale.getDefault()).apply {
        timeZone = vnTz
    }

    private val otherSportOrder = listOf(
        SportType.BASKETBALL,
        SportType.VOLLEYBALL,
        SportType.TENNIS,
        SportType.ESPORTS,
        SportType.OTHER
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        repo = AggregatorRepository(this)
        sectionAdapter = SectionRowAdapter(
            onItemClick = { item -> openPlayer(item) },
            onItemFocus = { item -> updateSpotlight(item) }
        )
        binding.rvSections.setItemSpacing(10)
        binding.rvSections.adapter = sectionAdapter
        // Cho phép D-pad rời lưới lên hàng nút lọc phía trên khi đang ở hàng đầu tiên
        allowFocusOutOfGrid(binding.rvSections.layoutManager)

        setupButtons()
        loadData()
    }

    private fun allowFocusOutOfGrid(layoutManager: androidx.recyclerview.widget.RecyclerView.LayoutManager?) {
        if (layoutManager == null) return
        try {
            val method = layoutManager.javaClass.getMethod(
                "setFocusOutAllowed",
                Boolean::class.javaPrimitiveType,
                Boolean::class.javaPrimitiveType
            )
            method.isAccessible = true
            method.invoke(layoutManager, true, true)
        } catch (_: Throwable) {
            // Leanback GridLayoutManager is package-private; ignore if API changes.
        }
    }

    private fun setupButtons() {
        binding.btnTabFootball.setOnClickListener { switchTab(MainTab.FOOTBALL) }
        binding.btnTabOtherSports.setOnClickListener { switchTab(MainTab.OTHER_SPORTS) }
        binding.btnTabHighlight.setOnClickListener { switchTab(MainTab.HIGHLIGHT) }
        binding.btnRefresh.setOnClickListener { loadData() }
        binding.btnSettings.setOnClickListener {
            SettingsDialogFragment { loadData() }.show(supportFragmentManager, "settings")
        }
        updateTabButtons()
    }

    private fun switchTab(tab: MainTab) {
        currentTab = tab
        updateTabButtons()
        renderRows()
    }

    private fun updateTabButtons() {
        binding.btnTabFootball.isSelected = currentTab == MainTab.FOOTBALL
        binding.btnTabOtherSports.isSelected = currentTab == MainTab.OTHER_SPORTS
        binding.btnTabHighlight.isSelected = currentTab == MainTab.HIGHLIGHT

        val feed = currentFeed
        if (feed != null) {
            val footballCount = feed.matches.count { it.sportType == SportType.FOOTBALL }
            val otherCount = feed.matches.count { it.sportType != SportType.FOOTBALL }
            binding.btnTabFootball.text = if (footballCount > 0) "Bóng đá ($footballCount)" else getString(R.string.btn_tab_football)
            binding.btnTabOtherSports.text = if (otherCount > 0) "Thể thao khác ($otherCount)" else getString(R.string.btn_tab_other_sports)
            binding.btnTabHighlight.text = if (feed.highlights.isNotEmpty()) "Highlight (${feed.highlights.size})" else getString(R.string.btn_tab_highlight)
        } else {
            binding.btnTabFootball.setText(R.string.btn_tab_football)
            binding.btnTabOtherSports.setText(R.string.btn_tab_other_sports)
            binding.btnTabHighlight.setText(R.string.btn_tab_highlight)
        }
    }

    private fun loadData() {
        loadJob?.cancel()
        val startMs = System.currentTimeMillis()
        val hadDataBefore = currentFeed != null &&
            (currentFeed!!.matches.isNotEmpty() || currentFeed!!.highlights.isNotEmpty())
        if (!hadDataBefore) {
            binding.progressLoading.visibility = View.VISIBLE
        }
        binding.tvEmpty.visibility = View.GONE
        binding.tvStatus.text = getString(R.string.loading_matches)

        var hasFocusedRows = false

        fun applyFeed(feed: FeedResult, isFinal: Boolean) {
            currentFeed = feed
            updateTabButtons()
            val liveCount = feed.matches.count { it.isLive }
            val elapsedSec = String.format(Locale.US, "%.1fs", (System.currentTimeMillis() - startMs) / 1000.0)
            binding.tvStatus.text = if (isFinal) {
                "$liveCount LIVE • ${feed.matches.size} trận ($elapsedSec)"
            } else {
                "$liveCount LIVE • ${feed.matches.size} trận"
            }
            val hadRows = renderRows()
            if (hadRows) {
                binding.progressLoading.visibility = View.GONE
                if (!hasFocusedRows) {
                    hasFocusedRows = true
                    binding.rvSections.post {
                        if (binding.rvSections.childCount > 0) {
                            binding.rvSections.requestFocus()
                        }
                    }
                }
            }
        }

        loadJob = lifecycleScope.launch {
            try {
                val finalFeed = repo.loadFeedProgressive { partial ->
                    applyFeed(partial, isFinal = false)
                }
                applyFeed(finalFeed, isFinal = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (currentFeed == null) {
                    binding.tvStatus.text = "Lỗi tải dữ liệu: ${e.message}"
                    binding.tvEmpty.setText(R.string.empty_matches)
                    binding.tvEmpty.visibility = View.VISIBLE
                    binding.spotlightPanel.visibility = View.GONE
                }
            } finally {
                binding.progressLoading.visibility = View.GONE
            }
        }
    }

    private fun startEndOfTodayEpochSec(): Pair<Long, Long> {
        val cal = Calendar.getInstance(vnTz)
        cal.set(Calendar.HOUR_OF_DAY, 0)
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        val start = cal.timeInMillis / 1000L
        cal.add(Calendar.DAY_OF_YEAR, 1)
        val end = cal.timeInMillis / 1000L
        return start to end
    }

    private fun isUpcomingToday(item: FootballItem, todayRange: Pair<Long, Long>, nowSec: Long): Boolean {
        val ts = item.startTimeEpochSec
        return ts in todayRange.first until todayRange.second && ts >= nowSec - 30L * 60L
    }

    private fun isFutureUpcoming(item: FootballItem, todayRange: Pair<Long, Long>): Boolean {
        val ts = item.startTimeEpochSec
        return ts <= 0L || ts >= todayRange.second
    }

    private fun renderSubFilters(feed: FeedResult, focusSelectedChip: Boolean = false) {
        val bar = binding.subFilterBar
        bar.removeAllViews()

        when (currentTab) {
            MainTab.FOOTBALL -> {
                val football = feed.matches.filter { it.sportType == SportType.FOOTBALL }
                if (football.isEmpty()) {
                    binding.subFilterScroll.visibility = View.GONE
                    return
                }
                val todayRange = startEndOfTodayEpochSec()
                val nowSec = System.currentTimeMillis() / 1000L
                val liveCount = football.count { it.isLive }
                val todayCount = football.count { !it.isLive && isUpcomingToday(it, todayRange, nowSec) }
                val upcomingCount = football.count { !it.isLive && isFutureUpcoming(it, todayRange) }

                val chips = listOf(
                    Triple(FootballSubFilter.ALL, "Tất cả (${football.size})", true),
                    Triple(FootballSubFilter.LIVE, "Đang live ($liveCount)", liveCount > 0),
                    Triple(FootballSubFilter.TODAY, "Hôm nay ($todayCount)", todayCount > 0),
                    Triple(FootballSubFilter.UPCOMING, "Sắp tới ($upcomingCount)", upcomingCount > 0)
                ).filter { it.third || it.first == currentFootballFilter }

                binding.subFilterScroll.visibility = View.VISIBLE
                chips.forEachIndexed { idx, (filter, label, _) ->
                    val btn = makeChipButton(label, currentFootballFilter == filter) {
                        currentFootballFilter = filter
                        renderRows(focusSelectedChip = true)
                    }
                    bar.addView(btn)
                    if (focusSelectedChip && currentFootballFilter == filter) {
                        btn.post { btn.requestFocus() }
                    }
                }
            }
            MainTab.OTHER_SPORTS -> {
                val others = feed.matches.filter { it.sportType != SportType.FOOTBALL }
                if (others.isEmpty()) {
                    binding.subFilterScroll.visibility = View.GONE
                    return
                }
                val counts = others.groupingBy { it.sportType }.eachCount()
                if (currentOtherSportFilter != null && (counts[currentOtherSportFilter] ?: 0) == 0) {
                    currentOtherSportFilter = null
                }
                binding.subFilterScroll.visibility = View.VISIBLE
                val allBtn = makeChipButton("Tất cả (${others.size})", currentOtherSportFilter == null) {
                    currentOtherSportFilter = null
                    renderRows(focusSelectedChip = true)
                }
                bar.addView(allBtn)
                if (focusSelectedChip && currentOtherSportFilter == null) {
                    allBtn.post { allBtn.requestFocus() }
                }
                otherSportOrder.forEach { sport ->
                    val count = counts[sport] ?: 0
                    if (count > 0) {
                        val btn = makeChipButton("${sport.label} ($count)", currentOtherSportFilter == sport) {
                            currentOtherSportFilter = sport
                            renderRows(focusSelectedChip = true)
                        }
                        bar.addView(btn)
                        if (focusSelectedChip && currentOtherSportFilter == sport) {
                            btn.post { btn.requestFocus() }
                        }
                    }
                }
            }
            MainTab.HIGHLIGHT -> {
                binding.subFilterScroll.visibility = View.GONE
            }
        }
    }

    private fun makeChipButton(label: String, selected: Boolean, onClick: () -> Unit): Button {
        val dp = resources.displayMetrics.density
        return Button(this).apply {
            text = label
            isAllCaps = false
            textSize = 12f
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_primary))
            setBackgroundResource(R.drawable.pill_btn_selector)
            setPadding((14 * dp).toInt(), 0, (14 * dp).toInt(), 0)
            isFocusable = true
            isClickable = true
            isSelected = selected
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                (30 * dp).toInt()
            ).apply {
                marginEnd = (8 * dp).toInt()
            }
            setOnClickListener { onClick() }
        }
    }

    private fun renderRows(focusSelectedChip: Boolean = false): Boolean {
        val feed = currentFeed ?: return false
        renderSubFilters(feed, focusSelectedChip)
        val rows = ArrayList<SectionRow>()

        val matchPriorityComparator = compareByDescending<FootballItem> { it.sourceCount }
            .then(AggregatorRepository.MATCH_TIME_ASC_COMPARATOR)

        when (currentTab) {
            MainTab.FOOTBALL -> {
                val football = feed.matches.filter { it.sportType == SportType.FOOTBALL }
                val todayRange = startEndOfTodayEpochSec()
                val nowSec = System.currentTimeMillis() / 1000L

                val liveNow = football.filter { it.isLive }.sortedWith(matchPriorityComparator)
                val todayLater = football.filter { !it.isLive && isUpcomingToday(it, todayRange, nowSec) }
                    .sortedWith(AggregatorRepository.MATCH_TIME_ASC_COMPARATOR)
                val upcomingLater = football.filter { !it.isLive && isFutureUpcoming(it, todayRange) }
                    .sortedWith(AggregatorRepository.MATCH_TIME_ASC_COMPARATOR)

                when (currentFootballFilter) {
                    FootballSubFilter.ALL -> {
                        if (liveNow.isNotEmpty()) rows.add(SectionRow("Đang Trực Tiếp", liveNow))
                        if (todayLater.isNotEmpty()) rows.add(SectionRow("Hôm Nay", todayLater))
                        if (upcomingLater.isNotEmpty()) rows.add(SectionRow("Sắp Tới", upcomingLater))
                    }
                    FootballSubFilter.LIVE -> {
                        if (liveNow.isNotEmpty()) rows.add(SectionRow("Đang Trực Tiếp", liveNow))
                    }
                    FootballSubFilter.TODAY -> {
                        if (todayLater.isNotEmpty()) rows.add(SectionRow("Hôm Nay", todayLater))
                    }
                    FootballSubFilter.UPCOMING -> {
                        if (upcomingLater.isNotEmpty()) rows.add(SectionRow("Sắp Tới", upcomingLater))
                    }
                }
            }
            MainTab.OTHER_SPORTS -> {
                val others = feed.matches.filter { it.sportType != SportType.FOOTBALL }
                val selectedSport = currentOtherSportFilter
                if (selectedSport == null) {
                    val liveOther = others.filter { it.isLive }.sortedWith(matchPriorityComparator)
                    if (liveOther.isNotEmpty()) {
                        rows.add(SectionRow("Đang Trực Tiếp", liveOther))
                    }
                    otherSportOrder.forEach { sport ->
                        val list = others.filter { it.sportType == sport }
                            .sortedWith(
                                compareByDescending<FootballItem> { it.isLive }
                                    .then(matchPriorityComparator)
                            )
                        if (list.isNotEmpty()) {
                            rows.add(SectionRow(sport.label, list))
                        }
                    }
                } else {
                    val filtered = others.filter { it.sportType == selectedSport }
                    val live = filtered.filter { it.isLive }.sortedWith(matchPriorityComparator)
                    val scheduled = filtered.filter { !it.isLive }
                        .sortedWith(AggregatorRepository.MATCH_TIME_ASC_COMPARATOR)
                    if (live.isNotEmpty()) rows.add(SectionRow("Đang Trực Tiếp • ${selectedSport.label}", live))
                    if (scheduled.isNotEmpty()) rows.add(SectionRow("Lịch Thi Đấu • ${selectedSport.label}", scheduled))
                }
            }
            MainTab.HIGHLIGHT -> {
                feed.highlights.groupBy { it.provider }.forEach { (provider, list) ->
                    if (list.isNotEmpty()) {
                        rows.add(SectionRow("Highlight • $provider", list))
                    }
                }
            }
        }

        sectionAdapter.submitList(rows)
        val firstItem = rows.firstOrNull()?.items?.firstOrNull()
        if (firstItem != null) {
            updateSpotlight(firstItem)
        } else {
            binding.spotlightPanel.visibility = View.GONE
        }
        binding.tvEmpty.setText(
            if (currentTab == MainTab.OTHER_SPORTS) R.string.empty_other_sports else R.string.empty_matches
        )
        binding.tvEmpty.visibility = if (rows.isEmpty()) View.VISIBLE else View.GONE
        return rows.isNotEmpty()
    }

    private fun updateSpotlight(item: FootballItem) {
        binding.spotlightPanel.visibility = View.VISIBLE
        binding.tvSpotTitle.text = if (item.scoreText.isNotEmpty() && item.homeTeam.isNotEmpty() && item.awayTeam.isNotEmpty()) {
            "${item.homeTeam}  ${item.scoreText}  ${item.awayTeam}"
        } else {
            item.title
        }
        val providersShort = item.distinctProviderNames.let { list ->
            if (list.size <= 5) list.joinToString(" • ")
            else "${list.take(5).joinToString(" • ")} (+${list.size - 5})"
        }
        binding.tvSpotProvider.text = if (item.type != "highlight" && item.sourceCount > 1) {
            "${item.sourceCount} nguồn: $providersShort"
        } else {
            "Nguồn: ${item.provider}"
        }

        when {
            item.isLive -> {
                val since = if (item.startTimeEpochSec > 0L) {
                    " từ ${spotHourFormat.format(Date(item.startTimeEpochSec * 1000L))}"
                } else ""
                val phase = if (item.statusLabel.isNotEmpty() && !item.statusLabel.equals("LIVE", ignoreCase = true)) {
                    " (${item.statusLabel})"
                } else ""
                binding.tvSpotBadge.text = "• ĐANG TRỰC TIẾP$since$phase"
                binding.tvSpotBadge.background = ContextCompat.getDrawable(this, R.drawable.badge_live_bg)
            }
            item.type == "highlight" -> {
                binding.tvSpotBadge.text = "HIGHLIGHT"
                binding.tvSpotBadge.background = ContextCompat.getDrawable(this, R.drawable.badge_highlight_bg)
            }
            item.startTimeEpochSec > 0 -> {
                binding.tvSpotBadge.text = "LỊCH ĐÁ ${spotTimeFormat.format(Date(item.startTimeEpochSec * 1000L))}"
                binding.tvSpotBadge.background = ContextCompat.getDrawable(this, R.drawable.badge_upcoming_bg)
            }
            else -> {
                binding.tvSpotBadge.text = "TRỰC TIẾP"
                binding.tvSpotBadge.background = ContextCompat.getDrawable(this, R.drawable.badge_upcoming_bg)
            }
        }

        binding.tvSpotMeta.text = buildString {
            if (item.type != "highlight" && item.sportType != SportType.FOOTBALL) {
                append(item.sportType.label)
            }
            if (item.league.isNotEmpty() && !item.league.equals(item.sportType.label, ignoreCase = true)) {
                if (isNotEmpty()) append("  •  ")
                append(item.league)
            }
            if (item.commentator.isNotEmpty()) {
                if (isNotEmpty()) append("  •  ")
                append("BLV: ${item.commentator}")
            }
            if (item.startTimeEpochSec > 0) {
                if (isNotEmpty()) append("  •  ")
                append(spotTimeFormat.format(Date(item.startTimeEpochSec * 1000L)))
            }
        }.ifEmpty { "Bấm OK trên remote để xem ngay" }

        if (item.type == "highlight" && item.poster.isNotEmpty()) {
            binding.ivSpotPoster.visibility = View.VISIBLE
            binding.layoutSpotTeams.visibility = View.GONE
            binding.ivSpotPoster.load(item.poster) {
                size(480, 270)
                crossfade(true)
            }
        } else {
            binding.ivSpotPoster.visibility = View.GONE
            binding.layoutSpotTeams.visibility = View.VISIBLE
            binding.ivSpotHome.load(item.homeLogo.ifEmpty { null }) {
                size(200, 200)
                placeholder(R.drawable.ic_team_placeholder)
                error(R.drawable.ic_team_placeholder)
                crossfade(true)
            }
            binding.ivSpotAway.load(item.awayLogo.ifEmpty { null }) {
                size(200, 200)
                placeholder(R.drawable.ic_team_placeholder)
                error(R.drawable.ic_team_placeholder)
                crossfade(true)
            }
        }
    }

    private fun openPlayer(item: FootballItem) {
        val intent = Intent(this, PlayerActivity::class.java).apply {
            putExtra(PlayerActivity.EXTRA_ITEM, item)
        }
        startActivity(intent)
    }
}
