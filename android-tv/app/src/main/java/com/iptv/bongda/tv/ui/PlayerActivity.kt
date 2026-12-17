package com.iptv.bongda.tv.ui

import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.TimeBar
import com.iptv.bongda.tv.R
import com.iptv.bongda.tv.data.AggregatorRepository
import com.iptv.bongda.tv.data.HttpClientProvider
import com.iptv.bongda.tv.databinding.ActivityPlayerBinding
import com.iptv.bongda.tv.model.FootballItem
import com.iptv.bongda.tv.model.StreamOption
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

@OptIn(UnstableApi::class)
class PlayerActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_ITEM = "extra_football_item"
        private const val OSD_AUTO_HIDE_MS = 7000L
    }

    private lateinit var binding: ActivityPlayerBinding
    private lateinit var repo: AggregatorRepository

    private var currentItem: FootballItem? = null
    private var player: ExoPlayer? = null
    private var streams: List<StreamOption> = emptyList()
    private var currentStreamIndex = 0
    private var zoomModeIndex = 0
    private var hideOsdJob: Job? = null
    private var progressJob: Job? = null

    private val zoomModes = listOf(
        AspectRatioFrameLayout.RESIZE_MODE_FIT to "Vừa",
        AspectRatioFrameLayout.RESIZE_MODE_FILL to "Đầy màn hình",
        AspectRatioFrameLayout.RESIZE_MODE_ZOOM to "Zoom 16:9"
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityPlayerBinding.inflate(layoutInflater)
        setContentView(binding.root)
        hideSystemBars()

        repo = AggregatorRepository(this)
        val item = readExtraItem()
        if (item == null) {
            finish()
            return
        }
        currentItem = item

        setupControls(item)
        showOsd()
        resolveAndPlay(item)
    }

    private fun setupControls(item: FootballItem) {
        binding.tvPlayerTitle.text = item.title
        binding.tvPlayerInfo.text = "Đang tìm link (${item.provider})…"
        if (item.type == "highlight") {
            binding.tvOsdBadge.text = "HIGHLIGHT"
            binding.tvOsdBadge.background = ContextCompat.getDrawable(this, R.drawable.badge_highlight_bg)
        } else {
            binding.tvOsdBadge.text = "• LIVE"
            binding.tvOsdBadge.background = ContextCompat.getDrawable(this, R.drawable.badge_live_bg)
        }

        binding.touchLayer.setOnClickListener {
            toggleOsd()
        }
        binding.osdOverlay.setOnClickListener {
            showOsd()
        }

        binding.btnPlayPause.setOnClickListener {
            player?.let { p ->
                if (p.isPlaying) {
                    p.pause()
                    binding.btnPlayPause.text = "Phát tiếp"
                } else {
                    p.play()
                    binding.btnPlayPause.text = "Tạm dừng"
                }
            }
            showOsd()
        }

        binding.btnRetryStream.setOnClickListener {
            currentItem?.let { resolveAndPlay(it) }
            showOsd()
        }

        binding.btnZoomMode.setOnClickListener {
            cycleZoom()
            showOsd()
        }

        binding.btnErrorRetry.setOnClickListener {
            binding.errorCard.visibility = View.GONE
            currentItem?.let { resolveAndPlay(it) }
        }
        binding.btnErrorBack.setOnClickListener { finish() }

        binding.timeBar.addListener(object : TimeBar.OnScrubListener {
            override fun onScrubStart(timeBar: TimeBar, position: Long) {
                hideOsdJob?.cancel()
            }

            override fun onScrubMove(timeBar: TimeBar, position: Long) {
                binding.tvPosition.text = formatTime(position)
            }

            override fun onScrubStop(timeBar: TimeBar, position: Long, canceled: Boolean) {
                if (!canceled) {
                    player?.seekTo(position)
                }
                showOsd()
            }
        })
    }

    @Suppress("DEPRECATION")
    private fun readExtraItem(): FootballItem? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getSerializableExtra(EXTRA_ITEM, FootballItem::class.java)
        } else {
            intent.getSerializableExtra(EXTRA_ITEM) as? FootballItem
        }
    }

    private fun hideSystemBars() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, binding.root).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    private fun resolveAndPlay(item: FootballItem) {
        binding.errorCard.visibility = View.GONE
        binding.playerLoading.visibility = View.VISIBLE
        lifecycleScope.launch {
            try {
                val resolved = repo.resolveStreams(item)
                if (resolved.isEmpty()) {
                    showErrorCard("Chưa có link phát cho trận này.")
                    return@launch
                }
                streams = resolved
                android.util.Log.d("BongDaTV", "Resolved ${resolved.size} streams for ${item.provider}: ${resolved.joinToString { "${it.label}=${it.url.take(60)}" }}")
                buildServerButtons()
                playStream(0)
                showOsd()
            } catch (e: Exception) {
                showErrorCard("Lỗi lấy link: ${e.message}")
            }
        }
    }

    private fun buildServerButtons() {
        binding.serverBar.removeAllViews()
        binding.serverRow.visibility = if (streams.isNotEmpty()) View.VISIBLE else View.GONE
        val dp = resources.displayMetrics.density
        streams.forEachIndexed { idx, opt ->
            val btn = Button(this).apply {
                text = opt.label
                isAllCaps = false
                textSize = 13f
                setTextColor(resources.getColor(R.color.text_primary, theme))
                setBackgroundResource(R.drawable.pill_btn_selector)
                setPadding((16 * dp).toInt(), (4 * dp).toInt(), (16 * dp).toInt(), (4 * dp).toInt())
                isFocusable = true
                isClickable = true
                isSelected = idx == currentStreamIndex
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    (38 * dp).toInt()
                ).apply { marginEnd = (10 * dp).toInt() }
                setOnClickListener {
                    playStream(idx)
                    showOsd()
                }
            }
            binding.serverBar.addView(btn)
        }
    }

    private fun playStream(index: Int) {
        if (index !in streams.indices) return
        currentStreamIndex = index
        val opt = streams[index]
        for (i in 0 until binding.serverBar.childCount) {
            binding.serverBar.getChildAt(i).isSelected = i == index
        }
        binding.tvPlayerInfo.text = "${opt.label} (${opt.type.uppercase()})"
        binding.playerLoading.visibility = View.VISIBLE
        binding.errorCard.visibility = View.GONE

        releasePlayer()

        val client = HttpClientProvider.get(this)
        val okHttpFactory = OkHttpDataSource.Factory(client).apply {
            val hdrs = HashMap(opt.headers)
            if (!hdrs.containsKey("User-Agent")) hdrs["User-Agent"] = HttpClientProvider.USER_AGENT
            setDefaultRequestProperties(hdrs)
        }

        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(2500, 15000, 1000, 2000)
            .build()

        val exo = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(okHttpFactory))
            .setLoadControl(loadControl)
            .build()

        exo.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                binding.playerLoading.visibility =
                    if (state == Player.STATE_BUFFERING) View.VISIBLE else View.GONE
                updateTimeBar()
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                binding.btnPlayPause.text = if (isPlaying) "Tạm dừng" else "Phát tiếp"
            }

            override fun onPlayerError(error: PlaybackException) {
                val next = currentStreamIndex + 1
                if (next < streams.size) {
                    Toast.makeText(
                        this@PlayerActivity,
                        "Server ${opt.label} lỗi, chuyển sang ${streams[next].label}…",
                        Toast.LENGTH_SHORT
                    ).show()
                    playStream(next)
                } else {
                    showErrorCard("Không thể phát: ${error.errorCodeName}")
                }
            }
        })

        player = exo
        binding.playerView.player = exo
        val mediaItemBuilder = MediaItem.Builder().setUri(opt.url)
        when (opt.type.lowercase()) {
            "hls" -> mediaItemBuilder.setMimeType(MimeTypes.APPLICATION_M3U8)
            "dash" -> mediaItemBuilder.setMimeType(MimeTypes.APPLICATION_MPD)
        }
        exo.setMediaItem(mediaItemBuilder.build())
        exo.prepare()
        exo.playWhenReady = true
        startProgressLoop()
    }

    private fun startProgressLoop() {
        progressJob?.cancel()
        progressJob = lifecycleScope.launch {
            while (isActive) {
                updateTimeBar()
                delay(500L)
            }
        }
    }

    private fun updateTimeBar() {
        val p = player ?: return
        val dur = p.duration
        if (dur > 0 && dur != C.TIME_UNSET && !p.isCurrentMediaItemLive) {
            binding.seekBarRow.visibility = View.VISIBLE
            binding.timeBar.setDuration(dur)
            binding.timeBar.setPosition(p.currentPosition)
            binding.timeBar.setBufferedPosition(p.bufferedPosition)
            binding.tvPosition.text = formatTime(p.currentPosition)
            binding.tvDuration.text = formatTime(dur)
        } else {
            binding.seekBarRow.visibility = View.GONE
        }
    }

    private fun showErrorCard(message: String) {
        hideOsdJob?.cancel()
        binding.playerLoading.visibility = View.GONE
        binding.osdOverlay.visibility = if (streams.size > 1) View.VISIBLE else View.GONE
        binding.tvErrorMsg.text = message
        binding.errorCard.visibility = View.VISIBLE
        binding.btnErrorRetry.requestFocus()
    }

    private fun toggleOsd() {
        if (binding.errorCard.visibility == View.VISIBLE) return
        if (binding.osdOverlay.visibility == View.VISIBLE) {
            hideOsdJob?.cancel()
            binding.osdOverlay.visibility = View.GONE
        } else {
            showOsd()
        }
    }

    private fun showOsd() {
        if (binding.errorCard.visibility == View.VISIBLE) return
        binding.osdOverlay.visibility = View.VISIBLE
        updateTimeBar()
        hideOsdJob?.cancel()
        hideOsdJob = lifecycleScope.launch {
            delay(OSD_AUTO_HIDE_MS)
            binding.osdOverlay.visibility = View.GONE
        }
    }

    private fun cycleZoom() {
        zoomModeIndex = (zoomModeIndex + 1) % zoomModes.size
        val (mode, label) = zoomModes[zoomModeIndex]
        binding.playerView.resizeMode = mode
        binding.btnZoomMode.text = "Tỉ lệ: $label"
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_MENU -> {
                    showOsd()
                    (binding.serverBar.getChildAt(currentStreamIndex) ?: binding.btnPlayPause).requestFocus()
                    return true
                }
                KeyEvent.KEYCODE_DPAD_DOWN -> {
                    if (binding.osdOverlay.visibility != View.VISIBLE) {
                        cycleZoom()
                        showOsd()
                        return true
                    }
                }
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    if (binding.osdOverlay.visibility != View.VISIBLE) {
                        player?.let { it.seekTo((it.currentPosition - 10_000L).coerceAtLeast(0L)) }
                        showOsd()
                        return true
                    }
                }
                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    if (binding.osdOverlay.visibility != View.VISIBLE) {
                        player?.let { it.seekTo(it.currentPosition + 10_000L) }
                        showOsd()
                        return true
                    }
                }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                    if (binding.errorCard.visibility != View.VISIBLE && binding.osdOverlay.visibility != View.VISIBLE) {
                        showOsd()
                        binding.btnPlayPause.requestFocus()
                        return true
                    }
                }
                KeyEvent.KEYCODE_BACK -> {
                    if (binding.osdOverlay.visibility == View.VISIBLE) {
                        binding.osdOverlay.visibility = View.GONE
                        return true
                    }
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun formatTime(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        val hours = totalSec / 3600L
        val mins = (totalSec % 3600L) / 60L
        val secs = totalSec % 60L
        return if (hours > 0) String.format("%d:%02d:%02d", hours, mins, secs)
        else String.format("%02d:%02d", mins, secs)
    }

    private fun releasePlayer() {
        progressJob?.cancel()
        player?.let {
            binding.playerView.player = null
            it.release()
        }
        player = null
    }

    override fun onStop() {
        super.onStop()
        releasePlayer()
    }
}
