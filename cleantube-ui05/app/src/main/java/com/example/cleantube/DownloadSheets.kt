package com.example.cleantube

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

/** The bottom sheets of the download function: the quality sheet, the menu for each button state, and a small confirmation. */
object DownloadSheets {
    class MenuEntry(val label: String, val iconRes: Int, val danger: Boolean, val onChoose: () -> Unit)

    private class Choice(val preset: QualityPreset, val mark: RadioMark, val row: View)

    /** One row for each preset and a Download button. [onChoose] gets the preset that was selected when Download was tapped. */
    fun showQuality(activity: Activity, presets: List<QualityPreset>, onChoose: (QualityPreset) -> Unit) {
        if (presets.isEmpty()) return
        var selected = if (QualityPreset.HD_720 in presets) QualityPreset.HD_720 else presets.first()
        val choices = ArrayList<Choice>()
        fun refreshMarks() {
            for (choice in choices) {
                val on = choice.preset == selected
                choice.mark.on = on
                val spoken = if (on) R.string.quality_option_selected else R.string.quality_option_not_selected
                ViewCompat.setStateDescription(choice.row, activity.getString(spoken))
            }
        }
        val content = column(activity)
        content.addView(handle(activity))
        content.addView(heading(activity, activity.getString(R.string.quality_sheet_title), 18f, 1))
        for (preset in presets) {
            val mark = RadioMark(activity)
            val row = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(activity, 56)
                isClickable = true
                addView(mark, LinearLayout.LayoutParams(dp(activity, 22), dp(activity, 22)))
                addView(
                    label(activity, preset.label, 15f, R.color.library_text, true),
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(activity, 14) }
                )
            }
            ripple(activity, row)
            choices.add(Choice(preset, mark, row))
            row.setOnClickListener {
                selected = preset
                refreshMarks()
            }
            content.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        refreshMarks()
        val dialog = sheetDialog(activity, content)
        val go = label(activity, activity.getString(R.string.quality_sheet_download), 16f, R.color.library_background, true).apply {
            gravity = Gravity.CENTER
            isClickable = true
            background = GradientDrawable().apply {
                cornerRadius = dp(activity, 12).toFloat()
                setColor(ContextCompat.getColor(activity, R.color.library_text))
            }
            setOnClickListener {
                dialog.dismiss()
                onChoose(selected)
            }
        }
        content.addView(
            go,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 52)).apply { topMargin = dp(activity, 12) }
        )
        dialog.show()
    }

    /** A title and one row for each entry. Tapping a row closes the sheet and runs the entry. */
    fun showMenu(activity: Activity, title: String, entries: List<MenuEntry>) {
        val content = column(activity)
        content.addView(handle(activity))
        content.addView(heading(activity, title, 16f, 2))
        var shown: Dialog? = null
        for (entry in entries) {
            val tint = ContextCompat.getColor(activity, if (entry.danger) R.color.library_error else R.color.library_text)
            val row = TextView(activity).apply {
                text = entry.label
                textSize = 16f
                setTextColor(tint)
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(activity, 52)
                setCompoundDrawablesRelativeWithIntrinsicBounds(ContextCompat.getDrawable(activity, entry.iconRes), null, null, null)
                compoundDrawablePadding = dp(activity, 16)
                compoundDrawableTintList = ColorStateList.valueOf(tint)
                isClickable = true
                setOnClickListener {
                    shown?.dismiss()
                    entry.onChoose()
                }
            }
            ripple(activity, row)
            content.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        val created = sheetDialog(activity, content)
        shown = created
        created.show()
    }

    fun confirm(activity: Activity, title: String, message: String, yes: String, keep: String, onKeep: () -> Unit = {}, onYes: () -> Unit) {
        AlertDialog.Builder(activity)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton(yes) { _, _ -> onYes() }
            .setNegativeButton(keep) { _, _ -> onKeep() }
            .setOnCancelListener { onKeep() }
            .show()
    }

    // ---- building blocks -------------------------------------------------------------------------------------------

    private fun sheetDialog(activity: Activity, content: View): Dialog {
        val dialog = Dialog(activity)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setContentView(content)
        dialog.window?.let { window ->
            window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            window.setGravity(Gravity.BOTTOM)
            window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            window.setWindowAnimations(android.R.style.Animation_InputMethod)
        }
        return dialog
    }

    private fun column(activity: Activity): LinearLayout = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(activity, 20), dp(activity, 10), dp(activity, 20), dp(activity, 16) + bottomInset(activity))
        val radius = dp(activity, 20).toFloat()
        background = GradientDrawable().apply {
            setColor(ContextCompat.getColor(activity, R.color.library_surface))
            cornerRadii = floatArrayOf(radius, radius, radius, radius, 0f, 0f, 0f, 0f)
        }
    }

    private fun handle(activity: Activity): View = View(activity).apply {
        background = GradientDrawable().apply {
            cornerRadius = dp(activity, 2).toFloat()
            setColor(ContextCompat.getColor(activity, R.color.library_divider))
        }
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        layoutParams = LinearLayout.LayoutParams(dp(activity, 36), dp(activity, 4)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            bottomMargin = dp(activity, 12)
        }
    }

    private fun heading(activity: Activity, text: String, size: Float, lines: Int): TextView =
        label(activity, text, size, R.color.library_text, true).apply {
            maxLines = lines
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, 0, 0, dp(activity, 8))
        }

    private fun label(activity: Activity, text: String, size: Float, colorRes: Int, bold: Boolean): TextView = TextView(activity).apply {
        this.text = text
        textSize = size
        setTextColor(ContextCompat.getColor(activity, colorRes))
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }

    private fun ripple(activity: Activity, view: View) {
        val value = TypedValue()
        if (activity.theme.resolveAttribute(android.R.attr.selectableItemBackground, value, true)) {
            view.setBackgroundResource(value.resourceId)
        }
    }

    private fun dp(activity: Activity, value: Int): Int = (value * activity.resources.displayMetrics.density).toInt()

    /** Extra room at the bottom so the sheet is not covered by the system navigation bar. */
    private fun bottomInset(activity: Activity): Int {
        val insets = ViewCompat.getRootWindowInsets(activity.window.decorView)
        return insets?.getInsets(WindowInsetsCompat.Type.systemBars())?.bottom ?: 0
    }

    /** A round radio mark: a ring, with a dot inside when it is on. */
    private class RadioMark(context: Context) : View(context) {
        private val density = context.resources.displayMetrics.density
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val accent = ContextCompat.getColor(context, R.color.library_accent)
        private val muted = ContextCompat.getColor(context, R.color.library_muted)

        var on: Boolean = false
            set(value) {
                field = value
                invalidate()
            }

        init {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }

        override fun onDraw(canvas: Canvas) {
            val cx = width / 2f
            val cy = height / 2f
            val radius = width / 2f - 2f * density
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 2f * density
            paint.color = if (on) accent else muted
            canvas.drawCircle(cx, cy, radius, paint)
            if (on) {
                paint.style = Paint.Style.FILL
                canvas.drawCircle(cx, cy, radius - 4f * density, paint)
            }
        }
    }
}
