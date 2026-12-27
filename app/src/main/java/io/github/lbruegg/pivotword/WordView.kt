package io.github.lbruegg.pivotword

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View

/** Zeichnet ein Wort so, dass sein Fixpunkt-Buchstabe immer an derselben Stelle steht. */
class WordView(context: Context) : View(context) {
    var word = ""
        set(value) { field = value; contentDescription = value; invalidate() }

    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onDraw(canvas: Canvas) {
        val x = width * 0.4f
        paint.color = ACCENT
        canvas.drawRect(x - density, 0f, x + density, 10 * density, paint)
        canvas.drawRect(x - density, height - 10 * density, x + density, height.toFloat(), paint)
        if (word.isEmpty()) return

        paint.textSize = 46 * density
        if (word.none { it.isLetterOrDigit() }) {
            // Emojis bestehen aus mehreren Zeichen und dürfen nicht am Fixpunkt zerteilt werden.
            paint.color = Color.WHITE
            canvas.drawText(word, x - paint.measureText(word) / 2, height / 2f - (paint.ascent() + paint.descent()) / 2, paint)
            return
        }
        val pivot = pivotIndex(word)
        val margin = 12 * density
        val left = paint.measureText(word, 0, pivot) + paint.measureText(word, pivot, pivot + 1) / 2
        val right = paint.measureText(word) - left
        val scale = minOf(1f, (x - margin) / left.coerceAtLeast(1f), (width - x - margin) / right.coerceAtLeast(1f))
        paint.textSize *= scale

        val pivotWidth = paint.measureText(word, pivot, pivot + 1)
        val start = x - pivotWidth / 2 - paint.measureText(word, 0, pivot)
        val y = height / 2f - (paint.ascent() + paint.descent()) / 2
        paint.color = Color.WHITE
        canvas.drawText(word, 0, pivot, start, y, paint)
        canvas.drawText(word, pivot + 1, word.length, x + pivotWidth / 2, y, paint)
        paint.color = ACCENT
        canvas.drawText(word, pivot, pivot + 1, x - pivotWidth / 2, y, paint)
    }

    companion object { val ACCENT = Color.rgb(255, 107, 94) }
}
