package com.mochyy.mochymusic.island

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.PixelFormat
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.provider.Settings
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.media3.common.Player
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.mochyy.mochymusic.db.entities.LyricsEntity
import com.mochyy.mochymusic.lyrics.LyricsUtils
import com.mochyy.mochymusic.models.MediaMetadata
import com.mochyy.mochymusic.playback.MusicService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

class MochyIslandService :
    AccessibilityService(),
    LifecycleOwner,
    ViewModelStoreOwner,
    SavedStateRegistryOwner {

    private val lifecycleRegistry = LifecycleRegistry(this)
    private val store = ViewModelStore()
    private val savedStateController = SavedStateRegistryController.create(this)

    override val lifecycle: Lifecycle get() = lifecycleRegistry
    override val viewModelStore: ViewModelStore get() = store
    override val savedStateRegistry: SavedStateRegistry get() = savedStateController.savedStateRegistry

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private lateinit var windowManager: WindowManager
    private var composeView: ComposeView? = null
    private var layoutParams: WindowManager.LayoutParams? = null

    private var musicService: MusicService? = null
    private var isBound = false
    private var metadataJob: Job? = null
    private var songDetailsJob: Job? = null
    private var artworkJob: Job? = null
    private var autoCollapseJob: Job? = null
    private var rebindJob: Job? = null

    private var isMochyForeground = false
    private var isScreenInteractive = true

    private val artworkCache = LruCache<String, Bitmap>(12)
    private var uiState by mutableStateOf(MochyIslandUiState())

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            syncPlayerClock()
            updateVisibilityAndWindow()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            syncPlayerClock()
            updateVisibilityAndWindow()
        }

        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int,
        ) {
            syncPlayerClock()
        }
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    isScreenInteractive = false
                    uiState = uiState.copy(expanded = false)
                    updateVisibilityAndWindow()
                }
                Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> {
                    isScreenInteractive = true
                    ensureBoundToMusicService()
                    syncPlayerClock()
                    updateVisibilityAndWindow()
                }
            }
        }
    }

    private val musicConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val binder = service as? MusicService.MusicBinder ?: return
            val ms = binder.service
            musicService = ms
            isBound = true
            attachToMusicService(ms)
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            detachFromMusicService()
            scheduleRebind()
        }
    }

    override fun onCreate() {
        super.onCreate()
        savedStateController.performAttach()
        savedStateController.performRestore(null)
        lifecycleRegistry.currentState = Lifecycle.State.CREATED
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(screenReceiver, filter, RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(screenReceiver, filter)
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        lifecycleRegistry.currentState = Lifecycle.State.STARTED
        lifecycleRegistry.currentState = Lifecycle.State.RESUMED
        setupOverlayWindow()
        ensureBoundToMusicService()
        startRebindWatcher()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val pkg = event.packageName?.toString() ?: return
            // Ignore system overlays / input methods so switching keyboard doesn't flicker the island
            if (pkg == "com.android.systemui" || pkg.contains("inputmethod") || pkg.contains("labankey")) {
                return
            }
            val nowInMochy = (pkg == packageName)
            if (nowInMochy != isMochyForeground) {
                isMochyForeground = nowInMochy
                if (nowInMochy && uiState.expanded) {
                    uiState = uiState.copy(expanded = false)
                }
                ensureBoundToMusicService()
                syncPlayerClock()
                updateVisibilityAndWindow()
            }
        }
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        autoCollapseJob?.cancel()
        rebindJob?.cancel()
        detachFromMusicService()
        try {
            unregisterReceiver(screenReceiver)
        } catch (_: Throwable) {
        }
        if (isBound) {
            try {
                unbindService(musicConnection)
            } catch (_: Throwable) {
            }
            isBound = false
        }
        composeView?.let { view ->
            try {
                windowManager.removeViewImmediate(view)
            } catch (_: Throwable) {
            }
        }
        composeView = null
        lifecycleRegistry.currentState = Lifecycle.State.DESTROYED
        store.clear()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun startRebindWatcher() {
        rebindJob?.cancel()
        rebindJob = serviceScope.launch {
            while (true) {
                if (musicService == null && MusicService.isRunning) {
                    ensureBoundToMusicService()
                }
                delay(2500L)
            }
        }
    }

    private fun scheduleRebind() {
        serviceScope.launch {
            delay(1500L)
            ensureBoundToMusicService()
        }
    }

    private fun ensureBoundToMusicService() {
        if (isBound && musicService != null) return
        try {
            val intent = Intent(this, MusicService::class.java)
            // Flags = 0 binds only when MusicService is active without forcing it to stay alive
            bindService(intent, musicConnection, 0)
        } catch (_: Throwable) {
        }
    }

    private fun attachToMusicService(ms: MusicService) {
        runCatching { ms.player.addListener(playerListener) }
        metadataJob?.cancel()
        metadataJob = serviceScope.launch {
            ms.currentMediaMetadata.collectLatest { meta ->
                onMetadataChanged(ms, meta)
            }
        }
        syncPlayerClock()
        updateVisibilityAndWindow()
    }

    private fun detachFromMusicService() {
        metadataJob?.cancel()
        songDetailsJob?.cancel()
        artworkJob?.cancel()
        musicService?.let { ms ->
            runCatching { ms.player.removeListener(playerListener) }
        }
        musicService = null
        isBound = false
        uiState = uiState.copy(visible = false, expanded = false, isPlaying = false)
        updateVisibilityAndWindow()
    }

    private fun onMetadataChanged(ms: MusicService, meta: MediaMetadata?) {
        songDetailsJob?.cancel()
        artworkJob?.cancel()

        if (meta == null) {
            uiState = uiState.copy(visible = false, expanded = false, songId = "", title = "")
            updateVisibilityAndWindow()
            return
        }

        val artistText = meta.artists.joinToString(", ") { it.name }
        val durationMs = runCatching {
            val pDur = ms.player.duration
            if (pDur > 0L) pDur else meta.duration * 1000L
        }.getOrDefault(meta.duration * 1000L)

        uiState = uiState.copy(
            songId = meta.id,
            title = meta.title,
            artist = artistText,
            isLiked = meta.liked,
            durationMs = durationMs,
            lyrics = emptyList(),
            lyricsOffsetMs = 0L,
        )
        syncPlayerClock()
        updateVisibilityAndWindow()

        // Observe live liked state & synced lyrics directly from Mochy's Room database
        songDetailsJob = serviceScope.launch {
            launch {
                ms.database.song(meta.id).collectLatest { song ->
                    if (song != null) {
                        uiState = uiState.copy(
                            isLiked = song.song.liked,
                            lyricsOffsetMs = song.song.lyricsOffset.toLong(),
                        )
                    }
                }
            }
            launch {
                ms.database.lyrics(meta.id).collectLatest { lyricsEntity ->
                    val raw = lyricsEntity?.lyrics.orEmpty()
                    val parsed = if (raw.isNotBlank() && raw != LyricsEntity.LYRICS_NOT_FOUND) {
                        withContext(Dispatchers.Default) {
                            runCatching { LyricsUtils.parseLyricsCached(raw) }.getOrDefault(emptyList())
                        }
                    } else {
                        emptyList()
                    }
                    uiState = uiState.copy(lyrics = parsed)
                    updateVisibilityAndWindow()
                }
            }
        }

        // Load album artwork into memory cache & extract pastel accent color
        val artKey = meta.thumbnailUrl ?: meta.localUri ?: meta.id
        val cached = artworkCache.get(artKey)
        if (cached != null) {
            uiState = uiState.copy(
                artwork = cached,
                accentColor = extractIslandAccentColor(cached),
            )
        } else {
            artworkJob = serviceScope.launch(Dispatchers.IO) {
                val bmp = loadArtworkBitmap(meta.thumbnailUrl, meta.localUri)
                if (bmp != null) {
                    artworkCache.put(artKey, bmp)
                    val accent = extractIslandAccentColor(bmp)
                    withContext(Dispatchers.Main) {
                        if (uiState.songId == meta.id) {
                            uiState = uiState.copy(artwork = bmp, accentColor = accent)
                        }
                    }
                }
            }
        }
    }

    private fun syncPlayerClock() {
        val player = runCatching { musicService?.player }.getOrNull() ?: return
        val duration = if (player.duration > 0L) player.duration else uiState.durationMs
        val pos = player.currentPosition.coerceAtLeast(0L)
        val speed = player.playbackParameters.speed.coerceIn(0.25f, 3f)
        uiState = uiState.copy(
            isPlaying = player.isPlaying,
            durationMs = duration,
            basePositionMs = pos,
            baseTimestampMs = SystemClock.elapsedRealtime(),
            playbackSpeed = speed,
        )
    }

    private fun setupOverlayWindow() {
        if (composeView != null) return

        val topInsetDp = computeCameraTopInsetDp()
        val actions = MochyIslandActions(
            onToggleExpand = { setExpanded(!uiState.expanded) },
            onCollapse = { setExpanded(false) },
            onPlayPause = {
                runCatching {
                    val p = musicService?.player ?: return@runCatching
                    if (p.isPlaying) p.pause() else p.play()
                }
                resetAutoCollapse()
            },
            onPrevious = {
                runCatching { musicService?.player?.seekToPrevious() }
                resetAutoCollapse()
            },
            onNext = {
                runCatching { musicService?.player?.seekToNext() }
                resetAutoCollapse()
            },
            onSeekTo = { targetMs ->
                runCatching { musicService?.player?.seekTo(targetMs) }
                syncPlayerClock()
                resetAutoCollapse()
            },
            onToggleLike = {
                runCatching { musicService?.toggleLike() }
                resetAutoCollapse()
            },
            onToggleLyricPill = {
                uiState = uiState.copy(showLyricPill = !uiState.showLyricPill)
                resetAutoCollapse()
                updateVisibilityAndWindow()
            },
            onOpenOutputSwitcher = {
                setExpanded(false)
                openAudioOutputSwitcher()
            },
            onOpenApp = {
                setExpanded(false)
                packageManager.getLaunchIntentForPackage(packageName)?.apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    startActivity(this)
                }
            },
        )

        val view = ComposeView(this).apply {
            setViewTreeLifecycleOwner(this@MochyIslandService)
            setViewTreeViewModelStoreOwner(this@MochyIslandService)
            setViewTreeSavedStateRegistryOwner(this@MochyIslandService)
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setContent {
                MochyColorIslandRoot(
                    state = uiState,
                    actions = actions,
                    topInsetDp = topInsetDp,
                )
            }
        }

        val params = WindowManager.LayoutParams(
            dpToPx(280),
            dpToPx(96),
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            x = 0
            y = 0
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        composeView = view
        layoutParams = params
        try {
            windowManager.addView(view, params)
            view.visibility = View.GONE
        } catch (_: Throwable) {
            composeView = null
            layoutParams = null
        }
    }

    private fun setExpanded(expand: Boolean) {
        if (uiState.expanded == expand) return
        uiState = uiState.copy(expanded = expand)
        boostFrameRate(expand)
        updateVisibilityAndWindow()
        if (expand) resetAutoCollapse() else autoCollapseJob?.cancel()
    }

    private fun resetAutoCollapse() {
        autoCollapseJob?.cancel()
        if (!uiState.expanded) return
        autoCollapseJob = serviceScope.launch {
            delay(8500L)
            if (uiState.expanded) {
                setExpanded(false)
            }
        }
    }

    private fun updateVisibilityAndWindow() {
        val view = composeView ?: return
        val params = layoutParams ?: return
        val keyguard = getSystemService(KEYGUARD_SERVICE) as? KeyguardManager
        val locked = keyguard?.isKeyguardLocked == true

        val shouldShow = isScreenInteractive &&
            !locked &&
            !isMochyForeground &&
            uiState.title.isNotBlank() &&
            (uiState.isPlaying || uiState.expanded)

        if (uiState.visible != shouldShow) {
            uiState = uiState.copy(visible = shouldShow)
        }

        if (!shouldShow) {
            if (view.visibility != View.GONE) {
                view.visibility = View.GONE
            }
            return
        }

        if (view.visibility != View.VISIBLE) {
            view.visibility = View.VISIBLE
        }

        val targetW: Int
        val targetH: Int
        if (uiState.expanded) {
            targetW = WindowManager.LayoutParams.MATCH_PARENT
            targetH = WindowManager.LayoutParams.MATCH_PARENT
        } else {
            targetW = dpToPx(280)
            targetH = dpToPx(if (uiState.showLyricPill && uiState.lyrics.isNotEmpty()) 96 else 54)
        }

        if (params.width != targetW || params.height != targetH) {
            params.width = targetW
            params.height = targetH
            try {
                windowManager.updateViewLayout(view, params)
            } catch (_: Throwable) {
            }
        }
    }

    private fun boostFrameRate(high: Boolean) {
        val view = composeView ?: return
        if (Build.VERSION.SDK_INT >= 35) {
            runCatching {
                view.requestedFrameRate = if (high) {
                    View.REQUESTED_FRAME_RATE_CATEGORY_HIGH
                } else {
                    View.REQUESTED_FRAME_RATE_CATEGORY_DEFAULT
                }
            }
        }
    }

    private fun openAudioOutputSwitcher() {
        val mediaOutput = Intent("com.android.systemui.action.LAUNCH_MEDIA_OUTPUT_DIALOG").apply {
            setPackage("com.android.systemui")
            putExtra("package_name", packageName)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val sent = runCatching {
            sendBroadcast(mediaOutput)
            true
        }.getOrDefault(false)
        if (!sent) {
            runCatching {
                startActivity(
                    Intent(Settings.ACTION_BLUETOOTH_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        }
    }

    private fun loadArtworkBitmap(url: String?, localUri: String?): Bitmap? {
        if (!localUri.isNullOrBlank()) {
            runCatching {
                contentResolver.openInputStream(Uri.parse(localUri))?.use { stream ->
                    return BitmapFactory.decodeStream(stream)
                }
            }
        }
        if (!url.isNullOrBlank()) {
            runCatching {
                val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 5000
                    readTimeout = 5000
                    instanceFollowRedirects = true
                }
                conn.inputStream.use { stream ->
                    return BitmapFactory.decodeStream(stream)
                }
            }
        }
        return null
    }

    private fun computeCameraTopInsetDp(): Float {
        val density = resources.displayMetrics.density.coerceAtLeast(1f)
        val resId = resources.getIdentifier("status_bar_height", "dimen", "android")
        val statusBarPx = if (resId > 0) resources.getDimensionPixelSize(resId) else dpToPx(34)
        // Center the 34dp capsule vertically inside the status bar / punch-hole cutout band
        val topPx = ((statusBarPx - dpToPx(34)) / 2f).coerceAtLeast(dpToPx(6).toFloat())
        return topPx / density
    }

    private fun dpToPx(dp: Int): Int =
        (dp * resources.displayMetrics.density).toInt().coerceAtLeast(1)
    }
