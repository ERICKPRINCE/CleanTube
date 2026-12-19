package com.example.cleantube

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.view.View
import androidx.core.content.ContextCompat

/** The round tick mark on a Downloads row in edit mode: a ring when it is off, a filled disc with a check when it is on. */
class SelectMarkView(context: Context) : View(context) {
    private val density = context.resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val accent = ContextCompat.getColor(context, R.color.dl_accent)
    private val ring = ContextCompat.getColor(context, R.color.dl_muted)

    var checked: Boolean = false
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
        if (checked) {
            paint.style = Paint.Style.FILL
            paint.color = accent
            canvas.drawCircle(cx, cy, width / 2f - 1f * density, paint)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 2f * density
            paint.strokeCap = Paint.Cap.ROUND
            paint.strokeJoin = Paint.Join.ROUND
            paint.color = Color.WHITE
            path.reset()
            path.moveTo(cx - width * 0.24f, cy + height * 0.02f)
            path.lineTo(cx - width * 0.06f, cy + height * 0.20f)
            path.lineTo(cx + width * 0.26f, cy - height * 0.16f)
            canvas.drawPath(path, paint)
        } else {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 2f * density
            paint.color = ring
            canvas.drawCircle(cx, cy, width / 2f - 2f * density, paint)
        }
    }
}
