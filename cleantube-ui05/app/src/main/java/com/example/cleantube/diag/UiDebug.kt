package com.example.cleantube.diag

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.webkit.WebView
import android.widget.TextView
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.example.cleantube.DownloadButtonController
import com.example.cleantube.R
import java.lang.ref.WeakReference
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.min

/**
 * Debug aids for how the screen looks. They arrive with the UI zips (ui01 on) and live in this one file.
 *
 * Log lines, always on, each written only when it changes: "ui layout" (theme, font scale, density, width, bar height) and
 * "ui nav" (the selected tab, whether Save is shown).
 * Checks, read-only and in every build: the navigation bar and layout, and the contrast of the colour palette in the active theme.
 * Debug tools, debug builds only: touch-target boxes, and a switch between the dark theme, the light theme and the phone's setting.
 *
 * Every entry point catches its own failures, so a problem in here is logged and never reaches the app.
 */
object UiDebug {
    private const val MIN_TARGET_DP = 48
    private const val BAR_HEIGHT_DP = 64
    private const val FAIL_BELOW = 3.0

    private class ColourPair(val name: String, val foreground: Int, val background: Int, val minimum: Double)

    private val pairs = listOf(
        ColourPair("text on page", R.color.library_text, R.color.library_background, 4.5),
        ColourPair("text on cards and bar", R.color.library_text, R.color.library_surface, 4.5),
        ColourPair("grey text on page", R.color.library_muted, R.color.library_background, 4.5),
        ColourPair("grey tab label on bar", R.color.library_muted, R.color.library_surface, 4.5),
        ColourPair("accent on cards and bar", R.color.library_accent, R.color.library_surface, 4.5),
        ColourPair("accent on selected tab", R.color.library_accent, R.color.library_icon_surface, 4.5),
        ColourPair("button label on accent", R.color.library_on_accent, R.color.library_accent, 4.5),
        ColourPair("Ready chip", R.color.library_success, R.color.library_success_surface, 4.5),
        ColourPair("Failed chip", R.color.library_error, R.color.library_error_surface, 4.5)
    )

    private val tabIds = listOf(R.id.navigation_home, R.id.navigation_offline, R.id.navigation_save, R.id.navigation_logs)

    @Volatile
    private var topActivity: WeakReference<Activity>? = null
    private var layoutListener: ViewTreeObserver.OnGlobalLayoutListener? = null
    private var barRef: WeakReference<ViewGroup>? = null
    private var lastLayoutLine = ""
    private var lastNavLine = ""
    private var overlay: TargetOverlay? = null

    fun register(app: Application, debuggable: Boolean) {
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: Activity) = guarded("resume") { attach(activity) }
            override fun onActivityPaused(activity: Activity) = guarded("pause") { detach(activity) }
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
        DiagRegistry.addCheck(DiagCheck("uibar", "Navigation bar and layout") { barCheck() })
        DiagRegistry.addCheck(DiagCheck("uicontrast", "Colour contrast of the palette") { contrastCheck() })
        DownloadUiDebug.register(debuggable)
        DownloadsDebug.register(debuggable)
        WatchChromeDebug.register(debuggable)
        if (!debuggable) return
        DiagRegistry.addTool(
            DiagTool(
                "uitargets",
                "Show or hide touch-target boxes",
                "Draws a box around every tappable part of the screen: green if it is 48 dp or larger, red if smaller, with its size. " +
                    "Close Logs to see them. They stay until you run this tool again."
            ) { toggleTargets() }
        )
        DiagRegistry.addTool(
            DiagTool(
                "uidark",
                "Dark theme for this app",
                "Switches this app to its dark colours whatever the phone is set to. It resets when the app restarts."
            ) { nightMode(AppCompatDelegate.MODE_NIGHT_YES, "uses the dark theme") }
        )
        DiagRegistry.addTool(
            DiagTool(
                "uilight",
                "Light theme for this app",
                "Switches this app to its light colours whatever the phone is set to. It resets when the app restarts."
            ) { nightMode(AppCompatDelegate.MODE_NIGHT_NO, "uses the light theme") }
        )
        DiagRegistry.addTool(
            DiagTool(
                "uifollow",
                "Follow the phone's theme",
                "Undoes the two tools above: the app goes back to the phone's dark or light setting."
            ) { nightMode(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM, "follows the phone's setting") }
        )
    }

    // ---- log lines -------------------------------------------------------------------------------------------------

    private fun attach(activity: Activity) {
        topActivity = WeakReference(activity)
        val decor = activity.window?.decorView ?: return
        val observer = decor.viewTreeObserver
        if (!observer.isAlive) return
        val listener = ViewTreeObserver.OnGlobalLayoutListener { guarded("layout") { logChanges(activity) } }
        layoutListener = listener
        observer.addOnGlobalLayoutListener(listener)
        decor.post { guarded("first layout") { logChanges(activity) } }
    }

    private fun detach(activity: Activity) {
        val listener = layoutListener ?: return
        layoutListener = null
        val observer = activity.window?.decorView?.viewTreeObserver ?: return
        if (observer.isAlive) observer.removeOnGlobalLayoutListener(listener)
    }

    private fun logChanges(activity: Activity) {
        val bar = barOf(activity) ?: return
        val resources = activity.resources
        val metrics = resources.displayMetrics
        val config = resources.configuration
        val dark = (config.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        val barText = if (bar.isShown) "${dp(bar.height, metrics.density)}dp" else "hidden"
        val layout = "theme=${if (dark) "dark" else "light"} fontScale=${config.fontScale} density=${metrics.density} " +
            "widthDp=${config.screenWidthDp} heightDp=${config.screenHeightDp} bar=$barText"
        if (layout != lastLayoutLine) {
            lastLayoutLine = layout
            Diag.i("ui", "layout $layout")
        }
        val button = DownloadButtonController.current?.get()?.summary() ?: "none"
        val nav = "selected=${selectedTab(bar)} download=$button"
        if (nav != lastNavLine) {
            lastNavLine = nav
            Diag.i("ui", "nav $nav")
        }
    }

    private fun selectedTab(bar: ViewGroup): String = when {
        bar.findViewById<View>(R.id.navigation_home)?.isSelected == true -> "watch"
        bar.findViewById<View>(R.id.navigation_offline)?.isSelected == true -> "downloads"
        else -> "none"
    }

    /** The bar is found once and remembered, so a layout pass costs four small look-ups instead of a search of the whole screen. */
    private fun barOf(activity: Activity): ViewGroup? {
        val known = barRef?.get()
        if (known != null && known.isAttachedToWindow) return known
        val found = activity.findViewById<View>(R.id.navigation_home)?.parent as? ViewGroup
        barRef = if (found != null) WeakReference(found) else null
        return found
    }

    // ---- checks ----------------------------------------------------------------------------------------------------

    private fun barCheck(): CheckResult {
        val activity = topActivity?.get() ?: return CheckResult(CheckStatus.SKIPPED, "the main screen is not open")
        return onMain(3000) { describeBar(activity) }
            ?: CheckResult(CheckStatus.SKIPPED, "the screen did not answer within 3 seconds")
    }

    /** Runs on the main thread: reads the bar's items, their sizes and where the bar sits relative to the system bars. */
    private fun describeBar(activity: Activity): CheckResult {
        val first = activity.findViewById<View>(R.id.navigation_home)
            ?: return CheckResult(CheckStatus.FAIL, "the navigation bar is not on this screen")
        val bar = first.parent as? ViewGroup ?: return CheckResult(CheckStatus.FAIL, "the navigation bar has no parent view")
        if (!bar.isShown) {
            return CheckResult(CheckStatus.SKIPPED, "the bar is hidden (fullscreen or picture-in-picture); run the check on the normal screen")
        }
        val density = activity.resources.displayMetrics.density
        val problems = ArrayList<String>()
        val shown = ArrayList<String>()
        var smallest = Int.MAX_VALUE
        for (id in tabIds) {
            val view = activity.findViewById<View>(id) ?: continue
            if (!view.isShown) continue
            val label = (view as? TextView)?.text?.toString().orEmpty()
            shown.add(label)
            smallest = min(smallest, min(dp(view.width, density), dp(view.height, density)))
            val spoken = view.contentDescription?.toString().orEmpty()
            if (!spoken.startsWith(label, ignoreCase = true)) problems.add("\"$label\" is spoken as \"$spoken\"")
        }
        val barDp = dp(bar.height, density)
        val insets = ViewCompat.getRootWindowInsets(bar)
        val insetPx = insets?.getInsets(WindowInsetsCompat.Type.systemBars())?.bottom ?: 0
        val decor = activity.window.decorView
        val decorAt = IntArray(2)
        val barAt = IntArray(2)
        decor.getLocationOnScreen(decorAt)
        bar.getLocationOnScreen(barAt)
        val gapPx = (decorAt[1] + decor.height) - (barAt[1] + bar.height)
        if (smallest < MIN_TARGET_DP) problems.add("smallest touch target is $smallest dp, below $MIN_TARGET_DP dp")
        if (barDp != BAR_HEIGHT_DP) problems.add("the bar is $barDp dp high but the page leaves room for $BAR_HEIGHT_DP dp")
        if (insetPx > gapPx) problems.add("the bottom ${dp(insetPx - gapPx, density)} dp of the bar sit under the system navigation bar")
        val facts = "${shown.size} items (${shown.joinToString(", ")}); smallest touch target $smallest dp; bar $barDp dp high, " +
            "${dp(gapPx, density)} dp above the window's bottom edge; system bar inset ${dp(insetPx, density)} dp"
        return if (problems.isEmpty()) CheckResult(CheckStatus.OK, facts) else CheckResult(CheckStatus.WARN, problems.joinToString("; ") + ". " + facts)
    }

    private fun contrastCheck(): CheckResult {
        val context: Context = topActivity?.get() ?: DiagRuntime.appContext()
        val dark = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        val theme = if (dark) "dark theme" else "light theme"
        val below = ArrayList<String>()
        var failed = false
        var lowest = Double.MAX_VALUE
        var lowestName = ""
        for (pair in pairs) {
            val ratio = Contrast.ratio(ContextCompat.getColor(context, pair.foreground), ContextCompat.getColor(context, pair.background))
            if (ratio < lowest) {
                lowest = ratio
                lowestName = pair.name
            }
            if (ratio < pair.minimum) {
                below.add("${pair.name} ${twoDecimals(ratio)} (needs ${twoDecimals(pair.minimum)})")
                if (ratio < FAIL_BELOW) failed = true
            }
        }
        return when {
            failed -> CheckResult(CheckStatus.FAIL, "$theme: ${below.joinToString("; ")}")
            below.isNotEmpty() -> CheckResult(CheckStatus.WARN, "$theme: ${below.joinToString("; ")}")
            else -> CheckResult(CheckStatus.OK, "$theme: all ${pairs.size} pairs pass; the lowest is $lowestName at ${twoDecimals(lowest)}")
        }
    }

    // ---- debug tools -----------------------------------------------------------------------------------------------

    private fun toggleTargets(): String {
        val activity = topActivity?.get() ?: return "The main screen is not open."
        val state = onMain(2000) {
            val decor = activity.window.decorView as ViewGroup
            val current = overlay
            if (current != null && current.parent === decor) {
                decor.removeView(current)
                overlay = null
                "off"
            } else {
                val view = TargetOverlay(activity)
                decor.addView(view, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                overlay = view
                "on"
            }
        } ?: return "The screen did not answer in time."
        Diag.i("ui", "touch-target boxes $state")
        return if (state == "on") {
            "Touch-target boxes are on: green is 48 dp or larger, red is smaller. Close Logs to see them, and run this tool again to hide them."
        } else {
            "Touch-target boxes are off."
        }
    }

    private fun nightMode(mode: Int, what: String): String {
        Diag.i("ui", "night mode: the app $what (set from Logs)")
        Handler(Looper.getMainLooper()).post { AppCompatDelegate.setDefaultNightMode(mode) }
        return "The app now $what. The screen redraws in a moment; this resets when the app restarts."
    }

    // ---- helpers ---------------------------------------------------------------------------------------------------

    private fun dp(px: Int, density: Float): Int = Math.round(px / density)

    private fun twoDecimals(value: Double): String = String.format(Locale.US, "%.2f", value)

    private fun guarded(what: String, block: () -> Unit) {
        try {
            block()
        } catch (t: Throwable) {
            try {
                Diag.e("ui", "ui probe failed: $what", t)
            } catch (_: Throwable) {
            }
        }
    }

    /** Runs [block] on the main thread and waits for it; null when the main thread does not get to it in time. */
    private fun <T> onMain(timeoutMs: Long, block: () -> T): T? {
        if (Looper.myLooper() == Looper.getMainLooper()) return block()
        val latch = CountDownLatch(1)
        var result: T? = null
        Handler(Looper.getMainLooper()).post {
            try {
                result = block()
            } catch (t: Throwable) {
                Diag.e("ui", "ui probe failed on the main thread", t)
            } finally {
                latch.countDown()
            }
        }
        return if (latch.await(timeoutMs, TimeUnit.MILLISECONDS)) result else null
    }

    /** Draws an outline and a size label over every tappable view on the screen. It does not take touches. */
    private class TargetOverlay(context: Context) : View(context) {
        private val metrics = context.resources.displayMetrics
        private val minPx = MIN_TARGET_DP * metrics.density
        private val good = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3f
            color = Color.argb(230, 0, 200, 83)
        }
        private val bad = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3f
            color = Color.argb(240, 255, 23, 68)
        }
        private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 10f, metrics)
            setShadowLayer(3f, 0f, 0f, Color.BLACK)
        }
        private val origin = IntArray(2)
        private val at = IntArray(2)
        private val refresh = object : Runnable {
            override fun run() {
                invalidate()
                postDelayed(this, 700)
            }
        }

        init {
            isClickable = false
            isFocusable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            post(refresh)
        }

        override fun onDetachedFromWindow() {
            removeCallbacks(refresh)
            super.onDetachedFromWindow()
        }

        override fun onDraw(canvas: Canvas) {
            val root = rootView as? ViewGroup ?: return
            getLocationOnScreen(origin)
            outline(root, canvas)
        }

        private fun outline(view: View, canvas: Canvas) {
            if (view === this || !view.isShown || view is WebView) return
            if (view.isClickable) {
                view.getLocationOnScreen(at)
                val left = (at[0] - origin[0]).toFloat()
                val top = (at[1] - origin[1]).toFloat()
                val small = view.width < minPx || view.height < minPx
                canvas.drawRect(left, top, left + view.width, top + view.height, if (small) bad else good)
                val size = "${Math.round(view.width / metrics.density)}x${Math.round(view.height / metrics.density)}"
                canvas.drawText(size, left + 6f, top + label.textSize + 4f, label)
            }
            if (view is ViewGroup) {
                for (i in 0 until view.childCount) outline(view.getChildAt(i), canvas)
            }
        }
    }
}
