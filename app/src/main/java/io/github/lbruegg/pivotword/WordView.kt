package io.github.lbruegg.pivotword

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.SystemClock
import android.view.View

/** Zeichnet ein Wort mit festem Fixpunkt oder einen ganzen Satz bzw. Satzteil über mehrere Zeilen. */
class WordView(context: Context) : View(context) {
    /** Wortmodus: ein Wort, dessen Fixpunkt-Buchstabe immer an derselben Stelle steht. */
    var word = ""
        set(value) {
            field = value
            if (value.isNotEmpty()) {
                cancelFade()
                sentence = ""
            }
            contentDescription = value
            invalidate()
        }

    /** Oración- und Frase-Modus: der Block, umbrochen und in der festen Textzone zentriert. */
    var sentence = ""
        set(value) {
            field = value
            if (value.isNotEmpty()) word = "" else cancelFade()
            contentDescription = value
            invalidate()
        }

    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var fontSizeStep = DEFAULT_FONT_SIZE_STEP
    private var previousText = ""
    private var fade = 1f
    private var fadeStart = 0L
    private var fadeDuration = 0L
    private val fadeStep = object : Runnable {
        override fun run() {
            if (fadeDuration <= 0L) {
                fade = 1f
                invalidate()
                return
            }
            val elapsed = SystemClock.uptimeMillis() - fadeStart
            fade = (elapsed.toFloat() / fadeDuration).coerceIn(0f, 1f)
            invalidate()
            if (fade < 1f) postOnAnimation(this)
        }
    }

    /** Wendet Schrift und Größe aus den Einstellungen an. */
    fun setReaderStyle(fontKey: String, sizeStep: Int) {
        fontSizeStep = clampFontSizeStep(sizeStep)
        paint.typeface = readerTypeface(context, fontKey)
        invalidate()
    }

    /** Zeigt einen Satz oder Satzteil; [fadeMs] blendet vom vorigen Block über, ohne Zeit zu kosten. */
    fun showSentence(text: String, fadeMs: Long) {
        val old = sentence
        if (fadeMs > 0 && old.isNotEmpty() && old != text) {
            previousText = old
            fade = 0f
            fadeStart = SystemClock.uptimeMillis()
            fadeDuration = fadeMs
            removeCallbacks(fadeStep)
            postOnAnimation(fadeStep)
            sentence = text
        } else {
            cancelFade()
            sentence = text
        }
    }

    private fun cancelFade() {
        removeCallbacks(fadeStep)
        previousText = ""
        fade = 1f
        fadeDuration = 0L
    }

    override fun onDraw(canvas: Canvas) {
        if (width <= 0 || height <= 0) return
        if (sentence.isNotEmpty()) drawSentence(canvas) else drawWord(canvas)
    }

    private fun drawWord(canvas: Canvas) {
        paint.textAlign = Paint.Align.LEFT
        val x = width * 0.4f
        val centerY = height / 2f
        // Auf dem ganzen Bildschirm darf das Wort deutlich größer sein als im alten kleinen Fenster.
        val scale = fontScale(fontSizeStep)
        paint.textSize = minOf(64 * density * scale, width * 0.16f * scale, height * 0.4f * scale)
        if (word.isEmpty()) return

        paint.alpha = 255
        paint.color = Color.WHITE
        if (word.none { it.isLetterOrDigit() }) {
            // Emojis bestehen aus mehreren Zeichen und dürfen nicht am Fixpunkt zerteilt werden.
            canvas.drawText(word, x - paint.measureText(word) / 2, centerY - (paint.ascent() + paint.descent()) / 2, paint)
        } else {
            val pivot = pivotIndex(word)
            val margin = 12 * density
            val left = paint.measureText(word, 0, pivot) + paint.measureText(word, pivot, pivot + 1) / 2
            val right = paint.measureText(word) - left
            val scale = minOf(1f, (x - margin) / left.coerceAtLeast(1f), (width - x - margin) / right.coerceAtLeast(1f))
            paint.textSize *= scale

            val pivotWidth = paint.measureText(word, pivot, pivot + 1)
            val start = x - pivotWidth / 2 - paint.measureText(word, 0, pivot)
            val y = centerY - (paint.ascent() + paint.descent()) / 2
            canvas.drawText(word, 0, pivot, start, y, paint)
            canvas.drawText(word, pivot + 1, word.length, x + pivotWidth / 2, y, paint)
            paint.color = ACCENT
            canvas.drawText(word, pivot, pivot + 1, x - pivotWidth / 2, y, paint)
        }

        // Marken über und unter dem Fixpunkt.
        val gap = paint.textSize * 0.75f + 18 * density
        val mark = 14 * density
        paint.color = ACCENT
        canvas.drawRect(x - density, centerY - gap - mark, x + density, centerY - gap, paint)
        canvas.drawRect(x - density, centerY + gap, x + density, centerY + gap + mark, paint)
    }

    private fun drawSentence(canvas: Canvas) {
        if (previousText.isNotEmpty() && fade < 1f) {
            drawBlock(canvas, previousText, 1f - fade)
            drawBlock(canvas, sentence, fade)
        } else {
            drawBlock(canvas, sentence, 1f)
        }
    }

    /** Zeichnet einen Textblock mittig in der festen Textzone; [alpha] für das Überblenden. */
    private fun drawBlock(canvas: Canvas, text: String, alpha: Float) {
        val padH = 24 * density
        val padV = 24 * density
        val maxWidth = minOf(width - 2 * padH, 600 * density).coerceAtLeast(1f)
        val maxHeight = (height - 2 * padV).coerceAtLeast(1f)
        paint.color = Color.WHITE
        paint.alpha = (alpha.coerceIn(0f, 1f) * 255).toInt()
        paint.textAlign = Paint.Align.CENTER

        // Größte Schrift suchen, bei der der ganze Block auf den Bildschirm passt.
        var size = 36 * density * fontScale(fontSizeStep)
        var lines: List<String>
        while (true) {
            paint.textSize = size
            lines = wrap(text, maxWidth)
            val lineHeight = (paint.descent() - paint.ascent()) * 1.3f
            if (lines.isEmpty() || lines.size * lineHeight <= maxHeight || size <= 14 * density) break
            size -= 2 * density
        }

        val lineHeight = (paint.descent() - paint.ascent()) * 1.3f
        val top = height / 2f - lines.size * lineHeight / 2f
        lines.forEachIndexed { i, line ->
            val middle = top + (i + 0.5f) * lineHeight
            canvas.drawText(line, width / 2f, middle - (paint.ascent() + paint.descent()) / 2, paint)
        }
        paint.alpha = 255
    }

    /** Bricht [text] an Leerzeichen auf [maxWidth] um; sehr lange Wörter werden hart getrennt. */
    private fun wrap(text: String, maxWidth: Float): List<String> {
        val lines = mutableListOf<String>()
        var rest = text.trim()
        while (rest.isNotEmpty()) {
            val count = paint.breakText(rest, true, maxWidth, null)
            if (count <= 0) break
            var cut = count
            if (count < rest.length) {
                val space = rest.lastIndexOf(' ', count - 1)
                if (space > 0) cut = space
            }
            lines += rest.substring(0, cut).trimEnd()
            rest = rest.substring(cut).trimStart()
        }
        return lines
    }

    companion object { val ACCENT = Color.rgb(190, 195, 205) }
}
