package com.example.cleantube

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewOutlineProvider
import androidx.core.content.ContextCompat

/**
 * The round Download button that floats over video pages: a dark disc with a ring and a glyph that follow [DownloadButtonState].
 * An arrow (Download), a progress ring with a stop square (Downloading), the ring with a play triangle (Paused),
 * a phone with a check (Downloaded) and an exclamation mark (Failed). Everything is drawn here; there are no image files.
 * With [bare] it is the status icon on a Downloads row: no disc and no outer ring, glyph colours that follow the theme.
 */
class DownloadButtonView(context: Context, private val bare: Boolean = false) : View(context) {
    private val density = context.resources.displayMetrics.density
    private var state = DownloadButtonState.DOWNLOAD
    private var percent: Int? = null

    private val ringColor = ContextCompat.getColor(context, if (bare) R.color.dl_icon else R.color.dl_fab_ring)
    private val glyphColor = ContextCompat.getColor(context, if (bare) R.color.dl_icon else R.color.dl_fab_glyph)
    private val trackColor = ContextCompat.getColor(context, if (bare) R.color.dl_track else R.color.dl_fab_track)
    private val progressColor = ContextCompat.getColor(context, if (bare) R.color.dl_accent else R.color.dl_fab_progress)
    private val errorColor = ContextCompat.getColor(context, if (bare) R.color.dl_error else R.color.dl_fab_error)

    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val solid = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val box = RectF()
    private val path = Path()

    init {
        if (!bare) {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(ContextCompat.getColor(context, R.color.dl_fab_surface))
            }
            outlineProvider = ViewOutlineProvider.BACKGROUND
            elevation = 6f * density
        }
        isClickable = true
        isFocusable = true
    }

    fun setState(newState: DownloadButtonState, newPercent: Int?) {
        if (newState == state && newPercent == percent) return
        state = newState
        percent = newPercent
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val unit = 26f * density / 24f
        when (state) {
            DownloadButtonState.DOWNLOAD -> {
                drawRing(canvas, cx, cy, ringColor)
                inGlyphSpace(canvas, cx, cy, unit) { drawArrow(it) }
            }
            DownloadButtonState.DOWNLOADING -> {
                drawProgress(canvas, cx, cy)
                inGlyphSpace(canvas, cx, cy, unit) { drawStop(it) }
            }
            DownloadButtonState.PAUSED -> {
                drawProgress(canvas, cx, cy)
                inGlyphSpace(canvas, cx, cy, unit) { drawPlay(it) }
            }
            DownloadButtonState.DOWNLOADED -> {
                drawRing(canvas, cx, cy, ringColor)
                inGlyphSpace(canvas, cx, cy, unit) { drawPhoneCheck(it) }
            }
            DownloadButtonState.FAILED -> {
                drawRing(canvas, cx, cy, errorColor)
                inGlyphSpace(canvas, cx, cy, unit) { drawExclamation(it) }
            }
        }
    }

    /** Runs [block] with the canvas set up so that glyphs can be drawn in a 24 by 24 box centred on the button. */
    private fun inGlyphSpace(canvas: Canvas, cx: Float, cy: Float, unit: Float, block: (Canvas) -> Unit) {
        canvas.save()
        canvas.translate(cx - 12f * unit, cy - 12f * unit)
        canvas.scale(unit, unit)
        block(canvas)
        canvas.restore()
    }

    private fun drawRing(canvas: Canvas, cx: Float, cy: Float, color: Int) {
        if (bare) return
        stroke.strokeWidth = 1.5f * density
        stroke.color = color
        canvas.drawCircle(cx, cy, width / 2f - 3f * density, stroke)
    }

    private fun drawProgress(canvas: Canvas, cx: Float, cy: Float) {
        val radius = width / 2f - 4f * density
        box.set(cx - radius, cy - radius, cx + radius, cy + radius)
        stroke.strokeWidth = 3f * density
        stroke.color = trackColor
        canvas.drawOval(box, stroke)
        stroke.color = progressColor
        val sweep = 360f * (percent ?: 4).coerceIn(4, 100) / 100f
        canvas.drawArc(box, -90f, sweep, false, stroke)
    }

    private fun drawArrow(canvas: Canvas) {
        stroke.strokeWidth = 2f
        stroke.color = glyphColor
        path.reset()
        path.moveTo(12f, 5f)
        path.lineTo(12f, 15f)
        path.moveTo(8f, 11f)
        path.lineTo(12f, 15f)
        path.lineTo(16f, 11f)
        path.moveTo(6f, 19f)
        path.lineTo(18f, 19f)
        canvas.drawPath(path, stroke)
    }

    private fun drawStop(canvas: Canvas) {
        solid.color = glyphColor
        canvas.drawRoundRect(6f, 6f, 18f, 18f, 2f, 2f, solid)
    }

    private fun drawPlay(canvas: Canvas) {
        solid.color = glyphColor
        path.reset()
        path.moveTo(9f, 6f)
        path.lineTo(18f, 12f)
        path.lineTo(9f, 18f)
        path.close()
        canvas.drawPath(path, solid)
    }

    private fun drawPhoneCheck(canvas: Canvas) {
        stroke.strokeWidth = 2f
        stroke.color = glyphColor
        canvas.drawRoundRect(6f, 2.5f, 18f, 21.5f, 2.5f, 2.5f, stroke)
        path.reset()
        path.moveTo(9.5f, 12f)
        path.lineTo(11.5f, 14f)
        path.lineTo(15f, 10f)
        canvas.drawPath(path, stroke)
    }

    private fun drawExclamation(canvas: Canvas) {
        stroke.strokeWidth = 2.5f
        stroke.color = errorColor
        path.reset()
        path.moveTo(12f, 7f)
        path.lineTo(12f, 13f)
        canvas.drawPath(path, stroke)
        solid.color = errorColor
        canvas.drawCircle(12f, 17f, 1.4f, solid)
    }
}
