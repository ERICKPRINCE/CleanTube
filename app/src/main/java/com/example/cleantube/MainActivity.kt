package com.example.cleantube

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import java.io.ByteArrayInputStream

private class BackgroundWebView(context: android.content.Context) : WebView(context) {
    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(if (visibility != View.GONE) View.VISIBLE else visibility)
    }
}

class MainActivity : AppCompatActivity() {
    private lateinit var webView: BackgroundWebView
    private var customView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null
    private lateinit var fullscreenContainer: FrameLayout

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        fullscreenContainer = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            visibility = View.GONE
        }
        webView = BackgroundWebView(this)
        val root = FrameLayout(this).apply {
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
        setContentView(root)

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            cacheMode = WebSettings.LOAD_DEFAULT
        }
        CookieManager.getInstance().setAcceptCookie(true)
        webView.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                super.onPageStarted(view, url, favicon)
                view.evaluateJavascript(CLEANUP_SCRIPT, null)
            }

            override fun onPageFinished(view: WebView, url: String) {
                super.onPageFinished(view, url)
                view.evaluateJavascript(CLEANUP_SCRIPT, null)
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
        stopService(Intent(this, AudioKeepAliveService::class.java))
    }

    override fun onSaveInstanceState(outState: Bundle) {
        webView.saveState(outState)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        hideCustomView()
        webView.destroy()
        super.onDestroy()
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

    companion object {
        private val CLEANUP_SCRIPT = """
            (() => {
              if (window.__cleanTubeInstalled) return;
              window.__cleanTubeInstalled = true;
              try {
                Object.defineProperty(document, 'hidden', {get: () => false, configurable: true});
                Object.defineProperty(document, 'visibilityState', {get: () => 'visible', configurable: true});
                document.addEventListener('visibilitychange', e => e.stopImmediatePropagation(), true);
              } catch (_) {}
              const style = document.createElement('style');
              style.textContent = 'ytm-promoted-sparkles-web-renderer, ytm-companion-ad-renderer, .ad-container { display:none !important; }';
              (document.head || document.documentElement).appendChild(style);
              const clean = value => {
                if (!value || typeof value !== 'object') return value;
                ['adPlacements', 'playerAds', 'adSlots'].forEach(key => delete value[key]);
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
