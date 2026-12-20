package com.iptv.bongda.tv.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.iptv.bongda.tv.R
import com.iptv.bongda.tv.databinding.ItemMatchCardBinding
import com.iptv.bongda.tv.databinding.ItemSectionRowBinding
import com.iptv.bongda.tv.model.FootballItem
import com.iptv.bongda.tv.model.SectionRow
import com.iptv.bongda.tv.model.SportType
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

class SectionRowAdapter(
    private val onItemClick: (FootballItem) -> Unit,
    private val onItemFocus: (FootballItem) -> Unit
) : RecyclerView.Adapter<SectionRowAdapter.SectionVH>() {

    private val rows = ArrayList<SectionRow>()

    fun submitList(newRows: List<SectionRow>) {
        rows.clear()
        rows.addAll(newRows)
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): SectionVH {
        val binding = ItemSectionRowBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return SectionVH(binding, onItemClick, onItemFocus)
    }

    override fun onBindViewHolder(holder: SectionVH, position: Int) {
        holder.bind(rows[position])
    }

    override fun getItemCount(): Int = rows.size

    class SectionVH(
        private val binding: ItemSectionRowBinding,
        onItemClick: (FootballItem) -> Unit,
        onItemFocus: (FootballItem) -> Unit
    ) : RecyclerView.ViewHolder(binding.root) {

        private val itemAdapter = MatchCardAdapter(onItemClick, onItemFocus)

        init {
            binding.rvRowItems.setItemSpacing(14)
            binding.rvRowItems.adapter = itemAdapter
        }

        fun bind(row: SectionRow) {
            binding.tvSectionTitle.text = "${row.title} (${row.items.size})"
            itemAdapter.submitList(row.items)
        }
    }
}

class MatchCardAdapter(
    private val onItemClick: (FootballItem) -> Unit,
    private val onItemFocus: (FootballItem) -> Unit
) : RecyclerView.Adapter<MatchCardAdapter.MatchVH>() {

    private val items = ArrayList<FootballItem>()

    fun submitList(newItems: List<FootballItem>) {
        items.clear()
        items.addAll(newItems)
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): MatchVH {
        val binding = ItemMatchCardBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return MatchVH(binding, onItemClick, onItemFocus)
    }

    override fun onBindViewHolder(holder: MatchVH, position: Int) {
        holder.bind(items[position])
    }

    override fun getItemCount(): Int = items.size

    class MatchVH(
        private val binding: ItemMatchCardBinding,
        private val onItemClick: (FootballItem) -> Unit,
        private val onItemFocus: (FootballItem) -> Unit
    ) : RecyclerView.ViewHolder(binding.root) {

        private val timeFormat = SimpleDateFormat("HH:mm dd/MM", Locale.getDefault()).apply {
            timeZone = TimeZone.getTimeZone("Asia/Ho_Chi_Minh")
        }
        private val hourFormat = SimpleDateFormat("HH:mm", Locale.getDefault()).apply {
            timeZone = TimeZone.getTimeZone("Asia/Ho_Chi_Minh")
        }
        private var currentItem: FootballItem? = null

        init {
            binding.cardRoot.setOnFocusChangeListener { v, hasFocus ->
                val scale = if (hasFocus) 1.05f else 1.0f
                v.animate().scaleX(scale).scaleY(scale).setDuration(120).start()
                v.elevation = if (hasFocus) 12f else 2f
                if (hasFocus) {
                    currentItem?.let(onItemFocus)
                }
            }
        }

        fun bind(item: FootballItem) {
            currentItem = item
            val ctx = binding.root.context
            binding.tvProvider.text = if (item.type != "highlight" && item.sourceCount > 1) {
                "${item.sourceCount} nguồn"
            } else {
                item.provider
            }
            binding.tvTitle.text = item.title
            val leagueText = if (item.type != "highlight" && item.sportType != SportType.FOOTBALL) {
                val label = item.sportType.label
                when {
                    item.league.isEmpty() -> label
                    item.league.contains(label, ignoreCase = true) -> item.league
                    else -> "$label • ${item.league}"
                }
            } else {
                item.league
            }
            binding.tvLeague.text = leagueText
            binding.tvLeague.visibility = if (leagueText.isNotEmpty()) View.VISIBLE else View.GONE
            if (item.commentator.isNotEmpty() && item.type != "highlight") {
                binding.tvBlv.text = "BLV: ${item.commentator}"
                binding.tvBlv.visibility = View.VISIBLE
            } else {
                binding.tvBlv.visibility = View.GONE
            }
            binding.tvCenterVs.text = item.scoreText.ifEmpty { "VS" }
            binding.tvCenterVs.setTextColor(
                ContextCompat.getColor(
                    ctx,
                    if (item.scoreText.isNotEmpty()) R.color.accent_gold else R.color.text_secondary
                )
            )

            when {
                item.isLive -> {
                    val since = if (item.startTimeEpochSec > 0L) {
                        " từ ${hourFormat.format(Date(item.startTimeEpochSec * 1000L))}"
                    } else ""
                    val phase = if (item.statusLabel.isNotEmpty() && !item.statusLabel.equals("LIVE", ignoreCase = true)) {
                        " • ${item.statusLabel}"
                    } else ""
                    binding.tvBadge.text = "• LIVE$since$phase"
                    binding.tvBadge.background = ContextCompat.getDrawable(ctx, R.drawable.badge_live_bg)
                }
                item.type == "highlight" -> {
                    binding.tvBadge.text = "HIGHLIGHT"
                    binding.tvBadge.background = ContextCompat.getDrawable(ctx, R.drawable.badge_highlight_bg)
                }
                item.startTimeEpochSec > 0 -> {
                    binding.tvBadge.text = timeFormat.format(Date(item.startTimeEpochSec * 1000L))
                    binding.tvBadge.background = ContextCompat.getDrawable(ctx, R.drawable.badge_upcoming_bg)
                }
                else -> {
                    binding.tvBadge.text = "TRỰC TIẾP"
                    binding.tvBadge.background = ContextCompat.getDrawable(ctx, R.drawable.badge_upcoming_bg)
                }
            }

            if (item.type == "highlight" && item.poster.isNotEmpty()) {
                binding.layoutThumb.visibility = View.VISIBLE
                binding.thumbSpacer.visibility = View.VISIBLE
                binding.layoutTeams.visibility = View.GONE
                binding.ivPoster.load(item.poster) {
                    size(480, 270)
                    crossfade(true)
                }
            } else {
                binding.layoutThumb.visibility = View.GONE
                binding.thumbSpacer.visibility = View.GONE
                binding.layoutTeams.visibility = View.VISIBLE
                binding.ivHomeLogo.load(item.homeLogo.ifEmpty { null }) {
                    size(200, 200)
                    placeholder(R.drawable.ic_team_placeholder)
                    error(R.drawable.ic_team_placeholder)
                    crossfade(true)
                }
                binding.ivAwayLogo.load(item.awayLogo.ifEmpty { null }) {
                    size(200, 200)
                    placeholder(R.drawable.ic_team_placeholder)
                    error(R.drawable.ic_team_placeholder)
                    crossfade(true)
                }
            }

            binding.cardRoot.setOnClickListener { onItemClick(item) }
        }
    }
}
