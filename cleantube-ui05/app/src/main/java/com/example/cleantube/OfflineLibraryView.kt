package com.example.cleantube

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.os.SystemClock
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.Window
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import com.example.cleantube.diag.Diag
import com.example.cleantube.diag.FrameWatcher
import java.lang.ref.WeakReference

/**
 * The Downloads screen: one row for each library item, running and paused downloads first, then failed, then finished.
 * A row has a thumbnail, the title, the size or the live progress, and a status icon whose tap opens the item's menu.
 * The pencil turns on edit mode: each row gets a tick mark, Select all appears, and a Delete bar replaces Find more to download.
 * [renderItems], [updateProgress] and [refresh] are called exactly as before.
 */
class OfflineLibraryView(
    context: Context,
    private val repository: OfflineRepository,
    private val onBack: () -> Unit,
    private val onPlay: (OfflineItem) -> Unit,
    private val onItemMenu: (OfflineItem, DownloadButtonState) -> Unit,
    private val onDeleteSelected: (List<OfflineItem>, () -> Unit) -> Unit = { _, done -> done() }
) : LinearLayout(context) {
    private class Bound(
        val item: OfflineItem,
        val row: View,
        val meta: TextView,
        val status: DownloadButtonView,
        val mark: SelectMarkView?
    )

    /** What the debug checks compare: the rows on screen against the library, and the ticked rows against the Delete button. */
    class DebugState(
        val rows: Int,
        val samples: Boolean,
        val renderedIds: Set<String>,
        val libraryIds: Set<String>,
        val editing: Boolean,
        val selected: Int,
        val barCount: Int
    )

    private val bound = mutableMapOf<String, Bound>()
    private var lastItems: List<OfflineItem> = emptyList()
    private var shownIds: List<String> = emptyList()
    private var prunedFor: Set<String> = emptySet()
    private val frames = FrameWatcher("downloads")
    private val selection = EditSelection()

    @Volatile
    private var samples = false

    @Volatile
    private var editing = false

    @Volatile
    private var rowCount = 0

    @Volatile
    private var renderedIds: Set<String> = emptySet()

    @Volatile
    private var selectedCount = 0

    @Volatile
    private var barCount = 0

    private val rerender = Runnable { renderItems(lastItems) }

    init {
        orientation = VERTICAL
        setBackgroundColor(ContextCompat.getColor(context, R.color.dl_background))
        LayoutInflater.from(context).inflate(R.layout.downloads_screen, this, true)
        ViewCompat.setAccessibilityHeading(findViewById<View>(R.id.downloads_title), true)
        findViewById<View>(R.id.downloads_edit).setOnClickListener { setEditMode(true) }
        findViewById<View>(R.id.downloads_done).setOnClickListener { setEditMode(false) }
        findViewById<View>(R.id.downloads_select_all).setOnClickListener { toggleSelectAll() }
        findViewById<View>(R.id.downloads_delete).setOnClickListener { deleteSelected() }
        current = WeakReference(this)
        refresh()
    }

    fun refresh() {
        renderItems(repository.items())
    }

    fun renderItems(savedItems: List<OfflineItem>) {
        val started = SystemClock.elapsedRealtime()
        lastItems = savedItems
        val scroll = findViewById<ScrollView>(R.id.downloads_scroll)
        val keep = scroll.scrollY
        val list = findViewById<LinearLayout>(R.id.downloads_list)
        list.removeAllViews()
        bound.clear()
        val shown = (if (samples) savedItems + sampleItems() else savedItems)
            .sortedBy { DownloadButtonModel.listRank(factsOf(it)) }
        if (editing && shown.isEmpty()) {
            editing = false
            Diag.i("ui", "edit leave (nothing left to edit)")
        }
        shownIds = shown.map { it.id }
        selection.retainOnly(shownIds)
        for (item in shown) list.addView(bindRow(list, item))
        if (!editing) list.addView(footer(list, shown.isEmpty()))
        updateEditUi(shown.isNotEmpty())
        rowCount = shown.size
        renderedIds = savedItems.map { it.id }.toSet()
        if (renderedIds != prunedFor) {
            prunedFor = renderedIds
            ThumbnailStore.prune(context, renderedIds)
        }
        scroll.post { scroll.scrollTo(0, keep) }
        val active = shown.count { DownloadButtonModel.listRank(factsOf(it)) == 0 }
        Diag.i("ui", "rows n=${shown.size} active=$active samples=$samples edit=$editing ms=${SystemClock.elapsedRealtime() - started}")
    }

    fun updateProgress(progress: Map<String, DownloadProgress>) {
        for (entry in bound.values) updateItemProgress(entry, progress[entry.item.id])
    }

    private fun bindRow(list: LinearLayout, item: OfflineItem): View {
        val row = LayoutInflater.from(context).inflate(R.layout.downloads_row, list, false)
        val state = DownloadButtonModel.rowState(factsOf(item))
        row.findViewById<TextView>(R.id.downloads_row_title).text = item.title
        val meta = row.findViewById<TextView>(R.id.downloads_row_meta)
        val error = row.findViewById<TextView>(R.id.downloads_row_error)
        when (state) {
            DownloadButtonState.DOWNLOADED -> {
                meta.text = "${item.actualResolution ?: item.formatLabel} · " +
                    (item.actualSizeMb ?: context.getString(R.string.library_size_unavailable))
            }
            DownloadButtonState.FAILED -> {
                meta.text = context.getString(R.string.library_status_failed)
                item.errorReason?.let { reason ->
                    error.text = reason
                    error.visibility = View.VISIBLE
                }
            }
            else -> Unit
        }
        bindThumb(row, item, state)
        val status = DownloadButtonView(context, true).apply {
            contentDescription = context.getString(statusDescription(state))
            setOnClickListener { openMenu(item, state) }
            setState(state, null)
        }
        val statusSlot = row.findViewById<FrameLayout>(R.id.downloads_status_slot)
        statusSlot.addView(status, FrameLayout.LayoutParams(dp(44), dp(44), Gravity.CENTER))
        val mark: SelectMarkView? = if (editing) SelectMarkView(context).apply { checked = selection.contains(item.id) } else null
        if (mark != null) {
            val selectSlot = row.findViewById<FrameLayout>(R.id.downloads_select_slot)
            selectSlot.addView(mark, FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER))
            selectSlot.visibility = View.VISIBLE
            statusSlot.visibility = View.GONE
            row.contentDescription = item.title
            describeSelection(row, selection.contains(item.id))
        } else if (state == DownloadButtonState.DOWNLOADED) {
            row.contentDescription = context.getString(R.string.downloads_row_play, item.title)
        }
        row.setOnClickListener {
            when {
                editing -> toggle(item)
                state == DownloadButtonState.DOWNLOADED && !isSample(item) -> onPlay(item)
                else -> openMenu(item, state)
            }
        }
        val entry = Bound(item, row, meta, status, mark)
        bound[item.id] = entry
        updateItemProgress(entry, repository.downloadProgress.value[item.id])
        return row
    }

    private fun bindThumb(row: View, item: OfflineItem, state: DownloadButtonState) {
        val image = row.findViewById<ImageView>(R.id.downloads_thumb)
        val tileIcon = row.findViewById<ImageView>(R.id.downloads_tile_icon)
        val play = row.findViewById<ImageView>(R.id.downloads_play)
        val finished = state == DownloadButtonState.DOWNLOADED
        if (item.isAudioOnly) {
            tileIcon.setImageResource(R.drawable.ic_dl_music)
            tileIcon.imageTintList = ColorStateList.valueOf(ContextCompat.getColor(context, R.color.dl_icon))
            tileIcon.visibility = View.VISIBLE
            return
        }
        play.visibility = if (finished) View.VISIBLE else View.GONE
        if (finished && !isSample(item)) {
            val bitmap = ThumbnailStore.cached(item.id)
            if (bitmap != null) {
                image.setImageBitmap(bitmap)
            } else {
                ThumbnailStore.request(context, repository.fileFor(item), item.id)
            }
        }
    }

    private fun updateItemProgress(entry: Bound, progress: DownloadProgress?) {
        val item = entry.item
        val state = DownloadButtonModel.rowState(factsOf(item))
        if (state != DownloadButtonState.DOWNLOADING && state != DownloadButtonState.PAUSED) return
        val shown = progress ?: fallbackProgress(item)
        entry.meta.text = when (item.status) {
            "PAUSED" -> "${context.getString(R.string.download_paused)} · ${shown.summary()}"
            "QUEUED" -> context.getString(R.string.download_queued)
            else -> shown.summary()
        }
        entry.status.setState(state, shown.percent)
    }

    private fun fallbackProgress(item: OfflineItem): DownloadProgress =
        if (item.status == "PAUSED" || isSample(item)) {
            DownloadProgress(item.progressPercent, item.downloadedBytes, item.totalBytes)
        } else {
            DownloadProgress.starting()
        }

    private fun footer(list: LinearLayout, empty: Boolean): View {
        val view = LayoutInflater.from(context).inflate(R.layout.downloads_footer, list, false)
        val visibility = if (empty) View.VISIBLE else View.GONE
        view.findViewById<View>(R.id.downloads_empty_title).visibility = visibility
        view.findViewById<View>(R.id.downloads_empty_message).visibility = visibility
        view.findViewById<View>(R.id.downloads_find_more).setOnClickListener { onBack() }
        return view
    }

    private fun openMenu(item: OfflineItem, state: DownloadButtonState) {
        if (isSample(item)) {
            Diag.i("ui", "sample row tapped (${item.id}); nothing to open")
            return
        }
        onItemMenu(item, state)
    }

    // ---- edit mode -------------------------------------------------------------------------------------------------

    /** Turns edit mode on or off. Leaving it forgets the ticks. */
    fun setEditMode(on: Boolean) {
        if (editing == on) return
        editing = on
        selection.clear()
        Diag.i("ui", "edit ${if (on) "enter" else "leave"}")
        renderItems(lastItems)
    }

    private fun toggle(item: OfflineItem) {
        val ticked = selection.toggle(item.id)
        bound[item.id]?.let { entry ->
            entry.mark?.checked = ticked
            describeSelection(entry.row, ticked)
        }
        updateEditUi(shownIds.isNotEmpty())
        Diag.i("ui", "edit selected=${selection.size} of ${shownIds.size}")
    }

    private fun toggleSelectAll() {
        if (selection.allSelected(shownIds)) selection.clear() else selection.selectAll(shownIds)
        for (entry in bound.values) {
            val on = selection.contains(entry.item.id)
            entry.mark?.checked = on
            describeSelection(entry.row, on)
        }
        updateEditUi(shownIds.isNotEmpty())
        Diag.i("ui", "edit selected=${selection.size} of ${shownIds.size}")
    }

    /** Hands the ticked library items (never the sample rows) to the screen's owner, which asks before deleting. */
    private fun deleteSelected() {
        val chosen = lastItems.filter { selection.contains(it.id) }
        if (chosen.isEmpty()) {
            Diag.i("ui", "edit delete: only sample rows are ticked, nothing to delete")
            return
        }
        onDeleteSelected(chosen) { setEditMode(false) }
    }

    private fun updateEditUi(hasRows: Boolean) {
        findViewById<View>(R.id.downloads_edit).visibility = if (!editing && hasRows) View.VISIBLE else View.GONE
        findViewById<View>(R.id.downloads_done).visibility = if (editing) View.VISIBLE else View.GONE
        val selectAll = findViewById<TextView>(R.id.downloads_select_all)
        selectAll.visibility = if (editing) View.VISIBLE else View.GONE
        selectAll.text = context.getString(if (selection.allSelected(shownIds)) R.string.downloads_select_none else R.string.downloads_select_all)
        findViewById<TextView>(R.id.downloads_title).text =
            context.getString(if (editing) R.string.downloads_edit_title else R.string.downloads_title)
        findViewById<View>(R.id.downloads_edit_bar).visibility = if (editing) View.VISIBLE else View.GONE
        val delete = findViewById<TextView>(R.id.downloads_delete)
        val count = selection.size
        delete.text = context.getString(R.string.downloads_delete_count, count)
        delete.isEnabled = count > 0
        delete.alpha = if (count > 0) 1f else 0.4f
        selectedCount = count
        barCount = Regex("\\d+").find(delete.text)?.value?.toIntOrNull() ?: -1
    }

    private fun describeSelection(row: View, on: Boolean) {
        val spoken = if (on) R.string.quality_option_selected else R.string.quality_option_not_selected
        ViewCompat.setStateDescription(row, context.getString(spoken))
    }

    private fun statusDescription(state: DownloadButtonState): Int = when (state) {
        DownloadButtonState.DOWNLOADING -> R.string.download_button_downloading
        DownloadButtonState.PAUSED -> R.string.download_button_paused
        DownloadButtonState.DOWNLOADED -> R.string.download_button_done
        else -> R.string.downloads_status_failed
    }

    private fun factsOf(item: OfflineItem) = DownloadFacts(item.id, item.status, item.isCompleted, item.progressPercent)

    private fun isSample(item: OfflineItem) = item.id.startsWith(SAMPLE_PREFIX)

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    // ---- debug -----------------------------------------------------------------------------------------------------

    /** Debug tool: shows or hides five made-up rows (never written to the library) to check long titles and every look. */
    fun setSamples(on: Boolean) {
        post {
            samples = on
            renderItems(lastItems)
        }
    }

    /** Debug tool: sample rows on and edit mode on, to check the tick marks, Select all and the Delete bar. */
    fun enterEditWithSamples() {
        post {
            samples = true
            if (!editing) {
                editing = true
                selection.clear()
                Diag.i("ui", "edit enter (with sample rows)")
            }
            renderItems(lastItems)
        }
    }

    fun samplesOn(): Boolean = samples

    fun rerenderSoon() {
        removeCallbacks(rerender)
        postDelayed(rerender, 150L)
    }

    fun debugState(): DebugState = DebugState(
        rowCount,
        samples,
        renderedIds,
        repository.itemsFlow.value.map { it.id }.toSet(),
        editing,
        selectedCount,
        barCount
    )

    private fun sampleItems(): List<OfflineItem> = listOf(
        sample("1", "A very long video title that keeps going past three lines so the end of it has to be cut off with an ellipsis here", false, true, "COMPLETED"),
        sample("2", "Audio only sample", true, true, "COMPLETED"),
        sample("3", "Downloading sample", false, false, "DOWNLOADING", 42),
        sample("4", "Paused sample", false, false, "PAUSED", 70),
        sample("5", "Failed sample", false, false, "FAILED").apply { errorReason = "Sample failure: the connection was closed." }
    )

    private fun sample(n: String, title: String, audio: Boolean, done: Boolean, status: String, percent: Int? = null) = OfflineItem(
        id = SAMPLE_PREFIX + n,
        title = title,
        channel = "",
        sourceUrl = "",
        formatLabel = if (audio) "Audio (M4A)" else "720p HD (MP4)",
        presetName = if (audio) QualityPreset.AUDIO.name else QualityPreset.HD_720.name,
        fileName = "sample-$n",
        isAudioOnly = audio,
        isCompleted = done,
        status = status,
        actualResolution = if (audio) null else "1280 x 720",
        actualSizeMb = if (done) "43.0 MB" else null,
        progressPercent = percent,
        downloadedBytes = percent?.let { it * 1024L * 1024L },
        totalBytes = percent?.let { 100L * 1024L * 1024L }
    )

    // ---- window and lifecycle --------------------------------------------------------------------------------------

    private fun hostWindow(): Window? = (context as? Activity)?.window

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        ThumbnailStore.listener = { rerenderSoon() }
        if (visibility == VISIBLE) frames.start(hostWindow())
    }

    override fun onDetachedFromWindow() {
        frames.stop()
        ThumbnailStore.listener = null
        removeCallbacks(rerender)
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (changedView !== this) return
        if (visibility == VISIBLE) frames.start(hostWindow()) else frames.stop()
    }

    companion object {
        const val SAMPLE_PREFIX = "sample-"

        /** The Downloads screen, for the debug checks and tools. */
        @Volatile
        var current: WeakReference<OfflineLibraryView>? = null
    }
}
