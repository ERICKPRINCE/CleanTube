package com.example.cleantube

import android.Manifest
import android.annotation.SuppressLint
import android.app.PictureInPictureParams
import android.app.PictureInPictureUiState
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Rect
import android.graphics.RectF
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import android.util.Rational
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.Keep
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.common.Player
import com.example.cleantube.diag.AudioSampler
import com.example.cleantube.diag.Diag
import com.example.cleantube.diag.DiagActions
import com.example.cleantube.diag.DiagnosticsDialog
import com.example.cleantube.diag.EventBudget
import com.example.cleantube.diag.MemorySampler
import com.example.cleantube.diag.PlaybackDiag
import com.example.cleantube.diag.WebDiag
import kotlinx.coroutines.launch
import java.io.ByteArrayInputStream

private class BackgroundWebView(
    context: android.content.Context,
    private val isActivityActive: () -> Boolean
) : WebView(context) {
    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(View.VISIBLE)
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(
            changedView,
            if (isActivityActive()) View.VISIBLE else visibility
        )
    }
}

class MainActivity : AppCompatActivity() {
    private lateinit var webView: BackgroundWebView
    private var customView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null
    private lateinit var fullscreenContainer: FrameLayout
    private lateinit var rootContainer: FrameLayout
    private lateinit var contentContainer: FrameLayout
    private lateinit var navigationBar: LinearLayout
    private lateinit var downloadButton: DownloadButtonController
    private val downloadMenus by lazy { DownloadMenus(this, offlineRepository) { item -> playOffline(item) } }
    private lateinit var watchChrome: WatchChrome
    private lateinit var saveButton: TextView
    private lateinit var offlineLibraryView: OfflineLibraryView
    private lateinit var navigationState: AppNavigationState
    private var offlinePlayerScreen: OfflinePlayerScreen? = null
    private val offlineRepository by lazy { OfflineRepository.getInstance(this) }
    private var offlinePlayer: ExoPlayer? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var currentPageUrl = ""
    private var currentOfflineItemId: String? = null
    private var isFullscreen = false
    private var fullscreenRequestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    private val playbackState = VideoPlaybackState()
    private val isVideoPlaying: Boolean
        get() = playbackState.isVideoPlaying(navigationState.destination)
    private var pipUiActive = false
    private var pipSourceRect: Rect? = null
    private var webVideoBounds: RectF? = null
    private var webVideoAspectRatio = 16f / 9f
    // read by the page's bridge thread as well as the main thread
    @Volatile
    private var screenStarted = false
    private var pendingWebPageUrl: String? = null
    private var recoveryStartedAt = 0L
    private val webReloadLimiter = ReloadLimiter()
    private val mediaEventBudget = EventBudget(max = 40, windowMs = 60_000L)

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        navigationState = AppNavigationState()
        fullscreenContainer = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            visibility = View.GONE
        }
        webView = createWebView()
        contentContainer = FrameLayout(this)
        rootContainer = FrameLayout(this).apply {
            addView(contentContainer, FrameLayout.LayoutParams(-1, -1).apply {
                bottomMargin = dp(64)
            })
            contentContainer.addView(
                webView,
                FrameLayout.LayoutParams(-1, -1)
            )
            addView(
                fullscreenContainer,
                FrameLayout.LayoutParams(-1, -1)
            )
        }
        ViewCompat.setOnApplyWindowInsetsListener(rootContainer) { view, windowInsets ->
            val safeInsets = windowInsets.getInsets(
                WindowInsetsCompat.Type.systemBars() or
                    WindowInsetsCompat.Type.displayCutout() or
                    WindowInsetsCompat.Type.ime()
            )
            if (isInPictureInPictureMode) view.setPadding(0, 0, 0, 0)
            else view.setPadding(safeInsets.left, safeInsets.top, safeInsets.right, safeInsets.bottom)
            windowInsets
        }
        rootContainer.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            updatePictureInPictureParams()
        }
        setContentView(rootContainer)
        ViewCompat.requestApplyInsets(rootContainer)
        addOfflineControls()

        offlineRepository.webViewUserAgent = webView.settings.userAgentString
        lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            runCatching { offlineRepository.initialize() }
                .onFailure { DiagnosticLog.error(this@MainActivity, "yt-dlp initialization failed", it) }
        }
        CookieManager.getInstance().setAcceptCookie(true)
        DiagActions.crashWebProcess = ::scheduleWebProcessCrash
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                handleAppBack()
            }
        })
        if (savedInstanceState == null || webView.restoreState(savedInstanceState) == null) {
            webView.loadUrl(WebRecovery.START_URL)
        }
        restoreNavigation(savedInstanceState)
        requestNotificationPermission()
        registerNetworkListener()
        observeDownloadState()
        if (intent.getBooleanExtra(OfflineDownloadService.EXTRA_SHOW_DOWNLOADS, false)) {
            showOfflineLibrary()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra(OfflineDownloadService.EXTRA_SHOW_DOWNLOADS, false)) {
            showOfflineLibrary()
        }
    }

    override fun onStart() {
        super.onStart()
        screenStarted = true
        startAudioKeepAlive("onStart")
        loadPendingWebPage()
        if (isVideoPlaying) logPlaybackStateSoon("back on screen", 500L)
    }

    /** Starts the keep-alive service. Android 12 and later can refuse that from the background; a refusal must not crash the app. */
    private fun startAudioKeepAlive(reason: String) {
        try {
            ContextCompat.startForegroundService(this, Intent(this, AudioKeepAliveService::class.java))
        } catch (e: RuntimeException) {
            Diag.e("service", "could not start the audio service ($reason)", e)
        }
    }

    override fun onStop() {
        super.onStop()
        screenStarted = false
        val screenOn = isScreenOn()
        val playingWhenLeft = isVideoPlaying || offlinePlayer?.isPlaying == true
        Diag.i("playback", "screen stopped: " + playbackSummary() + ", picture-in-picture window: " + isInPictureInPictureMode + ", screen on: " + screenOn)
        // Leaving the app must not silence it: only a closed floating window (screen on) pauses the video
        when (LeavePolicy.onStop(pipUiActive, isChangingConfigurations, isInPictureInPictureMode, screenOn)) {
            StopAction.PAUSE_AND_RESET -> {
                Diag.i("playback", "the picture-in-picture window was closed: pausing the video")
                offlinePlayer?.pause()
                pauseWebPlayback()
                setPipPresentation(false)
            }
            StopAction.RESET_ONLY -> setPipPresentation(false)
            StopAction.NOTHING -> {}
        }
        if (playingWhenLeft && !isFinishing) {
            logPlaybackStateSoon("2 s after leaving", 2_000L)
            logPlaybackStateSoon("12 s after leaving", 12_000L)
        }
        if (!isFinishing) {
            startAudioKeepAlive("onStop")
        } else {
            stopService(Intent(this, AudioKeepAliveService::class.java))
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        Diag.i("playback", "leaving the app: " + playbackSummary())
        if (!canEnterPictureInPicture()) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            preparePictureInPicture()
        } else {
            requestPictureInPicture()
        }
    }

    override fun onResume() {
        super.onResume()
        if (!isInPictureInPictureMode) setPipPresentation(false)
        updatePictureInPictureParams()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!pipUiActive && !isInPictureInPictureMode &&
            newConfig.orientation != Configuration.ORIENTATION_LANDSCAPE
        ) {
            offlinePlayerScreen?.resetZoom()
        }
        ViewCompat.requestApplyInsets(rootContainer)
        rootContainer.post { updatePictureInPictureParams() }
    }

    @RequiresApi(Build.VERSION_CODES.S)
    override fun onPictureInPictureRequested(): Boolean = requestPictureInPicture()

    @RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
    override fun onPictureInPictureUiStateChanged(pipState: PictureInPictureUiState) {
        super.onPictureInPictureUiStateChanged(pipState)
        if (pipState.isTransitioningToPip && canEnterPictureInPicture()) preparePictureInPicture()
    }

    private fun handleAppBack() {
        val action = navigationState.backAction(
            isFullscreen, webView.canGoBack(), AppNavigationState.isVideoPage(currentPageUrl)
        )
        Diag.i("playback", "Back pressed: " + action.name + ", " + playbackSummary())
        when (action) {
            BackAction.EXIT_FULLSCREEN -> {
                if (customView != null) hideCustomView() else exitFullscreen()
            }
            BackAction.CLOSE_OFFLINE_PLAYER -> showOfflineLibrary()
            BackAction.SHOW_BROWSER -> showDestination(AppDestination.BROWSER)
            BackAction.WEB_HISTORY -> webView.goBack()
            BackAction.LOAD_START_PAGE -> webView.loadUrl(WebRecovery.START_URL)
            BackAction.FINISH -> finish()
        }
    }

    private fun supportsPictureInPicture(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)

    private fun canEnterPictureInPicture(): Boolean =
        supportsPictureInPicture() && !isFinishing && !isDestroyed &&
            playbackState.canEnterPictureInPicture(navigationState.destination, WEB_PICTURE_IN_PICTURE)

    private fun isScreenOn(): Boolean =
        getSystemService(PowerManager::class.java)?.isInteractive ?: true

    /** One short line about what is playing and what the Back and Home buttons would do, for the event log. */
    private fun playbackSummary(): String {
        val destination = navigationState.destination.name
        val offline = offlinePlayer?.isPlaying == true
        val picture = canEnterPictureInPicture()
        return "destination " + destination + ", video playing " + isVideoPlaying + ", offline player playing " + offline +
            ", fullscreen " + isFullscreen + ", picture-in-picture allowed " + picture
    }

    /** After [delayMs], writes what Android says about sound and what the page's video says about itself. */
    private fun logPlaybackStateSoon(label: String, delayMs: Long) {
        rootContainer.postDelayed({
            if (isDestroyed) return@postDelayed
            AudioSampler.snapshot(this, "audio $label")
            logPageVideoState(label)
        }, delayMs)
    }

    private fun logPageVideoState(label: String) {
        try {
            webView.evaluateJavascript(VIDEO_STATE_SCRIPT) { value ->
                Diag.i("playback", "page video " + label + ": " + PlaybackDiag.cleanDetail(value))
            }
        } catch (e: RuntimeException) {
            Diag.w("playback", "could not read the page video ($label)", e)
        }
    }

    private fun requestPictureInPicture(): Boolean {
        if (isInPictureInPictureMode || pipUiActive) return true
        if (!canEnterPictureInPicture() || Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
        preparePictureInPicture()
        val entered = runCatching { enterPictureInPictureMode(buildPictureInPictureParams()) }
            .onFailure { DiagnosticLog.error(this, "Picture-in-picture entry failed", it) }
            .getOrDefault(false)
        if (!entered) setPipPresentation(false)
        return entered
    }

    private fun preparePictureInPicture() {
        if (pipUiActive) return
        updatePictureInPictureParams()
        setPipPresentation(true)
    }

    private fun setPipPresentation(active: Boolean) {
        pipUiActive = active
        offlinePlayerScreen?.setInPictureInPicture(active)
        updateNavigationBar()
        webView.evaluateJavascript(
            "window.__setPipTransition && window.__setPipTransition($active);",
            null
        )
    }

    private fun videoAspectRatio(): Float {
        if (navigationState.destination == AppDestination.OFFLINE_PLAYER) {
            offlinePlayer?.videoSize?.let { size ->
                if (size.width > 0 && size.height > 0) {
                    return size.width * size.pixelWidthHeightRatio / size.height
                }
            }
            return 16f / 9f
        }
        return webVideoAspectRatio
    }

    private fun currentVideoBounds(): Rect? {
        val view = when {
            navigationState.destination == AppDestination.OFFLINE_PLAYER ->
                offlinePlayerScreen?.findViewById<View>(androidx.media3.ui.R.id.exo_content_frame)
            customView != null -> customView
            else -> webView
        } ?: return null
        val rect = Rect()
        if (!view.getGlobalVisibleRect(rect) || rect.isEmpty) return null
        if (view === webView) {
            webVideoBounds?.let { bounds ->
                val location = IntArray(2)
                webView.getLocationOnScreen(location)
                val videoRect = Rect(
                    location[0] + (bounds.left * webView.width).toInt(),
                    location[1] + (bounds.top * webView.height).toInt(),
                    location[0] + (bounds.right * webView.width).toInt(),
                    location[1] + (bounds.bottom * webView.height).toInt()
                )
                val fitted = PipGeometry.fitVideo(
                    VideoRect(videoRect.left, videoRect.top, videoRect.right, videoRect.bottom),
                    videoAspectRatio()
                )
                videoRect.set(fitted.left, fitted.top, fitted.right, fitted.bottom)
                return if (videoRect.intersect(rect)) videoRect else null
            }
        }
        if (navigationState.destination == AppDestination.BROWSER) {
            val fitted = PipGeometry.fitVideo(
                VideoRect(rect.left, rect.top, rect.right, rect.bottom), videoAspectRatio()
            )
            return Rect(fitted.left, fitted.top, fitted.right, fitted.bottom)
        }
        return rect
    }

    private fun updatePictureInPictureParams() {
        if (!supportsPictureInPicture() || isFinishing || isDestroyed ||
            Build.VERSION.SDK_INT < Build.VERSION_CODES.O
        ) return
        if (!pipUiActive && !isInPictureInPictureMode) pipSourceRect = currentVideoBounds()
        setPictureInPictureParams(buildPictureInPictureParams())
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private fun buildPictureInPictureParams(): PictureInPictureParams {
        val ratio = PipGeometry.aspectRatio(videoAspectRatio())
        val aspectRatio = Rational((ratio * 10_000).toInt(), 10_000)
            .coerceIn(Rational(100, 239), Rational(239, 100))
        val builder = PictureInPictureParams.Builder()
            .setAspectRatio(aspectRatio)
        pipSourceRect?.let { builder.setSourceRectHint(it) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setAutoEnterEnabled(canEnterPictureInPicture())
            builder.setSeamlessResizeEnabled(true)
        }
        return builder.build()
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        setPipPresentation(isInPictureInPictureMode)
        updateContentBoundsForFullscreen()
        ViewCompat.requestApplyInsets(rootContainer)
        webView.evaluateJavascript(
            "window.__setPipMode && window.__setPipMode($isInPictureInPictureMode);",
            null
        )
        if (!isInPictureInPictureMode) rootContainer.post { updatePictureInPictureParams() }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        webView.saveState(outState)
        outState.putString(STATE_DESTINATION, navigationState.destination.name)
        outState.putString(STATE_OFFLINE_ITEM_ID, currentOfflineItemId)
        outState.putLong(STATE_OFFLINE_POSITION, offlinePlayer?.currentPosition ?: 0L)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        DiagActions.crashWebProcess = null
        hideCustomView()
        unregisterNetworkListener()
        releaseOfflinePlayer()
        webView.destroy()
        super.onDestroy()
    }

    private fun addOfflineControls() {
        navigationBar = android.view.LayoutInflater.from(this)
            .inflate(R.layout.app_navigation_bar, rootContainer, false) as LinearLayout
        rootContainer.addView(
            navigationBar,
            FrameLayout.LayoutParams(-1, dp(64), android.view.Gravity.BOTTOM)
        )
        navigationBar.findViewById<TextView>(R.id.navigation_home)
            .setOnClickListener { showDestination(AppDestination.BROWSER) }
        navigationBar.findViewById<TextView>(R.id.navigation_offline)
            .setOnClickListener { showOfflineLibrary() }
        saveButton = navigationBar.findViewById(R.id.navigation_save)
        saveButton.setOnClickListener {
            if (navigationState.destination == AppDestination.BROWSER) {
                startDownloadFlow(currentPageUrl)
            }
        }
        navigationBar.findViewById<TextView>(R.id.navigation_logs)
            .setOnClickListener { showDiagnostics() }
        downloadButton = DownloadButtonController(
            this,
            rootContainer,
            offlineRepository,
            startDownload = { startDownloadFlow(currentPageUrl) },
            play = { item -> playOffline(item) }
        )
        watchChrome = WatchChrome(contentContainer) { webView }
        updateNavigationBar()
    }

    private fun showDiagnostics() {
        DiagnosticsDialog.show(this)
    }

    private fun updateCurrentPage(url: String) {
        currentPageUrl = url
        updateNavigationBar()
    }

    private fun startDownloadFlow(rawUrl: String) {
        val targetUrl = offlineRepository.normalizeYoutubeUrl(rawUrl.ifBlank { currentPageUrl })
        DiagnosticLog.info(this, "Download requested for $targetUrl")
        if (targetUrl.isBlank()) {
            DiagnosticLog.error(this, "Download rejected because target URL is blank")
            Toast.makeText(this, "No video page is open", Toast.LENGTH_SHORT).show()
            return
        }
        DownloadSheets.showQuality(this, QualityPreset.values().toList()) { preset ->
            OfflineDownloadService.enqueue(
                this,
                targetUrl,
                webView.title.orEmpty().ifBlank { "YouTube video" },
                preset
            )
            Toast.makeText(this, R.string.download_added, Toast.LENGTH_SHORT).show()
        }
    }

    private fun showOfflineLibrary() {
        val libraryAlreadyCreated = ::offlineLibraryView.isInitialized
        ensureOfflineLibraryView()
        if (libraryAlreadyCreated) offlineLibraryView.refresh()
        showDestination(AppDestination.OFFLINE_LIBRARY)
    }

    private fun hideOfflineLibrary() {
        showDestination(AppDestination.BROWSER)
    }

    private fun ensureOfflineLibraryView() {
        if (::offlineLibraryView.isInitialized) return
        offlineLibraryView = OfflineLibraryView(
            this,
            offlineRepository,
            onBack = ::hideOfflineLibrary,
            onPlay = ::playOffline,
            onItemMenu = { item, state -> downloadMenus.show(item, state) },
            onDeleteSelected = { items, done -> downloadMenus.confirmDeleteMany(items, done) }
        ).apply {
            visibility = View.GONE
        }
        contentContainer.addView(offlineLibraryView, FrameLayout.LayoutParams(-1, -1))
    }

    private fun observeDownloadState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    offlineRepository.itemsFlow.collect { items ->
                        if (::offlineLibraryView.isInitialized) offlineLibraryView.renderItems(items)
                    }
                }
                launch {
                    offlineRepository.downloadProgress.collect { progress ->
                        if (::offlineLibraryView.isInitialized) offlineLibraryView.updateProgress(progress)
                    }
                }
            }
        }
    }

    private fun showDestination(destination: AppDestination) {
        val previousDestination = navigationState.destination
        if (previousDestination == destination) {
            updateNavigationBar()
            return
        }
        if (customView != null && destination != AppDestination.BROWSER) {
            hideCustomView()
        } else if (isFullscreen && destination != AppDestination.OFFLINE_PLAYER) {
            exitFullscreen()
        }
        if (previousDestination == AppDestination.BROWSER && destination != AppDestination.BROWSER) {
            pauseWebPlayback()
        }
        if (previousDestination == AppDestination.OFFLINE_PLAYER && destination != AppDestination.OFFLINE_PLAYER) {
            releaseOfflinePlayer()
        }
        navigationState.navigateTo(destination)
        when (destination) {
            AppDestination.BROWSER -> {
                webView.visibility = View.VISIBLE
                loadPendingWebPage()
                if (::offlineLibraryView.isInitialized) offlineLibraryView.visibility = View.GONE
                offlinePlayerScreen?.visibility = View.GONE
            }
            AppDestination.OFFLINE_LIBRARY -> {
                ensureOfflineLibraryView()
                webView.visibility = View.GONE
                offlineLibraryView.visibility = View.VISIBLE
                offlinePlayerScreen?.visibility = View.GONE
            }
            AppDestination.OFFLINE_PLAYER -> {
                webView.visibility = View.GONE
                if (::offlineLibraryView.isInitialized) offlineLibraryView.visibility = View.GONE
                offlinePlayerScreen?.visibility = View.VISIBLE
            }
        }
        updateNavigationBar()
        updatePictureInPictureParams()
    }

    private fun updateNavigationBar() {
        if (!::navigationBar.isInitialized) return
        val browser = navigationState.destination == AppDestination.BROWSER && customView == null
        val showSave = browser && AppNavigationState.isVideoPage(currentPageUrl)
        saveButton.visibility = View.GONE // the round download button replaces the Save item (ui02)
        navigationBar.visibility = if (isFullscreen || pipUiActive || isInPictureInPictureMode) View.GONE else View.VISIBLE
        if (::downloadButton.isInitialized) {
            downloadButton.update(showSave && navigationBar.visibility == View.VISIBLE, currentPageUrl)
        }
        if (::watchChrome.isInitialized) {
            watchChrome.update(navigationBar.visibility == View.VISIBLE, browser)
        }
        val home = navigationBar.findViewById<TextView>(R.id.navigation_home)
        val offline = navigationBar.findViewById<TextView>(R.id.navigation_offline)
        home.isSelected = navigationState.destination == AppDestination.BROWSER
        offline.isSelected = navigationState.destination != AppDestination.BROWSER
        val selected = ContextCompat.getColor(this, R.color.library_accent)
        val unselected = ContextCompat.getColor(this, R.color.library_muted)
        home.setTextColor(if (home.isSelected) selected else unselected)
        offline.setTextColor(if (offline.isSelected) selected else unselected)
    }

    private fun restoreNavigation(savedInstanceState: Bundle?) {
        val destination = savedInstanceState?.getString(STATE_DESTINATION)
            ?.let { runCatching { AppDestination.valueOf(it) }.getOrNull() }
            ?: AppDestination.BROWSER
        when (destination) {
            AppDestination.BROWSER -> updateNavigationBar()
            AppDestination.OFFLINE_LIBRARY -> showOfflineLibrary()
            AppDestination.OFFLINE_PLAYER -> {
                val itemId = savedInstanceState?.getString(STATE_OFFLINE_ITEM_ID)
                val item = offlineRepository.items().firstOrNull { it.id == itemId }
                if (item != null) {
                    playOffline(item, savedInstanceState?.getLong(STATE_OFFLINE_POSITION) ?: 0L)
                } else {
                    showOfflineLibrary()
                }
            }
        }
    }

    private fun playOffline(item: OfflineItem, restorePosition: Long = 0L) {
        val file = offlineRepository.fileFor(item)
        if (!file.exists()) {
            Toast.makeText(this, "Offline file is not available", Toast.LENGTH_SHORT).show()
            return
        }
        releaseOfflinePlayer()
        currentOfflineItemId = item.id
        playbackState.offlineAudioOnly = item.isAudioOnly
        offlinePlayer = ExoPlayer.Builder(this).build().also { player ->
            player.setMediaItem(MediaItem.fromUri(file.toURI().toString()))
            player.addListener(object : Player.Listener {
                override fun onEvents(player: Player, events: Player.Events) {
                    if (player !== offlinePlayer) return
                    playbackState.offlinePlaying = player.playWhenReady &&
                        (player.playbackState == Player.STATE_READY || player.playbackState == Player.STATE_BUFFERING)
                    updatePictureInPictureParams()
                }
            })
            player.prepare()
            if (restorePosition > 0) player.seekTo(restorePosition)
            player.playWhenReady = true
        }
        offlinePlayerScreen = OfflinePlayerScreen(
            this,
            item.title,
            item.isAudioOnly,
            onBack = ::handleAppBack,
            onFullscreen = { if (isFullscreen) exitFullscreen() else enterFullscreen() },
            onZoom = { offlinePlayerScreen?.toggleZoom() }
        ).apply {
            onVideoBoundsChanged = ::updatePictureInPictureParams
            playerView.player = offlinePlayer
            setFullscreen(isFullscreen)
            findViewById<View>(androidx.media3.ui.R.id.exo_content_frame)
                .addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                    updatePictureInPictureParams()
                }
        }
        contentContainer.addView(offlinePlayerScreen, FrameLayout.LayoutParams(-1, -1))
        showDestination(AppDestination.OFFLINE_PLAYER)
        startAudioKeepAlive("offline player")
    }

    private fun releaseOfflinePlayer() {
        if (isFullscreen && navigationState.destination == AppDestination.OFFLINE_PLAYER) exitFullscreen()
        offlinePlayerScreen?.playerView?.player = null
        offlinePlayerScreen?.let(contentContainer::removeView)
        offlinePlayerScreen = null
        offlinePlayer?.release()
        offlinePlayer = null
        currentOfflineItemId = null
        playbackState.offlinePlaying = false
        playbackState.offlineAudioOnly = false
        updatePictureInPictureParams()
    }

    private fun pauseWebPlayback() {
        webView.evaluateJavascript(
            "document.querySelectorAll('video').forEach(video => video.pause());",
            null
        )
        playbackState.browserPlaying = false
        updatePictureInPictureParams()
    }

    private fun enterFullscreen() {
        if (isFullscreen) return
        fullscreenRequestedOrientation = requestedOrientation
        isFullscreen = true
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        updateContentBoundsForFullscreen()
        offlinePlayerScreen?.setFullscreen(true)
        WindowInsetsControllerCompat(window, rootContainer).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
        updateNavigationBar()
    }

    private fun exitFullscreen() {
        if (!isFullscreen) return
        isFullscreen = false
        offlinePlayerScreen?.setFullscreen(false)
        updateContentBoundsForFullscreen()
        requestedOrientation = fullscreenRequestedOrientation
        WindowInsetsControllerCompat(window, rootContainer).show(WindowInsetsCompat.Type.systemBars())
        ViewCompat.requestApplyInsets(rootContainer)
        updateNavigationBar()
    }

    private fun updateContentBoundsForFullscreen() {
        val layoutParams = contentContainer.layoutParams as FrameLayout.LayoutParams
        layoutParams.bottomMargin = if (isFullscreen || isInPictureInPictureMode) 0 else dp(64)
        contentContainer.layoutParams = layoutParams
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun isOnline(): Boolean {
        val manager = getSystemService(ConnectivityManager::class.java)
        val network = manager.activeNetwork ?: return false
        return manager.getNetworkCapabilities(network)
            ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
    }

    private fun registerNetworkListener() {
        val manager = getSystemService(ConnectivityManager::class.java)
        networkCallback = object : ConnectivityManager.NetworkCallback() {
            override fun onLost(network: android.net.Network) {
                runOnUiThread {
                    if (
                        AppNavigationState.shouldOpenOfflineLibraryOnNetworkLoss(
                            navigationState.destination,
                            isVideoPlaying,
                            isFullscreen,
                            pipUiActive || isInPictureInPictureMode
                        )
                    ) showOfflineLibrary()
                }
            }
        }
        manager.registerDefaultNetworkCallback(networkCallback!!)
    }

    private fun unregisterNetworkListener() {
        networkCallback?.let {
            getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(it)
        }
        networkCallback = null
    }

    /** Builds a WebView with every setting, client and bridge the app needs. Used at start and again after the web process is lost. */
    @SuppressLint("SetJavaScriptEnabled")
    private fun createWebView(): BackgroundWebView {
        val created = BackgroundWebView(this) { !isFinishing && !isDestroyed }
        created.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            cacheMode = WebSettings.LOAD_DEFAULT
        }
        created.addJavascriptInterface(CleanTubeBridge(), "CleanTubeBridge")
        created.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                super.onPageStarted(view, url, favicon)
                WebDiag.page("started", url)
                playbackState.browserPlaying = false
                webVideoBounds = null
                webVideoAspectRatio = 16f / 9f
                updatePictureInPictureParams()
                updateCurrentPage(url)
                view.evaluateJavascript(CLEANUP_SCRIPT, null)
            }

            override fun onPageFinished(view: WebView, url: String) {
                super.onPageFinished(view, url)
                WebDiag.page("finished", url)
                if (recoveryStartedAt != 0L) {
                    Diag.i("web", "page back ${SystemClock.elapsedRealtime() - recoveryStartedAt} ms after the web process was lost")
                    recoveryStartedAt = 0L
                }
                updateCurrentPage(url)
                view.evaluateJavascript(CLEANUP_SCRIPT, null)
            }

            override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
                super.doUpdateVisitedHistory(view, url, isReload)
                if (url != null && url != currentPageUrl) WebDiag.page("navigated", url)
                updateCurrentPage(url.orEmpty())
            }

            override fun onReceivedError(
                view: WebView,
                request: WebResourceRequest,
                error: android.webkit.WebResourceError
            ) {
                super.onReceivedError(view, request, error)
                WebDiag.loadError(error.errorCode, error.description?.toString(), request.url.toString(), request.isForMainFrame)
                if (
                    request.isForMainFrame && !isOnline() &&
                    AppNavigationState.shouldOpenOfflineLibraryOnNetworkLoss(
                        navigationState.destination,
                        isVideoPlaying,
                        isFullscreen,
                        pipUiActive || isInPictureInPictureMode
                    )
                ) showOfflineLibrary()
            }

            override fun onReceivedHttpError(
                view: WebView,
                request: WebResourceRequest,
                errorResponse: WebResourceResponse
            ) {
                super.onReceivedHttpError(view, request, errorResponse)
                WebDiag.httpError(errorResponse.statusCode, request.method, request.url.toString(), request.isForMainFrame)
            }

            @RequiresApi(Build.VERSION_CODES.O)
            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                // Returning true says "handled". Without it Android ends the whole app when the web page's process is ended.
                try {
                    handleWebProcessGone(view, detail.didCrash(), detail.rendererPriorityAtExit())
                } catch (t: Throwable) {
                    Diag.e("web", "recovering from the lost web process failed", t)
                }
                return true
            }

            override fun shouldInterceptRequest(
                view: WebView,
                request: WebResourceRequest
            ): WebResourceResponse? {
                val url = request.url.toString().lowercase()
                val blockedHost = listOf(
                    "doubleclick.net",
                    "googlesyndication.com",
                    "googleadservices.com"
                ).any(url::contains)
                val blockedPath = listOf(
                    "/pagead/",
                    "/api/stats/ads",
                    "/ptracking",
                    "/get_midroll_info"
                ).any(url::contains)
                return if (blockedHost || blockedPath) {
                    WebResourceResponse(
                        "text/plain",
                        "UTF-8",
                        200,
                        "OK",
                        emptyMap(),
                        ByteArrayInputStream(ByteArray(0))
                    )
                } else {
                    super.shouldInterceptRequest(view, request)
                }
            }
        }
        created.webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(consoleMessage: ConsoleMessage): Boolean {
                WebDiag.console(
                    consoleMessage.messageLevel().name,
                    consoleMessage.message(),
                    consoleMessage.sourceId(),
                    consoleMessage.lineNumber()
                )
                return super.onConsoleMessage(consoleMessage)
            }

            override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                if (customView != null) {
                    callback.onCustomViewHidden()
                    return
                }
                customView = view
                customViewCallback = callback
                fullscreenContainer.addView(
                    view,
                    ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                )
                fullscreenContainer.visibility = View.VISIBLE
                webView.visibility = View.GONE
                enterFullscreen()
            }

            override fun onHideCustomView() {
                hideCustomView()
            }
        }
        return created
    }

    /**
     * The WebView's own process is gone: Android ended it for memory, or it crashed. A WebView in that state cannot be used,
     * and an app that does not handle it is ended by Android too (the reports show that in the background). So the dead view
     * is thrown away, a fresh one takes its place, and the page loads again once it can be seen.
     */
    private fun handleWebProcessGone(gone: WebView, didCrash: Boolean, priorityAtExit: Int) {
        WebDiag.processGone(didCrash, priorityAtExit, screenStarted)
        MemorySampler.snapshot(this, "web process lost")
        if (gone !== webView) return // a view that was already replaced
        playbackState.browserPlaying = false
        webVideoBounds = null
        webVideoAspectRatio = 16f / 9f
        if (customView != null) runCatching { hideCustomView() }
        val visibility = gone.visibility
        contentContainer.removeView(gone)
        runCatching { gone.destroy() }
        val replacement = createWebView()
        replacement.visibility = visibility
        contentContainer.addView(replacement, 0, FrameLayout.LayoutParams(-1, -1))
        webView = replacement
        pendingWebPageUrl = WebRecovery.reloadUrl(currentPageUrl)
        if (screenStarted) loadPendingWebPage() else stopAudioServiceIfIdle()
    }

    /** Loads the page again after a lost web process, once it can be seen: the app is on screen and the browser is the open screen. */
    private fun loadPendingWebPage() {
        val url = pendingWebPageUrl ?: return
        if (!screenStarted || navigationState.destination != AppDestination.BROWSER) return
        val now = SystemClock.elapsedRealtime()
        if (!webReloadLimiter.tryReload(now)) {
            Diag.e("web", "the web page's process was lost three times in two minutes; not loading it again for now")
            Toast.makeText(this, R.string.web_stopped_repeatedly, Toast.LENGTH_LONG).show()
            return
        }
        pendingWebPageUrl = null
        recoveryStartedAt = now
        Diag.i("web", "loading the page again after the web process was lost")
        webView.loadUrl(url)
    }

    /** With no web page there is nothing for the keep-alive service to keep alive, unless the offline player is playing. */
    private fun stopAudioServiceIfIdle() {
        if (offlinePlayer?.isPlaying == true) return
        Diag.i("service", "web page process lost with the app in the background: stopping the audio service")
        stopService(Intent(this, AudioKeepAliveService::class.java))
    }

    /** Debug tool: ends the web page's process after 10 seconds, which leaves time to press Home first. Opening this address makes Chromium crash it. */
    private fun scheduleWebProcessCrash(): String {
        Diag.w("tool", "web page process crash requested: it happens in 10 seconds")
        rootContainer.postDelayed({
            if (isDestroyed) return@postDelayed
            Diag.w("tool", "ending the web page's process now")
            webView.loadUrl("chrome://crash")
        }, 10_000L)
        return "In 10 seconds the web page's process ends. Stay on screen to watch the page load again, or press Home and come back after a minute."
    }

    private fun hideCustomView() {
        val callback = customViewCallback
        customView?.let(fullscreenContainer::removeView)
        fullscreenContainer.visibility = View.GONE
        customView = null
        customViewCallback = null
        if (isFullscreen) exitFullscreen()
        webView.visibility = if (navigationState.destination == AppDestination.BROWSER) View.VISIBLE else View.GONE
        updateNavigationBar()
        callback?.onCustomViewHidden()
    }

    private fun requestNotificationPermission() {
        if (
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private inner class CleanTubeBridge {
        @JavascriptInterface
        @Keep
        fun onPlaybackStateChanged(playing: Boolean) {
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                playbackState.browserPlaying = playing
                Diag.i("playback", "browser video playing: " + playing)
                updatePictureInPictureParams()
            }
        }

        @JavascriptInterface
        @Keep
        fun onVideoBoundsChanged(
            left: Float, top: Float, width: Float, height: Float,
            viewportWidth: Float, viewportHeight: Float, videoWidth: Float, videoHeight: Float
        ) {
            if (listOf(left, top, width, height, viewportWidth, viewportHeight, videoWidth, videoHeight)
                    .any { !it.isFinite() } || width <= 0 || height <= 0 ||
                viewportWidth <= 0 || viewportHeight <= 0 || videoWidth <= 0 || videoHeight <= 0
            ) return
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                webVideoBounds = RectF(
                    left / viewportWidth, top / viewportHeight,
                    (left + width) / viewportWidth, (top + height) / viewportHeight
                )
                webVideoAspectRatio = videoWidth / videoHeight
                updatePictureInPictureParams()
            }
        }

        @JavascriptInterface
        @Keep
        fun requestDownload(url: String) {
            runOnUiThread { startDownloadFlow(url) }
        }

        @JavascriptInterface
        @Keep
        fun onUrlChanged(url: String) {
            runOnUiThread { updateCurrentPage(url) }
        }

        /** True while the app's screen is stopped: the page uses it to tell a change it should not undo from one the person made. */
        @JavascriptInterface
        @Keep
        fun isAppInBackground(): Boolean = !screenStarted

        /** What the page's video did, for the event log. Counted and cleaned before it is written: the page is not trusted with the log. */
        @JavascriptInterface
        @Keep
        fun onMediaEvent(kind: String, detail: String) {
            if (!mediaEventBudget.tryTake(SystemClock.elapsedRealtime())) return
            val line = PlaybackDiag.mediaEventLine(kind, detail) ?: return
            Diag.i("playback", line)
        }
    }

    companion object {
        private const val STATE_DESTINATION = "app_destination"
        private const val STATE_OFFLINE_ITEM_ID = "offline_item_id"
        private const val STATE_OFFLINE_POSITION = "offline_position"

        /** The floating window for a video inside the YouTube page did not work on the phone (12 Dec); false keeps it off. */
        private const val WEB_PICTURE_IN_PICTURE = false

        private const val VIDEO_STATE_SCRIPT =
            "(function(){var v=document.querySelector('video');if(!v)return 'no video';" +
                "return 'paused='+v.paused+' muted='+v.muted+' volume='+v.volume.toFixed(2)+" +
                "' t='+v.currentTime.toFixed(1)+' ready='+v.readyState;})()"

        private val CLEANUP_SCRIPT = """
            (() => {
              if (window.__cleanTubeInstalled) return;
              window.__cleanTubeInstalled = true;
              let lastFocusLoss = 0;
              try {
                Object.defineProperty(document, 'hidden', {get: () => false, configurable: true});
                Object.defineProperty(document, 'visibilityState', {get: () => 'visible', configurable: true});
                document.hasFocus = () => true;
                const noteFocusLoss = () => { lastFocusLoss = Date.now(); };
                const blockFocusLoss = event => event.stopImmediatePropagation();
                ['blur', 'pagehide', 'freeze'].forEach(eventName => {
                  window.addEventListener(eventName, noteFocusLoss, true);
                  window.addEventListener(eventName, blockFocusLoss, true);
                  document.addEventListener(eventName, noteFocusLoss, true);
                  document.addEventListener(eventName, blockFocusLoss, true);
                });
                document.addEventListener('visibilitychange', e => e.stopImmediatePropagation(), true);
              } catch (_) {}
              const style = document.createElement('style');
              style.textContent = 'ytm-promoted-sparkles-web-renderer, ytm-companion-ad-renderer, .ad-container { display:none !important; }' +
                '.cleantube-pip .html5-video-player, .cleantube-pip video { position:fixed !important; inset:0 !important; width:100vw !important; height:100vh !important; z-index:2147483647 !important; background:#000 !important; object-fit:contain !important; }' +
                '.cleantube-pip ytm-mobile-topbar, .cleantube-pip ytm-mobile-bottom-navigation, .cleantube-pip nav, .cleantube-pip header { display:none !important; }' +
                '.cleantube-pip-transition .ytp-chrome-top, .cleantube-pip-transition .ytp-chrome-bottom, .cleantube-pip-transition .player-controls-content { visibility:hidden !important; }';
              (document.head || document.documentElement).appendChild(style);
              const notifyUrl = () => window.CleanTubeBridge?.onUrlChanged(location.href);
              ['pushState', 'replaceState'].forEach(method => {
                const original = history[method];
                history[method] = function() {
                  const result = original.apply(this, arguments);
                  notifyUrl();
                  return result;
                };
              });
              window.addEventListener('popstate', notifyUrl);
              notifyUrl();
              let lastUserTap = 0;
              let transitionAudio = new WeakMap();
              const recordUserTap = () => { lastUserTap = Date.now(); };
              window.addEventListener('pointerdown', recordUserTap, true);
              window.addEventListener('touchstart', recordUserTap, true);
              const appInBackground = () => {
                try { return Boolean(window.CleanTubeBridge && window.CleanTubeBridge.isAppInBackground()); } catch (_) { return false; }
              };
              let mediaReports = [];
              const reportMedia = (kind, video) => {
                try {
                  const now = Date.now();
                  mediaReports = mediaReports.filter(time => now - time < 60000);
                  if (mediaReports.length >= 30) return;
                  mediaReports.push(now);
                  window.CleanTubeBridge?.onMediaEvent(kind, 't=' + video.currentTime.toFixed(1) + ' muted=' + video.muted +
                    ' volume=' + video.volume.toFixed(2) + ' ready=' + video.readyState + ' net=' + video.networkState +
                    ' app=' + (appInBackground() ? 'background' : 'screen'));
                } catch (_) {}
              };
              let guardActions = [];
              const guardMayAct = () => {
                const now = Date.now();
                guardActions = guardActions.filter(time => now - time < 30000);
                if (guardActions.length >= 3) return false;
                guardActions.push(now);
                return true;
              };
              const playingVideo = () => Array.from(document.querySelectorAll('video'))
                .find(video => !video.paused && !video.ended);
              let lastReportedPlaying;
              let lastReportedBounds = '';
              const reportVideoBounds = () => {
                const video = playingVideo();
                if (!video || !video.videoWidth || !video.videoHeight) return;
                const rect = video.getBoundingClientRect();
                const bounds = [rect.left, rect.top, rect.width, rect.height,
                  window.innerWidth, window.innerHeight, video.videoWidth, video.videoHeight];
                const key = bounds.join(',');
                if (key !== lastReportedBounds) {
                  lastReportedBounds = key;
                  window.CleanTubeBridge?.onVideoBoundsChanged(...bounds);
                }
              };
              const reportPlaybackState = () => {
                const playing = Boolean(playingVideo());
                if (playing !== lastReportedPlaying) {
                  lastReportedPlaying = playing;
                  window.CleanTubeBridge?.onPlaybackStateChanged(playing);
                }
                reportVideoBounds();
              };
              const attachVideo = video => {
                if (video.__cleanTubePlaybackAttached) return;
                video.__cleanTubePlaybackAttached = true;
                ['play', 'playing', 'pause', 'ended', 'emptied', 'loadedmetadata', 'resize', 'volumechange', 'error', 'stalled'].forEach(eventName => {
                  video.addEventListener(eventName, () => {
                    reportPlaybackState(video);
                    if (['play', 'pause', 'ended', 'volumechange', 'error', 'stalled'].includes(eventName)) reportMedia(eventName, video);
                    // a volume the person just set is the one to keep; a mute the page sets on its own while the app is left is undone
                    if (eventName === 'volumechange' && Date.now() - lastUserTap < 1500) {
                      transitionAudio.set(video, { muted: video.muted, volume: video.volume });
                    }
                    if (eventName === 'volumechange' && appInBackground() && Date.now() - lastUserTap > 1500) {
                      const saved = transitionAudio.get(video);
                      if (saved && !saved.muted && saved.volume > 0 && (video.muted || video.volume === 0) && guardMayAct()) {
                        reportMedia('guard-volume', video);
                        video.muted = false;
                        video.volume = saved.volume;
                      }
                    }
                    if (eventName === 'playing') {
                      transitionAudio.set(video, { muted: video.muted, volume: video.volume });
                    }
                    if (
                      eventName === 'pause' &&
                      Date.now() - lastUserTap > 1000 &&
                      Date.now() - lastFocusLoss < 1500
                    ) {
                      reportMedia('guard-resume', video);
                      const audio = transitionAudio.get(video);
                      if (audio && !audio.muted) {
                        video.muted = false;
                        video.volume = audio.volume;
                      }
                      video.play().catch(() => {});
                    }
                  });
                });
                reportPlaybackState(video);
              };
              const attachVideos = () => document.querySelectorAll('video').forEach(attachVideo);
              new MutationObserver(attachVideos).observe(document.documentElement, {childList:true, subtree:true});
              attachVideos();
              window.addEventListener('resize', reportVideoBounds);
              window.addEventListener('scroll', reportVideoBounds, true);
              window.__setPipTransition = active => {
                document.documentElement.classList.toggle('cleantube-pip-transition', active);
              };
              window.__setPipMode = function(active) {
                document.documentElement.classList.toggle('cleantube-pip', active);
                if (active) {
                  requestAnimationFrame(() => {
                    document.querySelectorAll('video').forEach(video => {
                      if (!video.paused && !video.ended) {
                        const audio = transitionAudio.get(video);
                        if (audio && !audio.muted) {
                          video.muted = false;
                          video.volume = audio.volume;
                        }
                        video.play().catch(() => {});
                      }
                    });
                  });
                }
              };
              const clean = value => {
                if (!value || typeof value !== 'object') return value;
                ['adPlacements', 'playerAds', 'adSlots'].forEach(key => delete value[key]);
                if (value.streamingData && value.videoDetails) {
                  window.__cleanTubePlayerSnapshot = value;
                }
                return value;
              };
              const originalParse = JSON.parse;
              JSON.parse = function(text, reviver) { return clean(originalParse.call(this, text, reviver)); };
              if (window.Response && Response.prototype.json) {
                const originalJson = Response.prototype.json;
                Response.prototype.json = function() { return originalJson.call(this).then(clean); };
              }
              let videoId = new URL(location.href).searchParams.get('v');
              let segments = [];
              const loadSegments = id => {
                if (!id) return;
                fetch('https://sponsor.ajay.app/api/skipSegments?videoID=' + encodeURIComponent(id) + '&categories=["sponsor","selfpromo","interaction"]')
                  .then(response => response.ok ? response.json() : [])
                  .then(data => { segments = Array.isArray(data) ? data.map(item => item.segment).filter(Boolean) : []; })
                  .catch(() => {});
              };
              loadSegments(videoId);
              setInterval(() => {
                reportPlaybackState();
                document.querySelectorAll('.ytp-ad-skip-button, .ytp-skip-ad-button, button[aria-label*="Skip"]').forEach(button => button.click());
                document.querySelectorAll('video.ad-showing').forEach(video => { video.currentTime = video.duration || 0; });
                const currentId = new URL(location.href).searchParams.get('v');
                if (currentId !== videoId) { videoId = currentId; segments = []; loadSegments(videoId); }
                const video = document.querySelector('video');
                if (video && Number.isFinite(video.currentTime)) {
                  segments.forEach(segment => {
                    if (video.currentTime >= segment[0] && video.currentTime < segment[1]) video.currentTime = segment[1];
                  });
                }
              }, 350);
            })();
        """.trimIndent()
    }
}
