package io.github.lbruegg.pivotword

import org.junit.Assert.assertEquals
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
}
