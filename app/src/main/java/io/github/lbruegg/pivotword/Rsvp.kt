package io.github.lbruegg.pivotword

data class Word(val text: String, val endsParagraph: Boolean = false)

private const val CLOSERS = "\"'”’»)]*"

/** Ein Textstück mit seiner Position auf dem Bildschirm, so wie Android es liefert. */
data class Fragment(val text: String, val left: Int, val top: Int, val right: Int, val bottom: Int) {
    fun continuesWith(next: Fragment): Boolean {
        val overlap = minOf(bottom, next.bottom) - maxOf(top, next.top)
        val sameLine = overlap > minOf(height, next.height) / 4
        // Bricht die Zeile genau an einem Link um, verrät nur das Leerzeichen am Rand den Zusammenhang.
        val nextLine = next.top >= bottom && next.top - bottom < next.height &&
            (text.last().isWhitespace() || next.text.first().isWhitespace())
        return sameLine || nextLine
    }

    /** Browser lassen das Leerzeichen neben Links oft weg. Dann verrät es nur die Lücke auf dem Bildschirm. */
    fun needsSpaceBefore(next: Fragment): Boolean {
        // Bei umgebrochenem Text reicht der Rahmen über alle Zeilen, die Lücke ist dann nicht messbar.
        val wrapped = maxOf(height, next.height) > minOf(height, next.height) * 3 / 2
        if (!wrapped) return next.left - right > height / 12
        return next.text.first().isLetterOrDigit() && (text.last().isLetterOrDigit() || text.last() in ".,;:!?")
    }

    private val height get() = bottom - top
}

fun toWords(fragments: List<Fragment>): List<Word> = toParagraphs(fragments).flatMap { paragraph ->
    // Nach Gedankenstrichen trennen, sonst werden zwei Wörter zu einem langen.
    val parts = paragraph.replace(Regex("(?<=\\p{L})([—–])(?=\\p{L})"), "$1 ")
        .split(Regex("\\s+")).filter { it.isNotEmpty() }
    parts.mapIndexed { i, part -> Word(part, i == parts.lastIndex) }
}

/** Webseiten zerteilen Absätze an jedem Link; hier werden die Stücke wieder zusammengesetzt. */
private fun toParagraphs(fragments: List<Fragment>): List<String> {
    val paragraphs = mutableListOf<StringBuilder>()
    var previous: Fragment? = null
    for (fragment in fragments) {
        val before = previous
        if (before == null || !before.continuesWith(fragment)) paragraphs += StringBuilder()
        else if (before.needsSpaceBefore(fragment)) paragraphs.last().append(" ")
        paragraphs.last().append(fragment.text)
        previous = fragment
    }
    return paragraphs.map { it.toString() }
}

fun endsSentence(word: Word): Boolean =
    word.endsParagraph || word.text.trimEnd { it in CLOSERS }.lastOrNull()?.let { it in ".!?…" } == true

/** Index des Buchstabens, an dem das Auge ruhen soll. */
fun pivotIndex(text: String): Int {
    val first = text.indexOfFirst { it.isLetterOrDigit() }
    if (first < 0) return text.length / 2
    val length = text.indexOfLast { it.isLetterOrDigit() } - first + 1
    return first + when {
        length <= 1 -> 0
        length <= 5 -> 1
        length <= 9 -> 2
        length <= 13 -> 3
        else -> 4
    }
}

fun delayMs(word: Word, wpm: Int): Long {
    val pause = when {
        word.endsParagraph -> 2.4
        endsSentence(word) -> 2.0
        word.text.trimEnd { it in CLOSERS }.lastOrNull()?.let { it in ",;:—–" } == true -> 1.5
        else -> 1.0
    }
    val long = if (word.text.length > 9) 0.4 else 0.0
    return (60_000.0 / wpm * (pause + long)).toLong()
}

/** Anfang des aktuellen Satzes; steht man schon dort, der des vorherigen. */
fun previousSentence(words: List<Word>, index: Int): Int {
    var i = index - 1
    while (i > 0 && !endsSentence(words[i - 1])) i--
    return i.coerceAtLeast(0)
}

/**
 * Was gegenüber dem vorigen Bildschirm neu ist. Text, der auf beiden ganz oben oder ganz unten steht,
 * ist fest (Kopfzeile, Cookie-Hinweis) oder schon gelesen; dazwischen überlappen sich Ende und Anfang.
 */
fun unreadFragments(previous: List<Fragment>, visible: List<Fragment>): List<Fragment> {
    val before = previous.map { it.text }
    val now = visible.map { it.text }
    val shorter = minOf(before.size, now.size)
    val footer = (0 until shorter).takeWhile { before[before.lastIndex - it] == now[now.lastIndex - it] }.size
    val header = (0 until shorter - footer).takeWhile { before[it] == now[it] }.size
    val oldText = before.subList(header, before.size - footer)
    val newText = now.subList(header, now.size - footer)
    val overlap = (minOf(oldText.size, newText.size) downTo 1)
        .firstOrNull { oldText.takeLast(it) == newText.take(it) } ?: 0
    return visible.subList(header + overlap, visible.size - footer)
}
