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

const val MIN_WPM = 1
const val MAX_WPM = 1000

fun clampWpm(wpm: Int): Int = wpm.coerceIn(MIN_WPM, MAX_WPM)

/** Schrittweite der −/+ Tasten: fein bei langsamen Geschwindigkeiten. */
fun speedStep(wpm: Int): Int = when {
    wpm < 30 -> 1
    wpm < 100 -> 5
    else -> 25
}

fun delayMs(word: Word, wpm: Int): Long {
    val pause = when {
        word.endsParagraph -> 2.4
        endsSentence(word) -> 2.0
        word.text.trimEnd { it in CLOSERS }.lastOrNull()?.let { it in ",;:—–" } == true -> 1.5
        else -> 1.0
    }
    val long = if (word.text.length > 9) 0.4 else 0.0
    return (60_000.0 / wpm.coerceAtLeast(MIN_WPM) * (pause + long)).toLong()
}

/** Ende (exklusiv) der Oración, die bei [start] beginnt. */
fun sentenceEnd(words: List<Word>, start: Int): Int {
    var i = start.coerceAtLeast(0)
    while (i < words.size && !endsSentence(words[i])) i++
    return if (i < words.size) i + 1 else words.size
}

/** Text der Oración von [start] bis [end]. */
fun sentenceText(words: List<Word>, start: Int, end: Int): String =
    words.subList(start, end).joinToString(" ") { it.text }

/** Leseeinheit: ein Wort, ein Satzteil (Frase) oder eine ganze Oración. */
enum class ReadingMode(val key: String) { WORD("word"), PHRASE("phrase"), SENTENCE("sentence") }

fun parseReadingMode(key: String?): ReadingMode =
    ReadingMode.entries.firstOrNull { it.key == key } ?: ReadingMode.WORD

/** Standard-Maximum an Wörtern pro Satzteil; nur längere Phrasen werden geteilt. */
const val DEFAULT_PHRASE_WORDS = 20
const val MIN_PHRASE_WORDS = 5
const val MAX_PHRASE_WORDS = 40

fun clampPhraseWords(value: Int): Int = value.coerceIn(MIN_PHRASE_WORDS, MAX_PHRASE_WORDS)

private const val PHRASE_BREAKS = ",;:—–"

/** Endet hier ein Satzteil? Pausen wie Komma, Semikolon, Doppelpunkt oder Gedankenstrich trennen ihn. */
fun endsPhrase(word: Word): Boolean {
    if (endsSentence(word)) return true
    val text = word.text.trimEnd { it in CLOSERS }.trim()
    if (text.isEmpty()) return false
    return text.last() in PHRASE_BREAKS || text.all { it in "—–-" }
}

/** Letztes Wort der natürlichen Phrase (bis zur nächsten Pause) ab [start]. */
private fun naturalPhraseEnd(words: List<Word>, start: Int): Int {
    var i = start
    while (i < words.size) {
        if (endsPhrase(words[i])) return i + 1
        i++
    }
    return words.size
}

/** Erstes Wort der natürlichen Phrase, in der [at] liegt. */
private fun naturalPhraseStart(words: List<Word>, at: Int): Int {
    var i = at.coerceIn(0, words.lastIndex)
    while (i > 0 && !endsPhrase(words[i - 1])) i--
    return i
}

/**
 * Ende (exklusiv) des angezeigten Satzteils ab [start]. Natürliche Phrasen bleiben bis
 * [maxWords] Wörter ganz; längere werden in möglichst gleich große Teile zerlegt.
 */
fun phraseEnd(words: List<Word>, start: Int, maxWords: Int = DEFAULT_PHRASE_WORDS): Int {
    val from = start.coerceAtLeast(0)
    if (from >= words.size) return words.size
    val limit = maxWords.coerceAtLeast(1)
    val naturalStart = naturalPhraseStart(words, from)
    val naturalEnd = naturalPhraseEnd(words, naturalStart)
    val total = naturalEnd - naturalStart
    val parts = (total + limit - 1) / limit
    val base = total / parts
    val extra = total % parts
    var chunkStart = naturalStart
    for (index in 0 until parts) {
        val chunkEnd = chunkStart + base + if (index < extra) 1 else 0
        if (from < chunkEnd) return chunkEnd
        chunkStart = chunkEnd
    }
    return naturalEnd
}

/** Anfang des Satzteils, in dem [at] liegt. */
fun phraseStart(words: List<Word>, at: Int, maxWords: Int = DEFAULT_PHRASE_WORDS): Int {
    if (words.isEmpty()) return 0
    val target = at.coerceIn(0, words.lastIndex)
    val limit = maxWords.coerceAtLeast(1)
    val naturalStart = naturalPhraseStart(words, target)
    val naturalEnd = naturalPhraseEnd(words, naturalStart)
    val total = naturalEnd - naturalStart
    val parts = (total + limit - 1) / limit
    val base = total / parts
    val extra = total % parts
    var chunkStart = naturalStart
    for (index in 0 until parts) {
        val size = base + if (index < extra) 1 else 0
        if (target < chunkStart + size) return chunkStart
        chunkStart += size
    }
    return naturalStart
}

/** Anfang des Satzteils, der vor [index] liegt (oder der [index] enthält), analog zu [previousSentence]. */
fun previousPhrase(words: List<Word>, index: Int, maxWords: Int = DEFAULT_PHRASE_WORDS): Int {
    if (words.isEmpty()) return 0
    return phraseStart(words, (index - 1).coerceAtLeast(0), maxWords)
}

/** Anzeigedauer einer Oración: die Summe der Zeiten ihrer Wörter. */
fun sentenceDelayMs(words: List<Word>, start: Int, end: Int, wpm: Int): Long =
    (start until end).sumOf { delayMs(words[it], wpm) }

/** Anfang des aktuellen Satzes; steht man schon dort, der des vorherigen. */
fun previousSentence(words: List<Word>, index: Int): Int {
    var i = index - 1
    while (i > 0 && !endsSentence(words[i - 1])) i--
    return i.coerceAtLeast(0)
}

/** Index des Textstücks an einem Punkt auf dem Bildschirm, neben dem Text das nächste auf der Höhe oder darunter. */
fun fragmentAt(fragments: List<Fragment>, x: Int, y: Int): Int =
    fragments.indices.filter { fragments[it].bottom > y }.minByOrNull {
        val down = maxOf(fragments[it].top - y, 0)
        val aside = maxOf(fragments[it].left - x, x - fragments[it].right, 0)
        down * 4 + aside // Rechts neben einer kurzen Zeile ist eher diese gemeint als die nächste.
    } ?: fragments.indices.maxBy { fragments[it].bottom }

/** Rahmen eines Buchstabens auf dem Bildschirm. */
data class Box(val left: Float, val top: Float, val right: Float, val bottom: Float)

private const val LETTERS_PER_REQUEST = 1000
private const val LETTERS_PER_LINE = 300

/**
 * Stelle des Buchstabens, der dem Punkt am nächsten ist, oder null, wenn keine Positionen bekannt sind.
 * [boxes] liefert die Rahmen ab einer Stelle. Das ist langsam, deshalb wird die Zeile durch Halbieren gesucht.
 */
fun letterAt(length: Int, x: Float, y: Float, boxes: (start: Int, count: Int) -> List<Box?>?): Int? {
    fun from(start: Int, count: Int) = boxes(start, minOf(count, length - start)).orEmpty()
    // Browser kennen alle Buchstaben, Textfelder nur die sichtbaren.
    var low = if (from(0, 10).any { it != null }) 0 else (0 until length step LETTERS_PER_REQUEST).firstNotNullOfOrNull { start ->
        from(start, LETTERS_PER_REQUEST).indexOfFirst { it != null }.takeIf { it >= 0 }?.plus(start)
    } ?: return null
    val first = low
    var high = length
    while (low < high) {
        val middle = (low + high) / 2
        // Zeilenumbrüche haben oft keinen Rahmen, dann zählt der nächste Buchstabe. Ohne den ist der Bildschirm zu Ende.
        val box = from(middle, 10).firstOrNull { it != null }
        if (box != null && box.bottom <= y) low = middle + 1 else high = middle
    }
    // Unter dem Text zählt dessen letzte Zeile.
    val start = if (from(low, 10).any { it != null }) low else (low - LETTERS_PER_LINE).coerceAtLeast(first)
    return from(start, LETTERS_PER_LINE).withIndex().filter { it.value != null }.minByOrNull { (_, box) ->
        val aside = maxOf(box!!.left - x, x - box.right, 0f)
        val away = maxOf(box.top - y, y - box.bottom, 0f)
        away * 10_000 + aside // Erst die Zeile, dann die Stelle darin.
    }?.let { start + it.index }
}

/** Geschätzte Stelle im Text, falls Android nur den Rahmen des Textstücks nennt und nicht den der Buchstaben. */
fun estimatedOffset(fragment: Fragment, x: Int, y: Int): Int = with(fragment) {
    // Buchstaben sind etwa halb so breit wie hoch. Ist mehr Platz da, steht der Text in einer Zeile.
    val oneLine = right - left > text.length * (bottom - top) / 5
    if (oneLine) text.length * (x - left) / (right - left) else text.length * (y - top) / (bottom - top)
}

/** Index des ersten Worts des Satzes, der an dieser Stelle des Textstücks steht. */
fun sentenceAt(fragments: List<Fragment>, hit: Int, offset: Int): Int {
    val text = fragments[hit].text
    val end = offset.coerceIn(text.indexOfFirst { !it.isWhitespace() }, text.lastIndex) + 1
    val words = toWords(fragments.take(hit) + fragments[hit].copy(text = text.take(end)))
    return previousSentence(words, words.size)
}

// --- Lesestelle merken ---

/** Verlauf ohne lesbaren Text: Hash der Wörter vom Satzanfang bis zur zuletzt gezeigten Stelle. */
data class ReadingAnchor(val hash: Long, val count: Int)

private fun normalizeWord(text: String): String {
    val letters = text.lowercase().filter { it.isLetterOrDigit() }
    return letters.ifEmpty { text.lowercase().trim() }
}

/** Hash über die Wörter [start, end); null, wenn der Bereich nicht in [words] liegt. */
fun anchorAt(words: List<Word>, start: Int, end: Int): ReadingAnchor? {
    if (start < 0 || end <= start || end > words.size) return null
    var hash = -0x340d631b7bdddcdbL
    for (i in start until end) {
        for (c in normalizeWord(words[i].text)) {
            hash = (hash xor c.code.toLong()) * 0x100000001b3L
        }
        hash = (hash xor 0x1fL) * 0x100000001b3L
    }
    return ReadingAnchor(hash, end - start)
}

/** Anfang des Satzes, in dem [at] liegt. */
fun sentenceStart(words: List<Word>, at: Int): Int {
    if (words.isEmpty()) return 0
    var i = at.coerceIn(0, words.lastIndex)
    while (i > 0 && !endsSentence(words[i - 1])) i--
    return i
}

/**
 * Sucht die Stelle, deren Folgewörter zum Verlauf passen. Bewusst nicht nur an Satzanfängen:
 * Beim seitenweisen Nachladen können Satzgrenzen anders liegen als beim Lesen.
 */
fun findAnchor(words: List<Word>, anchor: ReadingAnchor): Int? {
    if (anchor.count <= 0 || anchor.count > words.size) return null
    for (start in 0..words.size - anchor.count) {
        if (anchorAt(words, start, start + anchor.count) == anchor) return start
    }
    return null
}

fun encodeAnchor(anchor: ReadingAnchor): String = "${anchor.hash}:${anchor.count}"

fun decodeAnchor(text: String?): ReadingAnchor? {
    val parts = text?.split(':') ?: return null
    if (parts.size != 2) return null
    val hash = parts[0].toLongOrNull() ?: return null
    val count = parts[1].toIntOrNull()?.takeIf { it > 0 } ?: return null
    return ReadingAnchor(hash, count)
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
