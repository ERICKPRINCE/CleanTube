package com.example.cleantube.diag

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Typeface
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.example.cleantube.EngineChannel
import com.example.cleantube.EngineRules
import com.example.cleantube.EngineUpdater
import com.example.cleantube.R
import java.util.concurrent.Executors

/** One background thread for everything the Diagnostics screen does that is slow; it starts on first use. */
private val diagWorker = Executors.newSingleThreadExecutor { runnable ->
    Thread(runnable, "diag-ui-work").apply { isDaemon = true }
}

/**
 * The Diagnostics screen behind the Logs button. It is built in code (no layout file) and does all slow work, reading files,
 * running checks, building the report, on one background thread, so the main thread only draws.
 *
 *  - Share report / Save to Downloads: the whole report as one text file (see [DiagReport]).
 *  - Add a note: a sentence from you, stored in the report and in the event log at the moment you wrote it.
 *  - Run checks: the read-only probes, shown here and written to the event log.
 *  - Update yt-dlp: asks which build and then asks again before it downloads anything (see EngineUpdater). The line under the
 *    summary shows which yt-dlp build is installed.
 *  - Debug tools (debug build only): crash, freeze and flood tests that prove the diagnostics work.
 *  - The text area shows the newest events first; Copy text copies whatever it shows.
 */
object DiagnosticsDialog {
    fun show(activity: Activity) {
        try {
            Screen(activity).open()
        } catch (t: Throwable) {
            Diag.e("diag", "could not open the diagnostics screen", t)
            Toast.makeText(activity, "Diagnostics could not open: ${t.javaClass.simpleName}", Toast.LENGTH_LONG).show()
        }
    }

    private class Screen(private val activity: Activity) {
        private val app: Context = activity.applicationContext
        private val builder = AlertDialog.Builder(activity)
        private val ctx: Context = builder.context
        private val scroll = ScrollView(ctx)
        private val summary = TextView(ctx)
        private val engineLine = TextView(ctx)
        private val output = TextView(ctx)
        private val buttons = ArrayList<Button>()
        private var shownText = ""
        private var waitingForUpdate = false

        fun open() {
            val column = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(20), dp(4), dp(20), dp(8))
            }
            summary.textSize = 12f
            summary.alpha = 0.75f
            summary.text = ctx.getString(R.string.diag_working)
            column.addView(summary, wide())
            engineLine.textSize = 12f
            engineLine.alpha = 0.75f
            engineLine.text = ctx.getString(R.string.diag_engine_reading)
            engineLine.setPadding(0, dp(2), 0, dp(4))
            column.addView(engineLine, wide())

            val rows = ArrayList<LinearLayout>()
            fun addButton(label: Int, action: () -> Unit) {
                val last = rows.lastOrNull()
                val row = if (last == null || last.childCount >= 2) {
                    val created = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
                    rows.add(created)
                    column.addView(created, wide())
                    created
                } else {
                    last
                }
                val button = Button(ctx).apply {
                    text = ctx.getString(label)
                    isAllCaps = false
                    setOnClickListener { action() }
                }
                buttons.add(button)
                val params = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                params.setMargins(dp(2), 0, dp(2), 0)
                row.addView(button, params)
            }
            addButton(R.string.diag_share) { share() }
            addButton(R.string.diag_save) { save() }
            addButton(R.string.diag_note) { addNote() }
            addButton(R.string.diag_checks) { runChecks() }
            addButton(R.string.diag_update_engine) { chooseEngineChannel() }
            addButton(R.string.diag_copy) { copy() }
            if (DiagRuntime.debuggable) addButton(R.string.diag_tools) { chooseTool() }

            val hint = TextView(ctx)
            hint.textSize = 12f
            hint.alpha = 0.75f
            val releaseNote = if (DiagRuntime.debuggable) "" else "\n" + ctx.getString(R.string.diag_release_hint)
            hint.text = ctx.getString(R.string.diag_hint_recent) + releaseNote
            hint.setPadding(0, dp(10), 0, 0)
            column.addView(hint, wide())

            output.typeface = Typeface.MONOSPACE
            output.textSize = 11f
            output.setTextIsSelectable(true)
            output.setPadding(0, dp(8), 0, 0)
            column.addView(output, wide())

            scroll.addView(column, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            val title = ctx.getString(R.string.diag_title, DiagInfo.versionName(app))
            val dialog = builder.setTitle(title).setView(scroll).setPositiveButton(R.string.diag_close, null).create()
            dialog.show()
            refresh()
        }

        // ---- actions -------------------------------------------------------------------------------------------

        private fun refresh() {
            background("refresh") {
                val stats = Diag.stats()
                val log = if (stats == null) "event log not running" else "event log ${Sizes.human(stats.bytesOnDisk)}"
                val line = ctx.getString(
                    R.string.diag_summary,
                    log,
                    DiagRuntime.crashStore.count(),
                    DiagRuntime.notes.count(),
                    DiagInfo.duration(ProcessInfo.uptimeMs())
                )
                val engine = EngineUpdater.statusText(app)
                val recent = Diag.recent(60)
                val text = if (recent.isEmpty()) ctx.getString(R.string.diag_no_events) else recent.asReversed().joinToString("\n").take(20_000)
                onUi {
                    summary.text = line
                    engineLine.text = engine
                    showText(text)
                }
            }
        }

        private fun refreshEngineLine() {
            background("engine line") {
                val engine = EngineUpdater.statusText(app)
                onUi { engineLine.text = engine }
            }
        }

        private fun share() {
            setBusy(true)
            showText(ctx.getString(R.string.diag_building))
            background("share report") {
                val text = DiagReport.build(app)
                val uri = DiagnosticsExport.prepareShare(app, text)
                Diag.i("diag", "report built for sharing: ${text.length} characters")
                onUi {
                    setBusy(false)
                    try {
                        DiagnosticsExport.launchShare(activity, uri, ctx.getString(R.string.diag_share_title))
                        showText("")
                    } catch (t: Throwable) {
                        Diag.e("diag", "could not open the share sheet", t)
                        showText(ctx.getString(R.string.diag_open_failed))
                    }
                }
            }
        }

        private fun save() {
            setBusy(true)
            showText(ctx.getString(R.string.diag_building))
            background("save report") {
                val text = DiagReport.build(app)
                val where = DiagnosticsExport.saveToDownloads(app, text)
                Diag.i("diag", "report saved to $where (${text.length} characters)")
                onUi {
                    setBusy(false)
                    showText(ctx.getString(R.string.diag_saved, where))
                }
            }
        }

        private fun addNote() {
            val noteBuilder = AlertDialog.Builder(activity)
            val noteCtx = noteBuilder.context
            val input = EditText(noteCtx).apply {
                hint = noteCtx.getString(R.string.diag_note_hint)
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                minLines = 3
                gravity = Gravity.TOP or Gravity.START
            }
            val holder = FrameLayout(noteCtx)
            holder.setPadding(dp(20), dp(8), dp(20), 0)
            holder.addView(input, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            val noteDialog = noteBuilder
                .setTitle(R.string.diag_note)
                .setView(holder)
                .setPositiveButton(R.string.diag_note_save) { _, _ ->
                    val text = input.text.toString().trim()
                    if (text.isNotEmpty()) {
                        background("add note") {
                            DiagRuntime.notes.add(System.currentTimeMillis(), text)
                            Diag.note(text)
                            onUi {
                                Toast.makeText(activity, R.string.diag_note_added, Toast.LENGTH_SHORT).show()
                                refresh()
                            }
                        }
                    }
                }
                .setNegativeButton(R.string.diag_cancel, null)
                .create()
            noteDialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
            noteDialog.show()
            input.requestFocus()
        }

        private fun runChecks() {
            setBusy(true)
            showText(ctx.getString(R.string.diag_working))
            background("run checks") {
                val results = CheckRunner.runAll(DiagRegistry.checks(), 4000)
                for ((check, result) in results) {
                    val level = when (result.status) {
                        CheckStatus.OK, CheckStatus.SKIPPED -> Level.INFO
                        CheckStatus.WARN -> Level.WARN
                        CheckStatus.FAIL -> Level.ERROR
                    }
                    Diag.log(level, "check", "${check.id}: ${result.status.name} ${result.detail}")
                }
                val text = CheckRunner.format(results)
                onUi {
                    setBusy(false)
                    showText(text)
                }
            }
        }

        private fun chooseTool() {
            val tools = DiagRegistry.tools()
            if (tools.isEmpty()) {
                showText(ctx.getString(R.string.diag_no_tools))
                return
            }
            val labels = tools.map { it.title }.toTypedArray()
            AlertDialog.Builder(activity)
                .setTitle(R.string.diag_tools)
                .setItems(labels) { _, which -> confirmTool(tools[which]) }
                .setNegativeButton(R.string.diag_cancel, null)
                .show()
        }

        private fun confirmTool(tool: DiagTool) {
            AlertDialog.Builder(activity)
                .setTitle(tool.title)
                .setMessage(tool.hint)
                .setPositiveButton(R.string.diag_run) { _, _ -> runTool(tool) }
                .setNegativeButton(R.string.diag_cancel, null)
                .show()
        }

        private fun runTool(tool: DiagTool) {
            setBusy(true)
            showText(ctx.getString(R.string.diag_working))
            background("tool ${tool.id}") {
                Diag.w("tool", "running debug tool ${tool.id}")
                val message = tool.run()
                onUi {
                    setBusy(false)
                    showText(message)
                }
            }
        }

        private fun chooseEngineChannel() {
            val channels = EngineChannel.values()
            val labels = channels.map { "${it.title}: ${it.blurb}" }.toTypedArray()
            AlertDialog.Builder(activity)
                .setTitle(R.string.diag_update_title)
                .setItems(labels) { _, which -> confirmEngineUpdate(channels[which]) }
                .setNegativeButton(R.string.diag_cancel, null)
                .show()
        }

        /** The second question, with the installed build in it. The build is read from a file, so this is not done on the main thread. */
        private fun confirmEngineUpdate(channel: EngineChannel) {
            background("update question") {
                val installed = EngineUpdater.installedVersion(app)
                val mobile = try {
                    DiagInfo.networkState(app).let { it.connected && it.metered }
                } catch (_: Throwable) {
                    false
                }
                val message = EngineRules.confirmText(installed, channel, mobile)
                onUi {
                    AlertDialog.Builder(activity)
                        .setTitle(ctx.getString(R.string.diag_update_confirm_title, channel.title))
                        .setMessage(message)
                        .setPositiveButton(R.string.diag_update_go) { _, _ -> runEngineUpdate(channel) }
                        .setNegativeButton(R.string.diag_cancel, null)
                        .show()
                }
            }
        }

        private fun runEngineUpdate(channel: EngineChannel) {
            setBusy(true)
            waitingForUpdate = true
            showText(ctx.getString(R.string.diag_update_working, channel.title))
            // the library's call to GitHub has no time limit, so this screen gives up waiting after a while; the update goes on
            scroll.postDelayed({
                if (waitingForUpdate) {
                    waitingForUpdate = false
                    setBusy(false)
                    showText(ctx.getString(R.string.diag_update_slow))
                }
            }, 90_000)
            EngineUpdater.start(app, channel) { outcome ->
                onUi {
                    waitingForUpdate = false
                    setBusy(false)
                    showText(outcome.text)
                }
                refreshEngineLine()
            }
        }

        private fun copy() {
            val text = shownText
            if (text.isBlank()) return
            val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("CleanTube diagnostics", text))
            Toast.makeText(activity, R.string.diag_copied, Toast.LENGTH_SHORT).show()
        }

        // ---- helpers -------------------------------------------------------------------------------------------

        private fun showText(text: String) {
            shownText = text
            output.text = text
            scroll.post { scroll.scrollTo(0, 0) }
        }

        private fun setBusy(busy: Boolean) {
            for (button in buttons) button.isEnabled = !busy
        }

        /** Runs [work] on the background thread; an exception is logged and shown instead of crashing the app. */
        private fun background(name: String, work: () -> Unit) {
            diagWorker.execute {
                try {
                    work()
                } catch (t: Throwable) {
                    Diag.e("diag", "$name failed", t)
                    onUi {
                        setBusy(false)
                        showText(ctx.getString(R.string.diag_failed, "${t.javaClass.simpleName}: ${t.message}"))
                    }
                }
            }
        }

        private fun onUi(block: () -> Unit) {
            activity.runOnUiThread {
                if (!activity.isFinishing && !activity.isDestroyed) {
                    try {
                        block()
                    } catch (t: Throwable) {
                        Diag.e("diag", "screen update failed", t)
                    }
                }
            }
        }

        private fun wide() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)

        private fun dp(value: Int): Int =
            TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), ctx.resources.displayMetrics).toInt()
    }
}
