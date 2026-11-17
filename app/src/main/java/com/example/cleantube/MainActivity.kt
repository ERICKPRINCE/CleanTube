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
import android.util.Rational
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.JavascriptInterface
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
import androidx.media3.common.Player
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
    private lateinit var saveButton: TextView
    private lateinit var offlineLibraryView: OfflineLibraryView
    private lateinit var navigationState: AppNavigationState
    private var offlinePlayerScreen: OfflinePlayerScreen? = null
    private val offlineRepository by lazy { OfflineRepository(this) }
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
        webView = BackgroundWebView(this) { !isFinishing && !isDestroyed }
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

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            cacheMode = WebSettings.LOAD_DEFAULT
        }
        offlineRepository.webViewUserAgent = webView.settings.userAgentString
        lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            runCatching { offlineRepository.initialize() }
                .onFailure { DiagnosticLog.error(this@MainActivity, "yt-dlp initialization failed", it) }
        }
        webView.addJavascriptInterface(CleanTubeBridge(), "CleanTubeBridge")
        CookieManager.getInstance().setAcceptCookie(true)
        webView.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                super.onPageStarted(view, url, favicon)
                playbackState.browserPlaying = false
                webVideoBounds = null
                webVideoAspectRatio = 16f / 9f
                updatePictureInPictureParams()
                updateCurrentPage(url)
                view.evaluateJavascript(CLEANUP_SCRIPT, null)
            }

            override fun onPageFinished(view: WebView, url: String) {
                super.onPageFinished(view, url)
                updateCurrentPage(url)
                view.evaluateJavascript(CLEANUP_SCRIPT, null)
            }

            override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
                super.doUpdateVisitedHistory(view, url, isReload)
                updateCurrentPage(url.orEmpty())
            }

            override fun onReceivedError(
                view: WebView,
                request: WebResourceRequest,
                error: android.webkit.WebResourceError
            ) {
                super.onReceivedError(view, request, error)
                DiagnosticLog.error(
                    this@MainActivity,
                    "WebView error ${error.errorCode}: ${error.description} url=${request.url}"
                )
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
        webView.webChromeClient = object : WebChromeClient() {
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
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                handleAppBack()
            }
        })
        if (savedInstanceState == null) {
            webView.loadUrl("https://m.youtube.com")
        } else {
            webView.restoreState(savedInstanceState)
        }
        restoreNavigation(savedInstanceState)
        requestNotificationPermission()
        registerNetworkListener()
    }

    override fun onStart() {
        super.onStart()
        ContextCompat.startForegroundService(
            this,
            Intent(this, AudioKeepAliveService::class.java)
        )
    }

    override fun onStop() {
        super.onStop()
        if (pipUiActive && !isChangingConfigurations) {
            offlinePlayer?.pause()
            pauseWebPlayback()
            setPipPresentation(false)
        }
        if (!isFinishing) {
            ContextCompat.startForegroundService(
                this,
                Intent(this, AudioKeepAliveService::class.java)
            )
        } else {
            stopService(Intent(this, AudioKeepAliveService::class.java))
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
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
        if (pipState.isTransitioningToPip) preparePictureInPicture()
    }

    private fun handleAppBack() {
        when (navigationState.backAction(isFullscreen, webView.canGoBack(), canEnterPictureInPicture())) {
            BackAction.ENTER_PICTURE_IN_PICTURE -> {
                if (!requestPictureInPicture()) {
                    Toast.makeText(this, R.string.player_pip_unavailable, Toast.LENGTH_SHORT).show()
                }
            }
            BackAction.EXIT_FULLSCREEN -> {
                if (customView != null) hideCustomView() else exitFullscreen()
            }
            BackAction.CLOSE_OFFLINE_PLAYER -> showOfflineLibrary()
            BackAction.SHOW_BROWSER -> showDestination(AppDestination.BROWSER)
            BackAction.WEB_HISTORY -> webView.goBack()
            BackAction.FINISH -> finish()
        }
    }

    private fun supportsPictureInPicture(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)

    private fun canEnterPictureInPicture(): Boolean =
        supportsPictureInPicture() && isVideoPlaying && !isFinishing && !isDestroyed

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
        updateNavigationBar()
    }

    private fun showDiagnostics() {
        val content = android.widget.TextView(this).apply {
            text = DiagnosticLog.read(this@MainActivity).ifBlank { "No diagnostics recorded yet." }
            setTextIsSelectable(true)
            setPadding(24, 16, 24, 16)
            typeface = android.graphics.Typeface.MONOSPACE
            textSize = 12f
        }
        val scroll = android.widget.ScrollView(this).apply { addView(content) }
        android.app.AlertDialog.Builder(this)
            .setTitle("CleanTube diagnostics")
            .setView(scroll)
            .setPositiveButton("Close", null)
            .setNeutralButton("Copy") { _, _ ->
                val clipboard = getSystemService(android.content.ClipboardManager::class.java)
                clipboard.setPrimaryClip(
                    android.content.ClipData.newPlainText("CleanTube diagnostics", content.text)
                )
                Toast.makeText(this, "Diagnostics copied", Toast.LENGTH_SHORT).show()
            }
            .show()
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
        val labels = QualityPreset.values().map { it.label }.toTypedArray()
        android.app.AlertDialog.Builder(this)
            .setTitle("Choose download quality")
            .setItems(labels) { _, which ->
                val preset = QualityPreset.values()[which]
                val loading = android.app.AlertDialog.Builder(this)
                    .setTitle("Downloading")
                    .setMessage("Starting yt-dlp...")
                    .setCancelable(false)
                    .create()
                loading.show()
                lifecycleScope.launch {
                    try {
                        offlineRepository.downloadWithYtDlp(
                            targetUrl,
                            webView.title.orEmpty().ifBlank { "YouTube video" },
                            preset
                        ) {
                            runOnUiThread {
                                loading.setMessage(
                                    offlineRepository.activeProgressMap.values.firstOrNull()?.label
                                        ?: "Downloading..."
                                )
                            }
                        }
                        runOnUiThread {
                            loading.dismiss()
                            Toast.makeText(this@MainActivity, "Download completed", Toast.LENGTH_LONG).show()
                            if (::offlineLibraryView.isInitialized) offlineLibraryView.refresh()
                        }
                    } catch (error: Exception) {
                        runOnUiThread {
                            loading.dismiss()
                            android.app.AlertDialog.Builder(this@MainActivity)
                                .setTitle("Download failed")
                                .setMessage(error.message ?: "yt-dlp failed")
                                .setPositiveButton("OK", null)
                                .show()
                        }
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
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
            onPlay = ::playOffline
        ).apply {
            visibility = View.GONE
        }
        contentContainer.addView(offlineLibraryView, FrameLayout.LayoutParams(-1, -1))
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
        val showSave = browser &&
            (currentPageUrl.contains("/watch") || currentPageUrl.contains("/shorts/"))
        saveButton.visibility = if (showSave) View.VISIBLE else View.GONE
        navigationBar.visibility = if (isFullscreen || pipUiActive || isInPictureInPictureMode) View.GONE else View.VISIBLE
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
        ContextCompat.startForegroundService(this, Intent(this, AudioKeepAliveService::class.java))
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
    }

    companion object {
        private const val STATE_DESTINATION = "app_destination"
        private const val STATE_OFFLINE_ITEM_ID = "offline_item_id"
        private const val STATE_OFFLINE_POSITION = "offline_position"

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
                ['play', 'playing', 'pause', 'ended', 'emptied', 'loadedmetadata', 'resize'].forEach(eventName => {
                  video.addEventListener(eventName, () => {
                    reportPlaybackState(video);
                    if (eventName === 'playing') {
                      transitionAudio.set(video, { muted: video.muted, volume: video.volume });
                    }
                    if (
                      eventName === 'pause' &&
                      Date.now() - lastUserTap > 1000 &&
                      Date.now() - lastFocusLoss < 1500
                    ) {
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
