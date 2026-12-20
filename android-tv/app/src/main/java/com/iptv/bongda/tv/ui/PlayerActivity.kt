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
import com.iptv.bongda.tv.model.ProviderSourceRef
import com.iptv.bongda.tv.model.StreamOption
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

@OptIn(UnstableApi::class)
class PlayerActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_ITEM = "extra_football_item"
        private const val OSD_AUTO_HIDE_MS = 7000L
        private const val STALL_TIMEOUT_MS = 15_000L
    }

    private lateinit var binding: ActivityPlayerBinding
    private lateinit var repo: AggregatorRepository

    private var currentItem: FootballItem? = null
    private var player: ExoPlayer? = null
    private var streams: List<StreamOption> = emptyList()
    private val failedStreamUrls = HashSet<String>()
    private var currentStreamIndex = 0
    private var zoomModeIndex = 0
    private var resolveJob: Job? = null
    private var secondaryResolveJob: Job? = null
    private var hideOsdJob: Job? = null
    private var progressJob: Job? = null
    private var stallJob: Job? = null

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
        val infoSource = if (item.type != "highlight" && item.sourceCount > 1) {
            "${item.sourceCount} nguồn: ${item.providerSummary}"
        } else {
            item.provider
        }
        binding.tvPlayerInfo.text = "Đang tìm link ($infoSource)…"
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

    private fun labelWithProvider(
        opt: StreamOption,
        source: ProviderSourceRef,
        includeProviderPrefix: Boolean
    ): StreamOption {
        if (!includeProviderPrefix) return opt
        val prefix = source.provider.trim()
        val label = if (prefix.isNotEmpty() && !opt.label.contains(prefix, ignoreCase = true)) {
            "$prefix • ${opt.label}"
        } else {
            opt.label
        }
        return opt.copy(label = label)
    }

    private fun resolveAndPlay(item: FootballItem) {
        resolveJob?.cancel()
        secondaryResolveJob?.cancel()
        failedStreamUrls.clear()
        streams = emptyList()
        currentStreamIndex = 0
        binding.errorCard.visibility = View.GONE
        binding.playerLoading.visibility = View.VISIBLE

        val sources = item.effectiveSources
        val multiProvider = sources.map { it.provider }.distinct().size > 1

        resolveJob = lifecycleScope.launch {
            try {
                var started = false
                val collected = ArrayList<StreamOption>()
                val seenUrls = HashSet<String>()

                fun appendStreams(newOpts: List<StreamOption>) {
                    var added = false
                    for (opt in newOpts) {
                        if (seenUrls.add(opt.url)) {
                            collected.add(opt)
                            added = true
                        }
                    }
                    if (added) {
                        streams = collected.toList()
                        buildServerButtons()
                    }
                }

                // 1. Resolve in priority order until we get the first playable batch
                var firstPendingIdx = 0
                for ((idx, src) in sources.withIndex()) {
                    val resolved = runCatching {
                        repo.resolveStreamsForSource(src, item)
                            .map { labelWithProvider(it, src, multiProvider) }
                    }.getOrDefault(emptyList())

                    if (resolved.isNotEmpty()) {
                        appendStreams(resolved)
                        firstPendingIdx = idx + 1
                        started = true
                        android.util.Log.d(
                            "BongDaTV",
                            "Resolved primary ${src.provider}: ${resolved.size} streams"
                        )
                        playStream(0)
                        showOsd()
                        break
                    }
                }

                if (!started) {
                    showErrorCard("Chưa có link phát khả dụng cho trận này (${item.providerSummary}).")
                    return@launch
                }

                // 2. Lazily resolve remaining merged providers in background for instant switching & failover
                val remaining = sources.drop(firstPendingIdx).filter { src ->
                    // Skip streamless multiFeed entries; directStreams are already attached when available.
                    !(src.id.startsWith("kp:") && src.directStreams.isEmpty())
                }
                if (remaining.isNotEmpty()) {
                    secondaryResolveJob = lifecycleScope.launch {
                        val extras = coroutineScope {
                            remaining.map { src ->
                                async {
                                    runCatching {
                                        repo.resolveStreamsForSource(src, item)
                                            .map { labelWithProvider(it, src, multiProvider) }
                                    }.getOrDefault(emptyList())
                                }
                            }.awaitAll().flatten()
                        }
                        if (extras.isNotEmpty() && currentItem?.id == item.id) {
                            appendStreams(extras)
                            android.util.Log.d(
                                "BongDaTV",
                                "Appended ${extras.size} backup streams across merged providers (total=${streams.size})"
                            )
                        }
                    }
                }
            } catch (e: Exception) {
                showErrorCard("Lỗi lấy link: ${e.message}")
            }
        }
    }

    private fun buildServerButtons() {
        val focusedIndex = (0 until binding.serverBar.childCount).firstOrNull {
            binding.serverBar.getChildAt(it).hasFocus()
        }
        binding.serverBar.removeAllViews()
        binding.serverRow.visibility = if (streams.isNotEmpty()) View.VISIBLE else View.GONE
        val dp = resources.displayMetrics.density
        streams.forEachIndexed { idx, opt ->
            val failed = opt.url in failedStreamUrls
            val btn = Button(this).apply {
                text = if (failed) "${opt.label} (lỗi)" else opt.label
                isAllCaps = false
                textSize = 13f
                setTextColor(resources.getColor(R.color.text_primary, theme))
                setBackgroundResource(R.drawable.pill_btn_selector)
                setPadding((16 * dp).toInt(), (4 * dp).toInt(), (16 * dp).toInt(), (4 * dp).toInt())
                alpha = if (failed) 0.55f else 1.0f
                isFocusable = true
                isClickable = true
                isSelected = idx == currentStreamIndex
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    (38 * dp).toInt()
                ).apply { marginEnd = (10 * dp).toInt() }
                setOnClickListener {
                    failedStreamUrls.remove(opt.url)
                    playStream(idx)
                    showOsd()
                }
            }
            binding.serverBar.addView(btn)
        }
        if (focusedIndex != null && focusedIndex in 0 until binding.serverBar.childCount) {
            binding.serverBar.getChildAt(focusedIndex).requestFocus()
        }
    }

    private fun nextPlayableStreamIndex(fromIndex: Int): Int? {
        for (i in (fromIndex + 1) until streams.size) {
            if (streams[i].url !in failedStreamUrls) return i
        }
        return null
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
                if (state == Player.STATE_BUFFERING) {
                    armStallWatchdog(exo, opt)
                } else if (state == Player.STATE_READY) {
                    cancelStallWatchdog()
                }
                updateTimeBar()
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                binding.btnPlayPause.text = if (isPlaying) "Tạm dừng" else "Phát tiếp"
                if (isPlaying) cancelStallWatchdog()
            }

            override fun onPlayerError(error: PlaybackException) {
                cancelStallWatchdog()
                failedStreamUrls.add(opt.url)
                buildServerButtons()
                val next = nextPlayableStreamIndex(currentStreamIndex)
                if (next != null) {
                    Toast.makeText(
                        this@PlayerActivity,
                        "Server ${opt.label} lỗi, chuyển sang ${streams[next].label}…",
                        Toast.LENGTH_SHORT
                    ).show()
                    playStream(next)
                } else {
                    showErrorCard(playbackErrorMessage(error))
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
        armStallWatchdog(exo, opt)
        startProgressLoop()
    }

    private fun playbackErrorMessage(error: PlaybackException): String = when (error.errorCode) {
        PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
        PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND ->
            "Nguồn phát báo lỗi (link có thể đã hết hạn hoặc chết). Bấm Thử lại để lấy link mới."
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ->
            "Không kết nối được tới nguồn phát. Kiểm tra mạng rồi thử lại."
        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FAILED ->
            "Thiết bị không giải mã được luồng này."
        else ->
            "Không thể phát nguồn này. Bấm Thử lại để lấy link mới."
    }

    private fun armStallWatchdog(exo: ExoPlayer, opt: StreamOption) {
        stallJob?.cancel()
        stallJob = lifecycleScope.launch {
            delay(STALL_TIMEOUT_MS)
            if (player !== exo) return@launch
            if (exo.isPlaying || exo.playbackState == Player.STATE_READY) return@launch
            if (binding.errorCard.visibility == View.VISIBLE) return@launch
            failedStreamUrls.add(opt.url)
            buildServerButtons()
            val next = nextPlayableStreamIndex(currentStreamIndex)
            if (next != null) {
                Toast.makeText(
                    this@PlayerActivity,
                    "Nguồn ${opt.label} không có dữ liệu, chuyển sang ${streams[next].label}…",
                    Toast.LENGTH_SHORT
                ).show()
                playStream(next)
            } else {
                showErrorCard("Nguồn phát không trả dữ liệu (link chết hoặc đang bảo trì). Thử lại sau hoặc chọn trận khác.")
            }
        }
    }

    private fun cancelStallWatchdog() {
        stallJob?.cancel()
        stallJob = null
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
        cancelStallWatchdog()
        hideOsdJob?.cancel()
        releasePlayer()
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
                    if (binding.errorCard.visibility == View.VISIBLE) {
                        return super.dispatchKeyEvent(event)
                    }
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
        cancelStallWatchdog()
        progressJob?.cancel()
        player?.let {
            binding.playerView.player = null
            it.release()
        }
        player = null
    }

    override fun onStop() {
        super.onStop()
        resolveJob?.cancel()
        secondaryResolveJob?.cancel()
        releasePlayer()
    }
}
