package com.iptv.bongda.tv.ui

import android.content.Intent
import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import coil.load
import com.iptv.bongda.tv.R
import com.iptv.bongda.tv.data.AggregatorRepository
import com.iptv.bongda.tv.databinding.ActivityMainBinding
import com.iptv.bongda.tv.model.ContentFilter
import com.iptv.bongda.tv.model.FeedResult
import com.iptv.bongda.tv.model.FootballItem
import com.iptv.bongda.tv.model.SectionRow
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var repo: AggregatorRepository
    private lateinit var sectionAdapter: SectionRowAdapter

    private var currentFeed: FeedResult? = null
    private var currentFilter = ContentFilter.ALL

    private val spotTimeFormat = SimpleDateFormat("HH:mm dd/MM", Locale.getDefault()).apply {
        timeZone = TimeZone.getTimeZone("Asia/Ho_Chi_Minh")
    }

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

        setupButtons()
        loadData()
    }

    private fun setupButtons() {
        binding.btnFilterAll.setOnClickListener { applyFilter(ContentFilter.ALL) }
        binding.btnFilterLive.setOnClickListener { applyFilter(ContentFilter.LIVE) }
        binding.btnFilterHighlight.setOnClickListener { applyFilter(ContentFilter.HIGHLIGHT) }
        binding.btnRefresh.setOnClickListener { loadData() }
        binding.btnSettings.setOnClickListener {
            SettingsDialogFragment { loadData() }.show(supportFragmentManager, "settings")
        }
        updateFilterButtons()
    }

    private fun applyFilter(filter: ContentFilter) {
        currentFilter = filter
        updateFilterButtons()
        renderRows()
    }

    private fun updateFilterButtons() {
        binding.btnFilterAll.isSelected = currentFilter == ContentFilter.ALL
        binding.btnFilterLive.isSelected = currentFilter == ContentFilter.LIVE
        binding.btnFilterHighlight.isSelected = currentFilter == ContentFilter.HIGHLIGHT
    }

    private fun loadData() {
        binding.progressLoading.visibility = View.VISIBLE
        binding.tvEmpty.visibility = View.GONE
        binding.tvStatus.text = "Đang tải lịch bóng đá…"

        lifecycleScope.launch {
            try {
                val feed = repo.loadFeed()
                currentFeed = feed
                val liveCount = feed.matches.count { it.isLive }
                binding.tvStatus.text =
                    "${feed.sourceLabel} • $liveCount LIVE • ${feed.matches.size} trận • ${feed.highlights.size} highlight"
                renderRows()
                if (binding.rvSections.childCount > 0) {
                    binding.rvSections.requestFocus()
                }
            } catch (e: Exception) {
                binding.tvStatus.text = "Lỗi tải dữ liệu: ${e.message}"
                binding.tvEmpty.visibility = View.VISIBLE
                binding.spotlightPanel.visibility = View.GONE
            } finally {
                binding.progressLoading.visibility = View.GONE
            }
        }
    }

    private fun renderRows() {
        val feed = currentFeed ?: return
        val rows = ArrayList<SectionRow>()

        if (currentFilter == ContentFilter.ALL || currentFilter == ContentFilter.LIVE) {
            val liveNow = feed.matches.filter { it.isLive }
            if (liveNow.isNotEmpty()) {
                rows.add(SectionRow("Đang Trực Tiếp", liveNow))
            }
            val upcoming = feed.matches.filter { !it.isLive }
            if (upcoming.isNotEmpty()) {
                rows.add(SectionRow("Lịch Thi Đấu Sắp Tới", upcoming))
            }
            feed.matches.groupBy { it.provider }.forEach { (provider, list) ->
                if (list.isNotEmpty()) {
                    rows.add(SectionRow("Nguồn $provider", list))
                }
            }
        }

        if (currentFilter == ContentFilter.ALL || currentFilter == ContentFilter.HIGHLIGHT) {
            feed.highlights.groupBy { it.provider }.forEach { (provider, list) ->
                if (list.isNotEmpty()) {
                    rows.add(SectionRow("Highlight • $provider", list))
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
        binding.tvEmpty.visibility = if (rows.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun updateSpotlight(item: FootballItem) {
        binding.spotlightPanel.visibility = View.VISIBLE
        binding.tvSpotTitle.text = item.title
        binding.tvSpotProvider.text = "Nguồn: ${item.provider}"

        when {
            item.isLive -> {
                binding.tvSpotBadge.text = "• ĐANG TRỰC TIẾP"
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
            if (item.league.isNotEmpty()) append(item.league)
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
