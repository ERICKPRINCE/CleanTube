package com.example.cleantube.diag

import kotlin.math.pow

/** WCAG 2 contrast maths on ARGB colours. Plain Kotlin, so it is unit-tested without Android. */
object Contrast {
    /** Relative luminance of a colour, 0.0 (black) to 1.0 (white). The alpha channel is ignored. */
    fun luminance(argb: Int): Double {
        val red = channel((argb shr 16) and 0xFF)
        val green = channel((argb shr 8) and 0xFF)
        val blue = channel(argb and 0xFF)
        return 0.2126 * red + 0.7152 * green + 0.0722 * blue
    }

    /** Contrast ratio of two colours, 1.0 (none) to 21.0 (black on white). The order of the two does not matter. */
    fun ratio(first: Int, second: Int): Double {
        val a = luminance(first)
        val b = luminance(second)
        val lighter = maxOf(a, b)
        val darker = minOf(a, b)
        return (lighter + 0.05) / (darker + 0.05)
    }

    private fun channel(value: Int): Double {
        val c = value / 255.0
        return if (c <= 0.03928) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
    }
}
