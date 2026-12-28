package io.github.lbruegg.pivotword

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RsvpTest {
    /** Untereinander stehende Absätze. */
    private fun page(vararg texts: String) =
        texts.mapIndexed { i, text -> Fragment(text, 0, i * 100, 500, i * 100 + 50) }

    @Test fun splitsWordsAndMarksParagraphEnds() = assertEquals(
        listOf(Word("One"), Word("two.", true), Word("Three", true)),
        toWords(page("One  two.", " ", "Three")),
    )

    @Test fun splitsAtDashBetweenWords() =
        assertEquals(listOf("wait—", "what"), toWords(page("wait—what")).map { it.text })

    @Test fun joinsTextAroundLinks() = assertEquals(
        listOf(Word("to"), Word("read"), Word("fast."), Word("Next", true)),
        toWords(listOf(
            Fragment("to ", 0, 0, 50, 40), Fragment("read", 50, 0, 100, 40),
            Fragment(" fast", 100, 0, 150, 40), Fragment(".", 149, 0, 155, 40),
            Fragment(" Next", 0, 0, 500, 90),
        )),
    )

    @Test fun joinsLinkAtLineBreak() = assertEquals(
        listOf(Word("and"), Word("then"), Word("more", true), Word("Next", true)),
        toWords(listOf(
            Fragment("and then ", 0, 0, 500, 50), Fragment("more", 0, 68, 100, 118),
            Fragment("Next", 0, 136, 100, 186), // ohne Leerzeichen am Rand: eigener Absatz
        )),
    )

    @Test fun keepsNarrowSpaceBesideLink() = assertEquals(
        listOf(Word("references"), Word("but", true)),
        toWords(listOf(Fragment("references", 655, 958, 925, 1000), Fragment("but", 930, 958, 1000, 1000))),
    )

    @Test fun keepsSpaceAfterWrappedText() = assertEquals(
        listOf("ends", "with", "reference", "next."),
        toWords(listOf(
            Fragment("ends with", 0, 0, 500, 200), Fragment("reference", 210, 150, 330, 200),
            Fragment("next", 340, 150, 400, 200), Fragment(".", 400, 150, 410, 200),
        )).map { it.text },
    )

    @Test fun keepsSpaceBeforeWrappedText() = assertEquals(
        listOf("docs", "for", "more"),
        toWords(listOf(Fragment("docs", 300, 0, 400, 50), Fragment("for more", 0, 0, 1000, 120))).map { it.text },
    )

    @Test fun ignoresOnePixelOverlapBetweenParagraphs() = assertEquals(
        listOf(Word("end.", true), Word("Next", true)),
        toWords(listOf(Fragment("end.", 0, 0, 500, 51), Fragment("Next", 0, 50, 500, 100))),
    )

    @Test fun separatesTabsAndColumns() = assertEquals(
        listOf(Word("Article"), Word("Talk", true), Word("Top", true)),
        toWords(listOf(
            Fragment("Article", 0, 500, 100, 540), Fragment("Talk", 133, 500, 200, 540),
            Fragment("Top", 0, 100, 100, 140), // weiter oben: neuer Absatz
        )),
    )

    @Test fun pivotSkipsLeadingQuote() {
        assertEquals(1, pivotIndex("\"I"))
        assertEquals(2, pivotIndex("\"Who"))
        assertEquals(2, pivotIndex("reader"))
        assertTrue(pivotIndex("...") in 0..2)
    }

    @Test fun pausesAtPunctuation() {
        assertEquals(240, delayMs(Word("text"), 250))
        assertEquals(360, delayMs(Word("text,"), 250))
        assertEquals(480, delayMs(Word("text.\""), 250))
        assertEquals(336, delayMs(Word("incredible"), 250))
    }

    @Test fun jumpsToSentenceStartThenPrevious() {
        val words = toWords(page("A b. C d e."))
        assertEquals(2, previousSentence(words, 4))
        assertEquals(0, previousSentence(words, 2))
        assertEquals(0, previousSentence(words, 0))
    }

    @Test fun speedIsClampedAndStepsStayFineWhenSlow() {
        assertEquals(1, clampWpm(0))
        assertEquals(1000, clampWpm(5000))
        assertEquals(13, clampWpm(13))
        assertEquals(1, speedStep(1))
        assertEquals(1, speedStep(29))
        assertEquals(5, speedStep(30))
        assertEquals(5, speedStep(99))
        assertEquals(25, speedStep(100))
        assertEquals(25, speedStep(1000))
    }

    @Test fun slowSpeedStretchesWordDelays() {
        assertEquals(12_000, delayMs(Word("text"), 5))
        assertEquals(18_000, delayMs(Word("text,"), 5))
        assertEquals(24_000, delayMs(Word("text."), 5))
        assertEquals(60_000, delayMs(Word("text"), 1))
    }

    @Test fun groupsWordsIntoSentences() {
        val words = toWords(page("One two. Three four! Five"))
        assertEquals(2, sentenceEnd(words, 0))
        assertEquals(4, sentenceEnd(words, 2))
        assertEquals(5, sentenceEnd(words, 4))
        assertEquals(5, sentenceEnd(words, 5))
        assertEquals("One two.", sentenceText(words, 0, 2))
        assertEquals("Three four!", sentenceText(words, 2, 4))
    }

    @Test fun paragraphEndClosesSentenceWithoutPunctuation() {
        val words = toWords(page("Title", "Body text"))
        assertEquals(1, sentenceEnd(words, 0))
        assertEquals("Title", sentenceText(words, 0, 1))
    }

    @Test fun sentenceDelayIsSumOfItsWordDelays() {
        val words = toWords(page("One two. Three"))
        // 250 ppm: "One" 240 ms, "two." 480 ms (Satzende), "Three" 240 ms
        assertEquals(240, sentenceDelayMs(words, 0, 1, 250))
        assertEquals(720, sentenceDelayMs(words, 0, 2, 250))
        assertEquals(0, sentenceDelayMs(words, 3, 3, 250))
    }

    private fun startAt(fragments: List<Fragment>, x: Int, y: Int): String {
        val hit = fragmentAt(fragments, x, y)
        return toWords(fragments).drop(sentenceAt(fragments, hit, estimatedOffset(fragments[hit], x, y)))
            .joinToString(" ") { it.text }
    }

    @Test fun startsAtTappedParagraph() {
        val page = page("One a.", "Two b.", "Three c.")
        assertEquals("One a. Two b. Three c.", startAt(page, 10, 0))
        assertEquals("Two b. Three c.", startAt(page, 10, 125))
        assertEquals("Three c.", startAt(page, 10, 170)) // Lücke: der nächste Absatz
        assertEquals("Three c.", startAt(page, 10, 900)) // unter dem Text: der letzte
    }

    @Test fun tapBesideTextIgnoresMenuListedFirst() {
        val page = listOf(Fragment("Menu", 0, 1800, 500, 1900), Fragment("Side.", 600, 0, 700, 1700)) + page("A.", "B.")
        assertEquals("B.", startAt(page, 10, 70))
        assertEquals("A. B.", startAt(page, 520, 20))
    }

    @Test fun startsAtTappedSentenceInLongParagraph() {
        val page = listOf(Fragment(" One two three. Four five six. Seven eight nine.", 0, 0, 100, 300))
        assertEquals("One two three. Four five six. Seven eight nine.", startAt(page, 10, 0))
        assertEquals("Four five six. Seven eight nine.", startAt(page, 10, 150))
        assertEquals("Seven eight nine.", startAt(page, 10, 299))
    }

    @Test fun startsAtTappedSentenceInOneLine() {
        val line = listOf(Fragment("No. Yes it is. Done.", 0, 0, 400, 50))
        assertEquals("No. Yes it is. Done.", startAt(line, 5, 45))
        assertEquals("Yes it is. Done.", startAt(line, 200, 5))
        assertEquals("Done.", startAt(line, 390, 5))
    }

    @Test fun startsAtSentenceAroundLetter() {
        val text = "One two. Three four."
        fun from(offset: Int) = sentenceAt(listOf(Fragment(text, 0, 0, 100, 100)), 0, offset)
        assertEquals(0, from(0))
        assertEquals(0, from(text.indexOf("two.")))
        assertEquals(2, from(text.indexOf("Three")))
        assertEquals(2, from(text.lastIndex))
    }

    /** 10 Buchstaben je Zeile, jeder 10 breit und 20 hoch. */
    private fun letter(i: Int, scrolled: Int) =
        Box(i % 10 * 10f, i / 10 * 20f - scrolled, i % 10 * 10f + 10, i / 10 * 20f + 20 - scrolled)

    @Test fun findsLetterInLongScrolledText() {
        var asked = 0
        // Wie Chrome: Buchstaben außerhalb liegen ohne Höhe am Rand.
        val found = letterAt(100_000, 35f, 110f) { start, count ->
            asked += count
            List(count) { i -> letter(start + i, 40_000).let { it.copy(top = it.top.coerceIn(0f, 500f), bottom = it.bottom.coerceIn(0f, 500f)) } }
        }
        assertEquals(20_053, found)
        assertTrue("$asked", asked < 1000)
    }

    @Test fun findsLetterWhenOnlyVisibleOnesAreKnown() {
        // Wie TextView: nichts für Buchstaben außerhalb und für Zeilenumbrüche.
        fun find(x: Float, y: Float) = letterAt(30_000, x, y) { start, count ->
            List(count) { i -> letter(start + i, 40_000).takeIf { it.top in 0f..480f && (start + i) % 10 != 9 } }
        }
        assertEquals(20_053, find(35f, 110f))
        assertEquals(20_000, find(-5f, -30f))
        assertEquals(20_248, find(500f, 900f))
    }

    @Test fun leadingSpaceWithoutPositionDoesNotSlowTheSearch() {
        var asked = 0
        val found = letterAt(100_000, 35f, 110f) { start, count ->
            asked += count
            List(count) { i -> letter(start + i, 40_000).takeIf { start + i > 0 } }
        }
        assertEquals(20_053, found)
        assertTrue("$asked", asked < 1000)
    }

    @Test fun reportsMissingLetterPositions() {
        assertEquals(null, letterAt(5000, 10f, 10f) { _, _ -> null })
        assertEquals(null, letterAt(5000, 10f, 10f) { _, count -> List(count) { null } })
    }

    @Test fun tappedLinkStartsAtItsSentence() = assertEquals(
        "Go to this link now.",
        startAt(listOf(
            Fragment("End. Go to ", 0, 0, 200, 40), Fragment("this link", 200, 0, 300, 40),
            Fragment(" now.", 300, 0, 400, 40),
        ), 250, 20),
    )

    private fun unread(previous: List<String>, visible: List<String>) =
        unreadFragments(page(*previous.toTypedArray()), page(*visible.toTypedArray())).map { it.text }

    @Test fun dropsOverlapAfterScroll() {
        assertEquals(listOf("d"), unread(listOf("a", "b", "c"), listOf("b", "c", "d")))
        assertEquals(emptyList<String>(), unread(listOf("a", "b"), listOf("a", "b")))
        assertEquals(emptyList<String>(), unread(listOf("a", "b", "c"), listOf("b", "c")))
        assertEquals(listOf("c"), unread(listOf("a", "b"), listOf("c")))
        assertEquals(listOf("x"), unread(listOf("a", "...", "..."), listOf("...", "...", "x")))
        assertEquals(listOf("c"), unread(listOf("a", "b"), listOf("a", "b", "c")))
        assertEquals(listOf("a"), unread(emptyList(), listOf("a")))
    }

    @Test fun ignoresFixedHeaderAndFooter() {
        assertEquals(listOf("p4"), unread(listOf("p1", "p2", "p3", "Cookies"), listOf("p3", "p4", "Cookies")))
        assertEquals(listOf("p3"), unread(listOf("Menu", "p1", "p2"), listOf("Menu", "p2", "p3")))
        assertEquals(listOf("p3"), unread(listOf("Menu", "p1", "p2", "OK"), listOf("Menu", "p2", "p3", "OK")))
    }

    @Test fun keepsTextBeforeAccidentalShortMatch() = assertEquals(
        listOf("a", "...", "b"),
        unread(listOf("x", "..."), listOf("a", "...", "b")),
    )

    @Test fun findsSentenceStartAroundWord() {
        val words = toWords(page("First one. Second two three. Third."))
        assertEquals(0, sentenceStart(words, 0))
        assertEquals(0, sentenceStart(words, 1))
        assertEquals(2, sentenceStart(words, 2))
        assertEquals(2, sentenceStart(words, 4))
        assertEquals(5, sentenceStart(words, 5))
    }

    @Test fun remembersPrefixOfLastSentence() {
        val words = toWords(page("First one. Second two three."))
        assertEquals(2, sentenceStart(words, 4))
        val anchor = anchorAt(words, 2, 4)!! // "Second two"
        val found = findAnchor(words, anchor)
        assertEquals(2, found)
        assertEquals(2, sentenceStart(words, found!!))
        val later = anchorAt(words, 2, 5) // "Second two three."
        assertNotEquals(anchor, later!!)
        assertEquals(2, findAnchor(words, later))
    }

    @Test fun anchorIgnoresCaseAndPunctuationButNotWords() {
        val a = toWords(page("Hola, mundo. Adiós."))
        val b = toWords(page("hola mundo ADIÓS"))
        assertEquals(anchorAt(a, 0, 2), anchorAt(b, 0, 2))
        assertEquals(anchorAt(a, 0, 3), anchorAt(b, 0, 3))
        assertNull(findAnchor(toWords(page("hola mundo")), anchorAt(a, 0, 3)!!))
        assertNull(findAnchor(toWords(page("hola mundo ayer")), anchorAt(a, 0, 3)!!))
    }

    @Test fun anchorSurvivesDifferentPageBoundary() {
        // Beim Lesen endete die geladene Seite am Wort "on"; beim Öffnen steht der ganze Absatz da.
        val duringReading = toWords(page("Title", "The cat sat on"))
        assertEquals(1, sentenceStart(duringReading, 4))
        val anchor = anchorAt(duringReading, 1, 5)!!
        val reopened = toWords(listOf(
            Fragment("Title", 0, 0, 500, 50),
            Fragment("The cat sat on the mat.", 0, 100, 500, 150),
        ))
        val found = findAnchor(reopened, anchor)
        assertEquals(1, found)
        assertEquals(1, sentenceStart(reopened, found!!))
    }

    @Test fun encodesAndDecodesAnchor() {
        val anchor = ReadingAnchor(-1234567890123L, 7)
        assertEquals(anchor, decodeAnchor(encodeAnchor(anchor)))
        assertNull(decodeAnchor(null))
        assertNull(decodeAnchor("abc"))
        assertNull(decodeAnchor("12:0"))
        assertNull(decodeAnchor("12:3:4"))
    }

    @Test fun readersPickBuiltInFontsAndSizesSafely() {
        assertEquals(FONT_DEFAULT, normalizeFontKey(null))
        assertEquals(FONT_DEFAULT, normalizeFontKey("unbekannt"))
        assertEquals("literata", normalizeFontKey("literata"))
        assertEquals(FONT_SYSTEM, normalizeFontKey(FONT_SYSTEM))
        assertEquals(
            listOf("atkinson", "lexend", "literata", "opendyslexic", "andika", FONT_SYSTEM),
            READER_FONTS.map { it.key },
        )
        assertTrue(READER_FONTS.filter { it.asset != null }.all { it.asset!!.startsWith("fonts/") })
        assertEquals(0, clampFontSizeStep(-1))
        assertEquals(2, clampFontSizeStep(9))
        assertEquals(1f, fontScale(0))
        assertTrue(fontScale(1) > 1f && fontScale(2) > fontScale(1))
    }

    @Test fun splitsPhrasesAtPauses() {
        val words = toWords(page("Cuando llegó a casa, se quitó los zapatos; luego encendió la luz: todo estaba listo — y sonrió."))
        // Komma, Semikolon, Doppelpunkt, Gedankenstrich und Satzende trennen Satzteile.
        val cuts = mutableListOf<Int>()
        var i = 0
        while (i < words.size) {
            i = phraseEnd(words, i)
            cuts += i
        }
        val texts = cuts.zipWithPrevious().map { (a, b) -> sentenceText(words, a, b) }
        assertEquals(
            listOf(
                "Cuando llegó a casa,",
                "se quitó los zapatos;",
                "luego encendió la luz:",
                "todo estaba listo —",
                "y sonrió.",
            ),
            texts,
        )
    }

    @Test fun keepsPhraseWithoutPausesWholeUpToDefaultLimit() {
        val words = toWords(page("y puede predecirse su recurrencia en ciertas circunstancias."))
        assertEquals(8, words.size)
        assertEquals(8, phraseEnd(words, 0))
        assertEquals("y puede predecirse su recurrencia en ciertas circunstancias.", sentenceText(words, 0, 8))
    }

    @Test fun splitsLongPhrasesBalancedAtConfiguredLimit() {
        val ten = toWords(page("one two three four five six seven eight nine ten"))
        assertEquals(10, phraseEnd(ten, 0)) // Standard: 20 Wörter, also bleibt die Phrase ganz
        assertEquals(5, phraseEnd(ten, 0, 5)) // 10 -> 5 + 5
        assertEquals(10, phraseEnd(ten, 5, 5))
        assertEquals(5, phraseStart(ten, 7, 5))

        val eight = toWords(page("one two three four five six seven eight"))
        assertEquals(4, phraseEnd(eight, 0, 5)) // 8 -> 4 + 4, kein 7 + 1
        assertEquals(8, phraseEnd(eight, 4, 5))
        assertEquals(4, phraseStart(eight, 6, 5))

        val eleven = toWords(page("a b c d e f g h i j k"))
        assertEquals(4, phraseEnd(eleven, 0, 5)) // 11 -> 4 + 4 + 3
        assertEquals(8, phraseEnd(eleven, 4, 5))
        assertEquals(11, phraseEnd(eleven, 8, 5))
        assertEquals(8, phraseStart(eleven, 10, 5))

        val long = toWords(page((1..45).joinToString(" ") { "w$it" }))
        assertEquals(15, phraseEnd(long, 0)) // 45 -> 15 + 15 + 15 bei Standard 20
        assertEquals(30, phraseEnd(long, 15))
        assertEquals(45, phraseEnd(long, 30))

        assertEquals(DEFAULT_PHRASE_WORDS, 20)
        assertEquals(5, clampPhraseWords(1))
        assertEquals(40, clampPhraseWords(99))
        assertEquals(20, clampPhraseWords(20))
    }

    @Test fun phraseNeverCrossesSentenceBoundary() {
        val words = toWords(page("One two, three. Four five, six."))
        assertEquals(0, phraseStart(words, 0))
        assertEquals(2, phraseStart(words, 2))
        assertEquals(3, phraseStart(words, 3))
        assertEquals(3, phraseStart(words, 4))
        assertEquals(5, phraseStart(words, 5))
        assertEquals(0, previousPhrase(words, 0))
        assertEquals(0, previousPhrase(words, 2))
        assertEquals(2, previousPhrase(words, 3))
        assertEquals(3, previousPhrase(words, 5))
        assertEquals(5, previousPhrase(words, 6))
    }

    @Test fun phraseKeepsClosersAndTreatsDashTokens() {
        val words = toWords(page("«Hola,» dijo — adiós"))
        assertEquals(1, phraseEnd(words, 0)) // «Hola,» endet mit Komma vor der Klammer
        assertEquals(3, phraseEnd(words, 1)) // dijo —
        assertEquals(4, phraseEnd(words, 3))
        assertTrue(endsPhrase(Word("—")))
        assertTrue(endsPhrase(Word("wait—")))
    }

    @Test fun parsesReadingModesSafely() {
        assertEquals(ReadingMode.WORD, parseReadingMode(null))
        assertEquals(ReadingMode.WORD, parseReadingMode(""))
        assertEquals(ReadingMode.WORD, parseReadingMode("word"))
        assertEquals(ReadingMode.PHRASE, parseReadingMode("phrase"))
        assertEquals(ReadingMode.SENTENCE, parseReadingMode("sentence"))
        assertEquals(ReadingMode.WORD, parseReadingMode("unbekannt"))
    }

    @Test fun transitionShrinksInsideShortDisplayTime() {
        assertEquals(0, transitionDurationMs(0, 1000))
        assertEquals(140, transitionDurationMs(140, 1000))
        assertEquals(50, transitionDurationMs(140, 200))
        assertEquals(10, transitionDurationMs(140, 40))
        assertEquals(0, transitionDurationMs(140, 0))
        assertEquals(250, transitionDurationMs(999, 1000)) // Einstellung max. 300 ms, höchstens ein Viertel der Anzeigezeit
        assertEquals(300, transitionDurationMs(300, 5000))
    }

    private fun List<Int>.zipWithPrevious(): List<Pair<Int, Int>> =
        zipWithNext().let { listOf(0 to first()) + it }
}
