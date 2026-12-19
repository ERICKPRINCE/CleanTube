package com.example.cleantube

import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.cleantube.diag.Diag
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.lang.ref.WeakReference

/**
 * Owns the round Download button on video pages: where it sits, which look it shows for the page's video, and what a tap does.
 * It follows the library's item and progress flows and calls the same service actions as the Downloads screen,
 * so the data layer and the service are untouched.
 */
class DownloadButtonController(
    private val activity: AppCompatActivity,
    root: FrameLayout,
    private val repository: OfflineRepository,
    private val startDownload: () -> Unit,
    private val play: (OfflineItem) -> Unit
) {
    /** What the debug check compares: what the button shows against what the library says it should show. */
    data class Snapshot(
        val wanted: Boolean,
        val previewing: Boolean,
        val shown: DownloadButtonState,
        val expected: DownloadButtonState,
        val matching: Int
    )

    private val view = DownloadButtonView(activity)
    private val menus = DownloadMenus(activity, repository, play)

    @Volatile
    private var pageUrl = ""

    @Volatile
    private var wanted = false

    @Volatile
    private var previewing = false

    @Volatile
    private var shownState = DownloadButtonState.DOWNLOAD

    @Volatile
    private var latestItems: List<OfflineItem> = emptyList()

    @Volatile
    private var latestProgress: Map<String, DownloadProgress> = emptyMap()

    private var currentItem: OfflineItem? = null

    init {
        view.visibility = View.GONE
        view.contentDescription = activity.getString(R.string.download_button_start)
        root.addView(
            view,
            FrameLayout.LayoutParams(dp(56), dp(56), Gravity.BOTTOM or Gravity.END).apply {
                bottomMargin = dp(64 + 16)
                marginEnd = dp(16)
            }
        )
        view.setOnClickListener { onTap() }
        activity.lifecycleScope.launch {
            activity.repeatOnLifecycle(Lifecycle.State.STARTED) {
                combine(repository.itemsFlow, repository.downloadProgress) { items, progress -> Pair(items, progress) }
                    .collect { (items, progress) -> refresh(items, progress) }
            }
        }
        current = WeakReference(this)
    }

    /** Called whenever the navigation bar is updated: [show] is true on a video page with the bar showing. */
    fun update(show: Boolean, url: String) {
        val urlChanged = url != pageUrl
        pageUrl = url
        if (wanted != show) {
            wanted = show
            Diag.i("ui", "dlbutton ${if (show) "shown" else "hidden"}")
        }
        view.visibility = if (show || previewing) View.VISIBLE else View.GONE
        if (urlChanged || show) refresh(latestItems, latestProgress)
    }

    private fun refresh(items: List<OfflineItem>, progress: Map<String, DownloadProgress>) {
        latestItems = items
        latestProgress = progress
        if (previewing) return
        val matching = matchingItems(items)
        val picked = DownloadButtonModel.pick(matching.map { facts(it, progress) })
        val item = picked?.let { chosen -> matching.firstOrNull { it.id == chosen.id } }
        currentItem = item
        val state = picked?.let { DownloadButtonModel.stateOf(it) } ?: DownloadButtonState.DOWNLOAD
        val before = shownState
        shownState = state
        view.setState(state, picked?.percent)
        view.contentDescription = activity.getString(descriptionFor(state))
        if (before != state) {
            Diag.i(
                "ui",
                "dlbutton $before -> $state status=${item?.status ?: "none"} percent=${picked?.percent ?: "-"} " +
                    "url=${repository.normalizeYoutubeUrl(pageUrl)}"
            )
        }
    }

    private fun matchingItems(items: List<OfflineItem>): List<OfflineItem> {
        val target = repository.normalizeYoutubeUrl(pageUrl)
        return if (target.isBlank()) emptyList() else items.filter { it.sourceUrl == target }
    }

    private fun facts(item: OfflineItem, progress: Map<String, DownloadProgress>): DownloadFacts =
        DownloadFacts(item.id, item.status, item.isCompleted, progress[item.id]?.percent ?: item.progressPercent)

    private fun descriptionFor(state: DownloadButtonState): Int = when (state) {
        DownloadButtonState.DOWNLOAD -> R.string.download_button_start
        DownloadButtonState.DOWNLOADING -> R.string.download_button_downloading
        DownloadButtonState.PAUSED -> R.string.download_button_paused
        DownloadButtonState.DOWNLOADED -> R.string.download_button_done
        DownloadButtonState.FAILED -> R.string.download_button_failed
    }

    // ---- taps ------------------------------------------------------------------------------------------------------

    private fun onTap() {
        if (previewing) return
        val item = currentItem
        when (shownState) {
            DownloadButtonState.DOWNLOAD -> startDownload()
            DownloadButtonState.DOWNLOADING -> if (item != null) menus.showRunning(item, paused = false)
            DownloadButtonState.PAUSED -> if (item != null) menus.showRunning(item, paused = true)
            DownloadButtonState.DOWNLOADED -> if (item != null) menus.showFinished(item)
            DownloadButtonState.FAILED -> if (item != null) menus.retry(item)
        }
    }

    // ---- debug -----------------------------------------------------------------------------------------------------

    fun snapshot(): Snapshot {
        val progress = latestProgress
        val matching = matchingItems(latestItems)
        val expected = DownloadButtonModel.stateFor(matching.map { facts(it, progress) })
        return Snapshot(wanted, previewing, shownState, expected, matching.size)
    }

    fun summary(): String = if (wanted) shownState.name.lowercase() else "hidden"

    /** Debug tool: steps the real button through its looks without touching any download, then goes back to the real state. */
    fun preview(): String {
        if (!wanted) return "Open a video page first: the button only shows there. Then run this tool again."
        if (previewing) return "The preview is already running."
        previewing = true
        val steps = listOf<Pair<DownloadButtonState, Int?>>(
            Pair(DownloadButtonState.DOWNLOAD, null),
            Pair(DownloadButtonState.DOWNLOADING, 25),
            Pair(DownloadButtonState.DOWNLOADING, 70),
            Pair(DownloadButtonState.PAUSED, 70),
            Pair(DownloadButtonState.DOWNLOADED, null),
            Pair(DownloadButtonState.FAILED, null)
        )
        fun step(index: Int) {
            if (index >= steps.size) {
                previewing = false
                refresh(latestItems, latestProgress)
                return
            }
            view.setState(steps[index].first, steps[index].second)
            view.postDelayed({ step(index + 1) }, 3000L)
        }
        view.post { step(0) }
        Diag.i("ui", "dlbutton preview started")
        return "Stepping the button through Download, Downloading 25 and 70 percent, Paused, Downloaded and Failed, " +
            "3 seconds each. Close Logs to watch it; nothing is downloaded."
    }

    /** Debug tool: shows the quality sheet without starting a download. */
    fun previewQualitySheet() {
        activity.runOnUiThread {
            DownloadSheets.showQuality(activity, QualityPreset.values().toList()) { preset ->
                Diag.i("ui", "quality sheet preview: chose ${preset.name}, nothing was started")
            }
        }
    }

    private fun dp(value: Int): Int = (value * activity.resources.displayMetrics.density).toInt()

    companion object {
        /** The controller of the main screen, for the debug checks and tools. */
        @Volatile
        var current: WeakReference<DownloadButtonController>? = null
    }
}
