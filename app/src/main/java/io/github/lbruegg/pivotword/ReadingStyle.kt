package io.github.lbruegg.pivotword

import android.content.Context
import android.graphics.Typeface

const val FONT_SYSTEM = "system"
const val FONT_DEFAULT = "atkinson"
const val MAX_FONT_SIZE_STEP = 2
const val DEFAULT_FONT_SIZE_STEP = 0

/** Eingebaute Schrift mit Schlüssel, Anzeigename und Datei unter assets/fonts. */
data class ReaderFont(val key: String, val name: String, val asset: String?)

/** Reihenfolge im Auswahlfenster; die Systemschrift steht am Ende. */
val READER_FONTS = listOf(
    ReaderFont("atkinson", "Atkinson Hyperlegible", "fonts/atkinson_hyperlegible.ttf"),
    ReaderFont("lexend", "Lexend", "fonts/lexend.ttf"),
    ReaderFont("literata", "Literata", "fonts/literata.ttf"),
    ReaderFont("opendyslexic", "OpenDyslexic", "fonts/opendyslexic.otf"),
    ReaderFont("andika", "Andika", "fonts/andika.ttf"),
    ReaderFont(FONT_SYSTEM, "", null),
)

private val FONT_ASSETS = READER_FONTS.associate { it.key to it.asset }

private val typefaces = HashMap<String, Typeface?>()

/** Unbekannte oder fehlende Angaben fallen auf die Standardschrift zurück. */
fun normalizeFontKey(key: String?): String = if (key != null && key in FONT_ASSETS) key else FONT_DEFAULT

fun clampFontSizeStep(step: Int): Int = step.coerceIn(0, MAX_FONT_SIZE_STEP)

/** Schriftgröße des Lesetexts: normal, groß, sehr groß. */
fun fontScale(step: Int): Float = when (clampFontSizeStep(step)) {
    1 -> 1.3f
    2 -> 1.6f
    else -> 1f
}

const val DEFAULT_TRANSITION_MS = 140
const val MAX_TRANSITION_MS = 300
const val TRANSITION_STEP_MS = 20

fun clampTransitionMs(value: Int): Int = value.coerceIn(0, MAX_TRANSITION_MS)

/**
 * Dauer des Überblendens in Millisekunden. Sie läuft innerhalb der Anzeigezeit und wird bei sehr
 * kurzen Blöcken (hohe Geschwindigkeit) auf ein Viertel davon gekürzt, ohne Zeit abzuziehen.
 */
fun transitionDurationMs(settingMs: Int, displayMs: Long): Long {
    val setting = clampTransitionMs(settingMs)
    if (setting <= 0 || displayMs <= 0) return 0
    return minOf(setting.toLong(), displayMs / 4)
}

/** Lädt eine eingebaute Schrift; null bedeutet die Schrift des Systems. */
fun readerTypeface(context: Context, key: String): Typeface? {
    val path = FONT_ASSETS[normalizeFontKey(key)] ?: return null
    return typefaces.getOrPut(key) {
        try {
            Typeface.createFromAsset(context.applicationContext.assets, path)
        } catch (_: RuntimeException) {
            null
        }
    }
}
