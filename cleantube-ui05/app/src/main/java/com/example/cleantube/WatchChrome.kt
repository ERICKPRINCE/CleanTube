package com.example.cleantube

import android.os.Handler
import android.os.Looper
import android.webkit.WebView
import android.widget.FrameLayout
import com.example.cleantube.diag.Diag
import org.json.JSONObject
import org.json.JSONTokener
import java.lang.ref.WeakReference
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * On the Watch page YouTube draws its own bottom bar, so there are two bars. This makes the content area taller by the height
 * of YouTube's bar, so that bar sits under CleanTube's. Layout only: the page script is not touched. The bar's height is
 * read from the page (read-only), and nothing changes when the bar is not there or is not a fixed bar at the bottom.
 */
class WatchChrome(
    private val container: FrameLayout,
    private val currentWebView: () -> WebView
) {
    /** What the page says about YouTube's bottom bar. Positions are in CSS pixels, which are dp in the WebView. */
    class Probe(
        val found: Boolean,
        val position: String,
        val display: String,
        val visibility: String,
        val top: Int,
        val bottom: Int,
        val viewport: Int
    )

    private val density = container.resources.displayMetrics.density
    private val handler = Handler(Looper.getMainLooper())
    private val measure = Runnable { probe { handleProbe(it) } }
    private var wantedDp = 0
    private var barShowing = true

    @Volatile
    var enabled = true
        private set

    @Volatile
    var onWatchPage = false
        private set

    @Volatile
    var appliedDp = 0
        private set

    init {
        current = WeakReference(this)
    }

    /**
     * Called whenever the navigation bar is updated. [barShowing] is false in fullscreen and picture-in-picture, where
     * MainActivity sets the content bounds itself; [browser] is true on the Watch page.
     */
    fun update(barShowing: Boolean, browser: Boolean) {
        this.barShowing = barShowing
        handler.removeCallbacks(measure)
        if (!barShowing) {
            appliedDp = 0
            onWatchPage = false
            return
        }
        onWatchPage = browser
        if (!browser || !enabled) {
            setExtension(0)
            return
        }
        setExtension(wantedDp)
        for (delay in longArrayOf(400L, 1500L, 4000L)) handler.postDelayed(measure, delay)
    }

    private fun setExtension(dp: Int) {
        val params = container.layoutParams as? FrameLayout.LayoutParams ?: return
        val target = (WatchChromePolicy.contentMarginDp(BAR_DP, dp) * density).toInt()
        if (params.bottomMargin == target && appliedDp == dp) return
        params.bottomMargin = target
        container.layoutParams = params
        if (appliedDp != dp) Diag.i("ui", "chrome ext=${dp}dp (was ${appliedDp}dp)")
        appliedDp = dp
    }

    private fun handleProbe(probe: Probe?) {
        if (!onWatchPage || !enabled) return
        val dp = if (probe == null) {
            wantedDp
        } else {
            WatchChromePolicy.extensionDp(
                probe.found, probe.position, probe.display, probe.visibility, probe.top, probe.bottom, probe.viewport
            )
        }
        if (dp != wantedDp) {
            Diag.i(
                "ui",
                "chrome probe found=${probe?.found} position=${probe?.position} bar=${probe?.let { it.viewport - it.top }}dp -> ext=${dp}dp"
            )
        }
        wantedDp = dp
        setExtension(dp)
    }

    /** Reads YouTube's bottom bar from the page. Read-only. Must be called on the main thread. */
    fun probe(done: (Probe?) -> Unit) {
        try {
            currentWebView().evaluateJavascript(PROBE_JS) { raw -> done(parse(raw)) }
        } catch (t: Throwable) {
            Diag.w("ui", "chrome probe failed: ${t.javaClass.simpleName}")
            done(null)
        }
    }

    private fun parse(raw: String?): Probe? {
        if (raw == null || raw == "null") return null
        return try {
            val text = JSONTokener(raw).nextValue() as? String ?: return null
            val json = JSONObject(text)
            Probe(
                json.optBoolean("found"),
                json.optString("pos"),
                json.optString("disp"),
                json.optString("vis"),
                json.optInt("top"),
                json.optInt("bottom"),
                json.optInt("vh")
            )
        } catch (t: Throwable) {
            Diag.w("ui", "chrome probe unreadable: ${t.javaClass.simpleName}")
            null
        }
    }

    // ---- debug -----------------------------------------------------------------------------------------------------

    /** For the debug check, which runs off the main thread: asks the page now and waits for the answer. */
    fun probeBlocking(timeoutMs: Long): Probe? {
        val latch = CountDownLatch(1)
        var result: Probe? = null
        handler.post {
            probe { found ->
                result = found
                latch.countDown()
            }
        }
        return if (latch.await(timeoutMs, TimeUnit.MILLISECONDS)) result else null
    }

    /** Debug tool: switches the extra height off and on so the two can be compared. */
    fun toggle(): String {
        enabled = !enabled
        handler.post { update(barShowing, onWatchPage) }
        Diag.i("ui", "chrome extra height ${if (enabled) "on" else "off"} (from Logs)")
        return if (enabled) {
            "The extra page height is on: YouTube's own bar goes under ours."
        } else {
            "The extra page height is off: YouTube's own bar shows above ours again."
        }
    }

    companion object {
        /** The height of CleanTube's own bottom bar. The same 64 dp that MainActivity leaves for it. */
        private const val BAR_DP = 64

        private const val PROBE_JS = "(function(){var e=document.querySelector('ytm-pivot-bar-renderer,ytm-pivot-bar,.pivot-bar-renderer');" +
            "if(!e){return JSON.stringify({found:false,vh:Math.round(window.innerHeight)});}" +
            "var c=getComputedStyle(e),r=e.getBoundingClientRect();" +
            "return JSON.stringify({found:true,pos:c.position,disp:c.display,vis:c.visibility," +
            "top:Math.round(r.top),bottom:Math.round(r.bottom),vh:Math.round(window.innerHeight)});})()"

        /** The controller of the main screen, for the debug check and tool. */
        @Volatile
        var current: WeakReference<WatchChrome>? = null
    }
}
