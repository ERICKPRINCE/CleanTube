package com.example.cleantube

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.util.Rational
import android.view.View
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.Button
import android.widget.Toast
import androidx.annotation.Keep
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.launch
import org.json.JSONObject
import org.json.JSONArray
import org.json.JSONTokener
import kotlin.coroutines.resume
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
    private lateinit var saveButton: Button
    private lateinit var offlineLibraryView: OfflineLibraryView
    private val offlineRepository by lazy { OfflineRepository(this) }
    private var offlinePlayer: ExoPlayer? = null
    private var offlinePlayerView: PlayerView? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var currentPageUrl = ""
    @Volatile
    private var isVideoPlaying = false

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        fullscreenContainer = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            visibility = View.GONE
        }
        webView = BackgroundWebView(this) { !isFinishing && !isDestroyed }
        rootContainer = FrameLayout(this).apply {
            addView(
                webView,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
            addView(
                fullscreenContainer,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
        }
        setContentView(rootContainer)
        addOfflineControls()

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            cacheMode = WebSettings.LOAD_DEFAULT
        }
        OkHttpDownloader.webViewUserAgent = webView.settings.userAgentString
        OkHttpDownloader.appContext = applicationContext
        webView.addJavascriptInterface(CleanTubeBridge(), "CleanTubeBridge")
        CookieManager.getInstance().setAcceptCookie(true)
        webView.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                super.onPageStarted(view, url, favicon)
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
                if (request.isForMainFrame && !isOnline()) showOfflineLibrary()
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
            }

            override fun onHideCustomView() {
                hideCustomView()
            }
        }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (customView != null) {
                    hideCustomView()
                } else if (webView.canGoBack()) {
                    webView.goBack()
                } else {
                    finish()
                }
            }
        })
        if (savedInstanceState == null) {
            webView.loadUrl("https://m.youtube.com")
        } else {
            webView.restoreState(savedInstanceState)
        }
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
        if (isVideoPlaying && Build.VERSION.SDK_INT in Build.VERSION_CODES.O..Build.VERSION_CODES.R) {
            enterPictureInPictureMode(buildPictureInPictureParams(isVideoPlaying))
        }
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private fun buildPictureInPictureParams(playing: Boolean): android.app.PictureInPictureParams {
        val builder = android.app.PictureInPictureParams.Builder()
            .setAspectRatio(Rational(16, 9))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setAutoEnterEnabled(playing)
            builder.setSeamlessResizeEnabled(true)
        }
        return builder.build()
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        webView.evaluateJavascript(
            "window.__setPipMode && window.__setPipMode($isInPictureInPictureMode);",
            null
        )
    }

    override fun onSaveInstanceState(outState: Bundle) {
        webView.saveState(outState)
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
        val offlineButton = Button(this).apply {
            text = "Offline"
            setOnClickListener { showOfflineLibrary() }
        }
        rootContainer.addView(
            offlineButton,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                android.view.Gravity.BOTTOM or android.view.Gravity.END
            ).apply {
                setMargins(0, 0, 16, 16)
            }
        )
        saveButton = Button(this).apply {
            text = "↓ Save"
            setTextColor(Color.WHITE)
            setTextSize(14f)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setBackgroundColor(Color.rgb(229, 57, 53))
            elevation = 12f
            visibility = View.GONE
            setOnClickListener { startDownloadFlow(currentPageUrl) }
        }
        rootContainer.addView(
            saveButton,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                android.view.Gravity.BOTTOM or android.view.Gravity.END
            ).apply {
                setMargins(0, 0, 16, 72)
            }
        )
        val logsButton = Button(this).apply {
            text = "Logs"
            setOnClickListener { showDiagnostics() }
        }
        rootContainer.addView(
            logsButton,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                android.view.Gravity.BOTTOM or android.view.Gravity.START
            ).apply {
                setMargins(16, 0, 0, 16)
            }
        )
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
        val show = url.contains("/watch") || url.contains("/shorts/")
        saveButton.visibility = if (show) View.VISIBLE else View.GONE
    }

    private fun startDownloadFlow(rawUrl: String) {
        val targetUrl = offlineRepository.normalizeYoutubeUrl(rawUrl.ifBlank { currentPageUrl })
        DiagnosticLog.info(this, "Download requested for $targetUrl")
        if (targetUrl.isBlank()) {
            DiagnosticLog.error(this, "Download rejected because target URL is blank")
            Toast.makeText(this, "No video page is open", Toast.LENGTH_SHORT).show()
            return
        }
        Toast.makeText(this, "Fetching video formats...", Toast.LENGTH_SHORT).show()
        val loading = android.app.AlertDialog.Builder(this)
            .setTitle("Extracting streams...")
            .setMessage("Please wait")
            .setCancelable(false)
            .create()
        loading.show()
        lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            try {
                val extracted = runCatching {
                    DiagnosticLog.info(this@MainActivity, "Trying NewPipe extraction")
                    offlineRepository.fetchStreamOptions(targetUrl)
                }.getOrElse {
                    DiagnosticLog.error(
                        this@MainActivity,
                        "NewPipe extraction failed; trying WebView fallback",
                        it
                    )
                    extractStreamsFromWebViewFallback()
                }
                val (title, channel, options) = extracted
                DiagnosticLog.info(
                    this@MainActivity,
                    "Extraction returned ${options.size} stream(s)"
                )
                runOnUiThread {
                    loading.dismiss()
                    if (options.isEmpty()) {
                        DiagnosticLog.error(this@MainActivity, "Both extraction paths returned zero streams")
                        android.app.AlertDialog.Builder(this@MainActivity)
                            .setTitle("Nothing to download")
                            .setMessage("No downloadable streams found")
                            .setPositiveButton("OK", null)
                            .show()
                        return@runOnUiThread
                    }
                    val labels = options.map { it.label }.toTypedArray()
                    android.app.AlertDialog.Builder(this@MainActivity)
                        .setTitle("Choose quality")
                        .setItems(labels) { _, which ->
                            offlineRepository.enqueueDownload(title, channel, options[which])
                            Toast.makeText(
                                this@MainActivity,
                                "Download started — check notifications or Offline Library",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                        .setNegativeButton("Cancel", null)
                        .show()
                }
            } catch (error: Exception) {
                DiagnosticLog.error(this@MainActivity, "Download extraction failed", error)
                runOnUiThread {
                    loading.dismiss()
                    android.app.AlertDialog.Builder(this@MainActivity)
                        .setTitle("Download failed")
                        .setMessage(error.message ?: "Unable to extract streams")
                        .setPositiveButton("OK", null)
                        .show()
                }
            }
        }
    }

    private suspend fun extractStreamsFromWebViewFallback(): Triple<String, String, List<StreamOption>> =
            suspendCancellableCoroutine { continuation ->
                DiagnosticLog.info(this, "Evaluating WebView player-response fallback")
                runOnUiThread {
                    val script = """
                        (() => {
                          const currentVideo = document.querySelector('video');
                          const currentSrc = currentVideo && currentVideo.currentSrc
                            ? currentVideo.currentSrc : '';
                          const player = window.__cleanTubePlayerSnapshot ||
                            window.ytInitialPlayerResponse || {};
                          const details = player.videoDetails || {};
                          const streaming = player.streamingData || {};
                          const adaptive = streaming.adaptiveFormats || [];
                          const progressive = streaming.formats || [];
                          return JSON.stringify({
                            title: details.title || document.title || '',
                            author: details.author || 'YouTube',
                            currentSrc: currentSrc,
                            formats: progressive.concat(adaptive)
                          });
                        })();
                    """.trimIndent()
                    webView.evaluateJavascript(script) { result ->
                        runCatching {
                            val encoded = result.trim()
                            val payload = JSONTokener(encoded).nextValue() as? String
                                ?: encoded
                            val root = JSONObject(payload)
                            val title = root.optString("title", "YouTube video")
                            val author = root.optString("author", "YouTube")
                            val options = buildList {
                                val currentSrc = root.optString("currentSrc")
                                if (currentSrc.startsWith("http")) {
                                    add(
                                        StreamOption(
                                            "Current video quality MP4",
                                            currentSrc,
                                            "mp4",
                                            false
                                        )
                                    )
                                }
                                val formats = root.optJSONArray("formats") ?: JSONArray()
                                for (index in 0 until formats.length()) {
                                    val format = formats.optJSONObject(index) ?: continue
                                    val url = format.optString("url")
                                    if (url.isBlank()) continue
                                    val mime = format.optString("mimeType")
                                    val audioOnly = mime.startsWith("audio/")
                                    val videoOnly = mime.startsWith("video/") &&
                                        format.optString("qualityLabel").isNotBlank()
                                    if (!audioOnly && !videoOnly) continue
                                    add(
                                        StreamOption(
                                            if (audioOnly) "Audio M4A" else
                                                "${format.optString("qualityLabel", "Video")} MP4",
                                            url,
                                            if (audioOnly) "m4a" else "mp4",
                                            audioOnly
                                        )
                                    )
                                }
                            }.distinctBy { it.url }
                            if (options.isEmpty()) error("No downloadable streams found")
                            Triple(title, author, options)
                        }.onSuccess {
                            DiagnosticLog.info(this@MainActivity, "WebView fallback parsed ${it.third.size} stream(s)")
                            continuation.resume(it)
                        }.onFailure {
                            DiagnosticLog.error(this@MainActivity, "WebView fallback parsing failed", it)
                            continuation.resumeWith(Result.failure(it))
                        }
                    }
                }
            }

    private fun showOfflineLibrary() {
        if (!::offlineLibraryView.isInitialized) {
            offlineLibraryView = OfflineLibraryView(
                this,
                offlineRepository,
                onBack = { hideOfflineLibrary() },
                onPlay = ::playOffline
            )
        } else {
            offlineLibraryView.refresh()
        }
        rootContainer.addView(
            offlineLibraryView,
            FrameLayout.LayoutParams(-1, -1)
        )
    }

    private fun hideOfflineLibrary() {
        if (::offlineLibraryView.isInitialized) rootContainer.removeView(offlineLibraryView)
    }

    private fun playOffline(item: OfflineItem) {
        val file = offlineRepository.fileFor(item)
        if (!file.exists()) {
            Toast.makeText(this, "Offline file is not available", Toast.LENGTH_SHORT).show()
            return
        }
        releaseOfflinePlayer()
        offlinePlayer = ExoPlayer.Builder(this).build().also { player ->
            player.setMediaItem(MediaItem.fromUri(file.toURI().toString()))
            player.prepare()
            player.playWhenReady = true
        }
        offlinePlayerView = PlayerView(this).apply {
            player = offlinePlayer
            setBackgroundColor(Color.BLACK)
        }
        rootContainer.addView(offlinePlayerView, FrameLayout.LayoutParams(-1, -1))
        ContextCompat.startForegroundService(this, Intent(this, AudioKeepAliveService::class.java))
    }

    private fun releaseOfflinePlayer() {
        offlinePlayerView?.let(rootContainer::removeView)
        offlinePlayerView = null
        offlinePlayer?.release()
        offlinePlayer = null
    }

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
                    if (!isVideoPlaying) showOfflineLibrary()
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
        customView?.let(fullscreenContainer::removeView)
        fullscreenContainer.visibility = View.GONE
        webView.visibility = View.VISIBLE
        customViewCallback?.onCustomViewHidden()
        customView = null
        customViewCallback = null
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
            isVideoPlaying = playing
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                runOnUiThread {
                    setPictureInPictureParams(buildPictureInPictureParams(playing))
                }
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
        private val CLEANUP_SCRIPT = """
            (() => {
              if (window.__cleanTubeInstalled) return;
              window.__cleanTubeInstalled = true;
              try {
                Object.defineProperty(document, 'hidden', {get: () => false, configurable: true});
                Object.defineProperty(document, 'visibilityState', {get: () => 'visible', configurable: true});
                document.hasFocus = () => true;
                let lastFocusLoss = 0;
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
                '.cleantube-pip ytm-mobile-topbar, .cleantube-pip ytm-mobile-bottom-navigation, .cleantube-pip nav, .cleantube-pip header { display:none !important; }';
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
              const reportPlaybackState = video => {
                window.CleanTubeBridge?.onPlaybackStateChanged(!video.paused && !video.ended);
              };
              const attachVideo = video => {
                if (video.__cleanTubePlaybackAttached) return;
                video.__cleanTubePlaybackAttached = true;
                ['play', 'playing', 'pause', 'ended'].forEach(eventName => {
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
