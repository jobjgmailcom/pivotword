package io.github.lbruegg.pivotword

import android.accessibilityservice.AccessibilityService
import android.annotation.TargetApi
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import kotlin.math.abs

private const val PREFETCH_WORDS = 25
private const val SCROLL_SETTLE_MS = 700L
private const val MAX_EMPTY_SCROLLS = 8
private const val MAX_MISSES = 6
private const val MAX_FIND_SCROLLS = 12
private const val PROGRESS_INTERVAL_MS = 2000L
private const val KEY_PROGRESS = "progress."
private const val SYSTEM_UI = "com.android.systemui"

/** Beschriftungen von Bedienelementen und Dateinamen von Bildern sind kein Lesetext. */
private val SKIPPED_CLASSES = setOf("android.widget.Button", "android.widget.Image")

class ReaderService : AccessibilityService() {
    private val handler = Handler(Looper.getMainLooper())
    private val prefs by lazy { readerPrefs(this) }
    private val windowManager by lazy { getSystemService(WindowManager::class.java) }

    private var bubble: View? = null
    private var panel: LinearLayout? = null
    private var hint: View? = null
    private var panelParams: LayoutParams? = null
    private lateinit var wordView: WordView
    private lateinit var playButton: TextView
    private lateinit var speedLabel: TextView
    private lateinit var wordModeButton: TextView
    private lateinit var phraseModeButton: TextView
    private lateinit var sentenceModeButton: TextView
    private lateinit var backButton: TextView
    private lateinit var toggleControlsButton: TextView
    private lateinit var readerView: LinearLayout
    private val panelOnlyViews = mutableListOf<View>()
    private val rowOnlyViews = mutableListOf<View>()
    private var controlsVisible = false
    private lateinit var speedDisplay: TextView
    private lateinit var speedMessage: TextView

    private var lastVisible = emptyList<Fragment>()
    private val words = mutableListOf<Word>()
    private var index = 0
    private var playing = false
    private var loading = false
    private var atEnd = false
    private var emptyScrolls = 0
    private var misses = 0
    private var readingPackage: String? = null
    private var wpm = 250
    private var readingMode = ReadingMode.WORD
    private var phraseWords = DEFAULT_PHRASE_WORDS
    private var phraseWordsAtEdit = DEFAULT_PHRASE_WORDS
    private var transitionMs = DEFAULT_TRANSITION_MS
    /** Angezeigter Bereich in Wörtern: ein Wort, ein Satzteil oder die ganze Oración. */
    private var shownStart = -1
    private var shownEnd = -1
    private var shownAt = 0L
    private var shownFor = 0L
    private var editingSpeed = false
    private var editingFont = false
    private var resumeAfterEdit = false
    private var speedEntry = ""
    private var fontKey = FONT_DEFAULT
    private var fontSizeStep = DEFAULT_FONT_SIZE_STEP
    /** Zuletzt gespeicherter Verlauf und wann, damit nicht jedes Wort auf die Platte geht. */
    private var persistedAnchor: ReadingAnchor? = null
    private var persistedAt = 0L
    /** Während der Suche nach der letzten Lesestelle läuft kein Lesetakt. */
    private var finding = false
    private var findAnchor: ReadingAnchor? = null
    private var findSteps = 0
    private var findBack = 0
    private var findEmpty = 0

    override fun onServiceConnected() {
        wpm = clampWpm(prefs.getInt("wpm", 250))
        // Ältere Fassungen kannten nur Wort oder Oración.
        readingMode = prefs.getString("mode", null)?.let(::parseReadingMode)
            ?: if (prefs.getBoolean("sentenceMode", false)) ReadingMode.SENTENCE else ReadingMode.WORD
        phraseWords = clampPhraseWords(prefs.getInt("phraseWords", DEFAULT_PHRASE_WORDS))
        transitionMs = clampTransitionMs(prefs.getInt("transitionMs", DEFAULT_TRANSITION_MS))
        fontKey = normalizeFontKey(prefs.getString("font", FONT_DEFAULT))
        fontSizeStep = clampFontSizeStep(prefs.getInt("fontSize", DEFAULT_FONT_SIZE_STEP))
        prefs.registerOnSharedPreferenceChangeListener(appsChanged)
        listenToReadableApps()
        registerReceiver(screenLock, IntentFilter(Intent.ACTION_SCREEN_OFF).apply { addAction(Intent.ACTION_USER_PRESENT) })
        showBubbleIfReadable()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) = showBubbleIfReadable()

    private fun showBubbleIfReadable() {
        if (bubble == null && panel == null && targetRoot() != null) showBubble()
    }

    override fun onInterrupt() = pause()

    override fun onDestroy() {
        prefs.unregisterOnSharedPreferenceChangeListener(appsChanged)
        unregisterReceiver(screenLock)
        hideAll()
        super.onDestroy()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        bubble?.let { remove(it); bubble = null; showBubble() }
        panel?.let {
            windowManager.updateViewLayout(it, panelParams?.also(::placePanel))
            hideSystemBars(it)
        }
    }

    /** Bedienungshilfe-Fenster liegen über dem Sperrbildschirm, der Text soll dort nicht stehen bleiben. */
    private val screenLock = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SCREEN_OFF) hideAll() else showBubbleIfReadable()
        }
    }

    // --- Text aus der gelesenen App ---

    // Als Feld gehalten, weil SharedPreferences nur schwache Referenzen auf Listener hat.
    private val appsChanged = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> listenToReadableApps() }

    /** Android schickt dem Dienst danach nur noch Ereignisse der ausgewählten Apps. */
    private fun listenToReadableApps() {
        // Eine leere Liste hieße für Android "alle Apps", deshalb dann nur die eigene.
        val names = prefs.readableApps.ifEmpty { setOf(packageName) }.toTypedArray()
        val info = serviceInfo ?: return
        if (names.contentEquals(info.packageNames)) return
        info.packageNames = names
        serviceInfo = info
    }

    /** Fenster im Vordergrund, falls die App ausgewählt ist; beim Lesen nur die App, aus der gelesen wird. */
    private fun targetRoot(): AccessibilityNodeInfo? = rootInActiveWindow?.takeIf {
        val name = it.packageName?.toString()
        name in prefs.readableApps && (panel == null || name == readingPackage)
    }

    /**
     * Der Textbereich: das innerste scrollbare Element, das fast so groß ist wie das größte.
     * So gewinnt die Liste gegen den Pager, in dem sie liegt. Ohne Scrollbereich das ganze Fenster.
     */
    private fun textArea(): AccessibilityNodeInfo? {
        val root = targetRoot() ?: return null
        val candidates = mutableListOf<Pair<AccessibilityNodeInfo, Long>>()
        val bounds = Rect()
        fun visit(node: AccessibilityNodeInfo) {
            if (!node.isVisibleToUser) return
            if (node.isScrollable && !scrollsSideways(node)) {
                node.getBoundsInScreen(bounds)
                candidates += node to bounds.width().toLong() * bounds.height()
            }
            for (i in 0 until node.childCount) node.getChild(i)?.let(::visit)
        }
        visit(root)
        root.getBoundsInScreen(bounds)
        val window = bounds.width().toLong() * bounds.height()
        val largest = candidates.maxOfOrNull { it.second } ?: 0
        // Passt der Text auf eine Seite, ist oft nur eine kleine Leiste scrollbar. Die ist nicht gemeint.
        if (largest < window / 4) return root
        return candidates.last { it.second >= largest * 0.7 }.first
    }

    /** Seitlich zu blättern hieße, den Tab, das Kapitel oder die Mail zu wechseln. */
    private fun scrollsSideways(node: AccessibilityNodeInfo): Boolean {
        val name = node.className?.toString().orEmpty()
        if (name.endsWith("ViewPager") || name.endsWith("HorizontalScrollView")) return true
        val actions = node.actionList
        return AccessibilityAction.ACTION_SCROLL_RIGHT in actions &&
            AccessibilityAction.ACTION_SCROLL_DOWN !in actions && AccessibilityAction.ACTION_SCROLL_UP !in actions
    }

    private fun visibleFragments(area: AccessibilityNodeInfo, nodes: MutableList<AccessibilityNodeInfo>): List<Fragment> {
        val found = mutableListOf<Fragment>()
        val areaBounds = Rect().also(area::getBoundsInScreen)
        val bounds = Rect()
        fun visit(node: AccessibilityNodeInfo) {
            if (!node.isVisibleToUser || node.isEditable || node.isPassword || node.className?.toString() in SKIPPED_CLASSES) return
            val before = found.size
            for (i in 0 until node.childCount) node.getChild(i)?.let(::visit)
            // Der Text eines Elternelements wiederholt oft nur den seiner Kinder.
            val text = node.text?.toString()
            if (found.size > before || text.isNullOrBlank()) return
            node.getBoundsInScreen(bounds)
            // Browser melden auch Text außerhalb des Bildschirms als sichtbar, aber höchstens als schmalen Streifen.
            if (bounds.intersect(areaBounds) && bounds.height() > dp(2)) {
                found += Fragment(text, bounds.left, bounds.top, bounds.right, bounds.bottom)
                nodes += node
            }
        }
        visit(area)
        return found
    }

    /** Der Rahmen eines Elements ist am Bildschirmrand abgeschnitten, die Buchstaben verraten die Stelle trotzdem. */
    private fun letterAt(node: AccessibilityNodeInfo, length: Int, at: Point): Int? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return null
        var asked = 0
        var failed = false
        // Chrome antwortet manchmal noch auf die vorige Anfrage. Das zeigt sich nur, wenn die eine andere Anzahl hatte.
        fun ask(start: Int, count: Int): List<Box?>? {
            if (failed || count == 0) return null
            asked = if (count == asked && count > 1) count - 1 else count
            repeat(5) {
                val boxes = letterBoxes(node, start, asked)
                if (boxes == null) { failed = true; return null }
                if (boxes.size == asked) return boxes
            }
            failed = true
            return null
        }
        // Solange Chrome die Positionen noch lädt, nennt es für jeden Buchstaben den ganzen Absatz,
        // für einzelne Leerzeichen auch danach.
        var whole: Box
        var tries = 0
        while (true) {
            val first = ask(0, minOf(3, length)) ?: return null
            whole = Rect().also(node::getBoundsInScreen).let { Box(it.left.toFloat(), it.top.toFloat(), it.right.toFloat(), it.bottom.toFloat()) }
            if (first.any { it != whole }) break
            if (length == 1 || ++tries > 10) return null
            SystemClock.sleep(50)
        }
        // Über dem Absatz zählt dessen oberste sichtbare Zeile, nicht der Anfang außerhalb des Bildschirms.
        return letterAt(length, at.x.toFloat(), at.y.toFloat().coerceAtLeast(whole.top + 1)) { start, count ->
            ask(start, count)?.map { box -> box.takeIf { it != whole } }
        }.takeUnless { failed }
    }

    @TargetApi(Build.VERSION_CODES.O)
    private fun letterBoxes(node: AccessibilityNodeInfo, start: Int, count: Int): List<Box?>? {
        val request = Bundle()
        request.putInt(AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_ARG_START_INDEX, start)
        request.putInt(AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_ARG_LENGTH, count)
        val key = AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_KEY
        if (!node.refreshWithExtraData(key, request)) return null
        @Suppress("DEPRECATION")
        return node.extras.getParcelableArray(key)?.map { box ->
            (box as? RectF)?.let { Box(it.left, it.top, it.right, it.bottom) }
        }
    }

    /** Übernimmt, was auf dem Bildschirm neu ist. Falsch, wenn es nichts Neues gab. */
    private fun appendUnread(area: AccessibilityNodeInfo, nodes: MutableList<AccessibilityNodeInfo> = mutableListOf()): Boolean {
        val visible = visibleFragments(area, nodes)
        if (visible.isEmpty()) return false
        val new = unreadFragments(lastVisible, visible)
        lastVisible = visible
        words += toWords(new)
        return new.isNotEmpty()
    }

    // --- Ablauf ---

    /**
     * Beginnt oben auf dem Bildschirm, beim Satz an der angetippten Stelle oder an der zuletzt
     * gelesenen Oración, wenn die App noch dieselbe Seite zeigt.
     */
    private fun startReading(at: Point? = null) {
        // Ein entferntes Fenster bekommt noch die Tipps, die schon unterwegs waren.
        if (panel != null) return
        hideHint()
        lastVisible = emptyList()
        words.clear()
        index = 0
        atEnd = false
        loading = false
        emptyScrolls = 0
        shownStart = -1
        shownEnd = -1
        finding = false
        findAnchor = null
        persistedAnchor = null
        persistedAt = 0L
        val area = textArea()
        val nodes = mutableListOf<AccessibilityNodeInfo>()
        if (area == null || !appendUnread(area, nodes)) {
            showHint(R.string.no_text)
            return
        }
        readingPackage = area.packageName?.toString()
        if (at != null) {
            val hit = fragmentAt(lastVisible, at.x, at.y)
            val fragment = lastVisible[hit]
            val offset = letterAt(nodes[hit], fragment.text.length, at) ?: estimatedOffset(fragment, at.x, at.y)
            index = sentenceAt(lastVisible, hit, offset)
        } else {
            val saved = savedAnchor(readingPackage)
            val found = saved?.let { findAnchor(words, it) }
            if (found != null) {
                index = sentenceStart(words, found)
            } else if (saved != null) {
                // Die App ist weiter oben: erst nach der Stelle suchen, sonst oben beginnen.
                bubble?.let(::remove)
                bubble = null
                showPanel()
                startFinding(saved)
                return
            }
        }
        bubble?.let(::remove)
        bubble = null
        showPanel()
        play()
    }

    private fun play() {
        if (finding) return
        if (words.isEmpty()) return
        if (index >= words.size) {
            // Nach "Ende" erneut versuchen, etwa weil zum nächsten Kapitel gewischt wurde.
            atEnd = false
            emptyScrolls = 0
        }
        playing = true
        playButton.text = "❚❚"
        panel?.keepScreenOn = true
        handler.removeCallbacks(tick)
        handler.post(tick)
    }

    private fun pause() {
        playing = false
        handler.removeCallbacks(tick)
        shownFor = 0L
        persistProgress(force = true)
        if (panel == null) return
        playButton.text = "▶\uFE0E"
        panel?.keepScreenOn = false
    }

    private val tick = object : Runnable {
        override fun run() {
            if (!playing) return
            if (readingMode == ReadingMode.WORD) tickWord() else tickBlock()
        }
    }

    /** Zeigt das nächste Wort. */
    private fun tickWord() {
        val word = words.getOrNull(index)
        if (word != null) {
            val at = index++
            wordView.word = word.text
            showFor(at, at + 1)
            // Das Auslesen dauert länger als ein Wort und fällt deshalb möglichst in eine Satzpause.
            val left = words.size - index
            if (left <= PREFETCH_WORDS && (left <= PREFETCH_WORDS / 3 || endsSentence(word))) loadMore()
            handler.postDelayed(tick, shownFor)
            return
        }
        loadMore()
        if (atEnd && index >= words.size) endOfText() else {
            shownFor = 0L
            handler.postDelayed(tick, 100)
        }
    }

    /** Ende der Leseeinheit ab [start]: Satzteil im Frase-Modus, sonst die ganze Oración. */
    private fun unitEnd(start: Int): Int =
        if (readingMode == ReadingMode.PHRASE) phraseEnd(words, start, phraseWords) else sentenceEnd(words, start)

    /** Zeigt den nächsten Satz oder Satzteil, sobald er vollständig nachgeladen ist. */
    private fun tickBlock() {
        if (index < words.size) {
            if (!blockComplete(index)) {
                loadMore()
                if (!blockComplete(index)) {
                    shownFor = 0L
                    handler.postDelayed(tick, 100)
                    return
                }
            }
            val start = index
            val end = unitEnd(start)
            index = end
            showFor(start, end)
            wordView.showSentence(sentenceText(words, start, end), transitionDurationMs(transitionMs, shownFor))
            if (words.size - index <= PREFETCH_WORDS) loadMore()
            handler.postDelayed(tick, shownFor)
            return
        }
        loadMore()
        if (atEnd) endOfText() else {
            shownFor = 0L
            handler.postDelayed(tick, 100)
        }
    }

    /** Ob der Block ab [start] schon vollständig geladen ist. */
    private fun blockComplete(start: Int): Boolean {
        if (start >= words.size) return false
        val end = unitEnd(start)
        if (end < words.size || atEnd || end <= start) return true
        val last = words[end - 1]
        return endsPhrase(last)
    }

    private fun endOfText() {
        persistProgress(force = true)
        wordView.word = getString(R.string.end)
        shownStart = -1
        shownEnd = -1
        shownFor = 0L
        pause()
    }

    /** Merkt sich, wie lange der angezeigte Bereich bei der aktuellen Geschwindigkeit stehen bleibt. */
    private fun showFor(start: Int, end: Int) {
        shownStart = start
        shownEnd = end
        shownFor = readingTime(start, end)
        shownAt = SystemClock.uptimeMillis()
        persistProgress()
    }

    private fun readingTime(start: Int, end: Int): Long =
        (start until end).sumOf { delayMs(words[it], wpm) }

    /** Erst lesen, was schon da ist (nachgeladen oder von Hand gescrollt), dann weiterscrollen. */
    private fun loadMore() {
        if (loading || atEnd) return
        // Kurz kein Fenster heißt nicht Ende; der nächste Aufruf versucht es wieder, watch räumt notfalls auf.
        val area = textArea() ?: return
        if (appendUnread(area)) {
            emptyScrolls = 0
            return
        }
        // Bilder oder sehr lange Absätze füllen ganze Bildschirme ohne neuen Text.
        if (emptyScrolls >= MAX_EMPTY_SCROLLS || !area.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) {
            atEnd = true
            return
        }
        emptyScrolls++
        loading = true
        handler.postDelayed({ loading = false }, SCROLL_SETTLE_MS)
    }

    private fun back() {
        if (finding || words.isEmpty()) return
        if (readingMode != ReadingMode.WORD) {
            // shownStart ist das erste Wort des angezeigten Blocks; zurück geht es zum vorigen.
            val from = if (shownStart in words.indices) shownStart else (index - 1).coerceAtLeast(0)
            index = if (readingMode == ReadingMode.PHRASE) previousPhrase(words, from, phraseWords) else previousSentence(words, from)
            if (playing) play() else showBlockAt(index)
            return
        }
        // index zeigt auf das nächste Wort, angezeigt wird index - 1.
        index = previousSentence(words, (index - 1).coerceAtLeast(0))
        if (playing) play() else showWordAt(index)
    }

    private fun showBlockAt(start: Int) {
        if (words.isEmpty()) return
        val from = start.coerceIn(0, words.lastIndex)
        val end = unitEnd(from)
        wordView.showSentence(sentenceText(words, from, end), 0)
        shownStart = from
        shownEnd = end
        shownFor = 0L
        index = end
        persistProgress(force = true)
    }

    private fun showWordAt(at: Int) {
        val word = words.getOrNull(at) ?: return
        wordView.word = word.text
        shownStart = at
        shownEnd = at + 1
        shownFor = 0L
        index = at + 1
        persistProgress(force = true)
    }

    /** Wechselt zwischen Wort, Frase und Oración, auch mitten im Lesen. */
    private fun setMode(mode: ReadingMode) {
        if (finding || readingMode == mode) return
        readingMode = mode
        prefs.edit()
            .putString("mode", mode.key)
            .putBoolean("sentenceMode", mode == ReadingMode.SENTENCE)
            .apply()
        styleModeButtons()
        if (words.isEmpty()) return
        handler.removeCallbacks(tick)
        shownFor = 0L
        val last = (index - 1).coerceAtLeast(0)
        when (mode) {
            ReadingMode.WORD -> {
                if (playing) play() else showWordAt(index.coerceAtMost(words.lastIndex))
            }
            ReadingMode.PHRASE, ReadingMode.SENTENCE -> {
                // Den Block zeigen, in dem das zuletzt gelesene Wort steht.
                val start = if (mode == ReadingMode.PHRASE) phraseStart(words, last, phraseWords) else sentenceStart(words, last)
                index = start
                if (playing) play() else showBlockAt(start)
            }
        }
    }

    private fun changeSpeed(direction: Int) = setSpeed(wpm + direction * speedStep(wpm))

    private fun setSpeed(value: Int) {
        wpm = clampWpm(value)
        speedLabel.text = "$wpm"
        speedLabel.contentDescription = getString(R.string.speed_description, wpm)
        prefs.edit().putInt("wpm", wpm).apply()
        reschedule()
    }

    /** Nach einer Geschwindigkeitsänderung die restliche Anzeigedauer neu berechnen. */
    private fun reschedule() {
        if (!playing || shownFor <= 0L || shownStart < 0) return
        val total = readingTime(shownStart, shownEnd)
        val elapsed = SystemClock.uptimeMillis() - shownAt
        shownFor = total
        handler.removeCallbacks(tick)
        handler.postDelayed(tick, (total - elapsed).coerceAtLeast(0L))
    }

    /** Verlässt man die App, kommen keine Ereignisse mehr; deshalb wird kurz nachgesehen. */
    private val watch = object : Runnable {
        override fun run() {
            val front = rootInActiveWindow?.packageName?.toString()
            misses = when {
                targetRoot() != null -> 0
                front == null -> misses + 1 // Kurz kein Fenster heißt nicht, dass die App weg ist.
                front == SYSTEM_UI -> misses + 1 // Benachrichtigungen angesehen: Lesestelle behalten.
                else -> misses + MAX_MISSES / 2
            }
            if (misses > 0 && front != null && playing) pause()
            if (misses >= MAX_MISSES) closePanel() else handler.postDelayed(this, 1000)
        }
    }

    private fun startWatch() {
        misses = 0
        handler.removeCallbacks(watch)
        handler.postDelayed(watch, 1000)
    }

    // --- Letzte Lesestelle ---

    private fun progressKey(pkg: String?): String? = pkg?.let { KEY_PROGRESS + it }

    private fun savedAnchor(pkg: String?): ReadingAnchor? =
        progressKey(pkg)?.let { decodeAnchor(prefs.getString(it, null)) }

    /** Sichert die Lesestelle als Hash der Oración bis zum angezeigten Wort, nie als Text. */
    private fun persistProgress(force: Boolean = false) {
        val key = progressKey(readingPackage) ?: return
        if (shownStart < 0 || shownEnd <= shownStart || shownEnd > words.size) return
        val last = shownEnd - 1
        val anchor = anchorAt(words, sentenceStart(words, last), last + 1) ?: return
        if (anchor == persistedAnchor) return
        val now = SystemClock.uptimeMillis()
        if (!force && now - persistedAt < PROGRESS_INTERVAL_MS) return
        prefs.edit().putString(key, encodeAnchor(anchor)).apply()
        persistedAnchor = anchor
        persistedAt = now
    }

    private val findStep = Runnable { searchNext() }
    private val findBackStep = Runnable { scrollBackToTop() }

    /** Die App ist weiter oben als die letzte Lesestelle: nach ihr suchen, sonst oben beginnen. */
    private fun startFinding(saved: ReadingAnchor) {
        finding = true
        findAnchor = saved
        findSteps = 0
        findBack = 0
        findEmpty = 0
        playing = false
        handler.removeCallbacks(tick)
        wordView.showSentence(getString(R.string.finding_progress), 0)
        playButton.text = "▶\uFE0E"
        playButton.isEnabled = false
        playButton.alpha = 0.4f
        handler.removeCallbacks(findStep)
        handler.removeCallbacks(findBackStep)
        handler.post(findStep)
    }

    private fun searchNext() {
        if (!finding) return
        val saved = findAnchor
        val area = textArea()
        if (saved == null || area == null) return findFailed()
        if (appendUnread(area)) {
            findEmpty = 0
            val found = findAnchor(words, saved)
            if (found != null) return finishFinding(found)
        } else if (findSteps > 0 && ++findEmpty >= 2) {
            // Zweimal gescrollt und kein neuer Text: Seite zu Ende oder Text nicht lesbar.
            return findFailed()
        }
        if (findSteps >= MAX_FIND_SCROLLS || !area.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) {
            return findFailed()
        }
        findSteps++
        handler.postDelayed(findStep, SCROLL_SETTLE_MS)
    }

    private fun finishFinding(at: Int) {
        finding = false
        findAnchor = null
        handler.removeCallbacks(findStep)
        handler.removeCallbacks(findBackStep)
        reenablePlay()
        wordView.showSentence("", 0)
        index = sentenceStart(words, at)
        play()
    }

    private fun findFailed() {
        handler.removeCallbacks(findStep)
        findAnchor = null
        findBack = findSteps
        scrollBackToTop()
    }

    private fun scrollBackToTop() {
        if (!finding) return
        val area = textArea()
        if (findBack > 0 && area != null && area.performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)) {
            findBack--
            handler.postDelayed(findBackStep, SCROLL_SETTLE_MS)
            return
        }
        finishBackAtTop()
    }

    /** Nach erfolgloser Suche wieder oben beginnen; die alte Stelle ist dann überholt. */
    private fun finishBackAtTop() {
        finding = false
        findAnchor = null
        handler.removeCallbacks(findStep)
        handler.removeCallbacks(findBackStep)
        progressKey(readingPackage)?.let { prefs.edit().remove(it).apply() }
        lastVisible = emptyList()
        words.clear()
        index = 0
        atEnd = false
        loading = false
        emptyScrolls = 0
        val area = textArea()
        if (area == null || !appendUnread(area)) {
            closePanel()
            showHint(R.string.no_text)
            return
        }
        reenablePlay()
        wordView.showSentence("", 0)
        play()
    }

    private fun reenablePlay() {
        if (panel == null) return
        playButton.isEnabled = true
        playButton.alpha = 1f
    }

    // --- Fenster ---

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private fun background(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }

    @Suppress("DEPRECATION")
    private fun screenBounds(): Rect {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) return windowManager.currentWindowMetrics.bounds
        val size = Point().also(windowManager.defaultDisplay::getRealSize)
        return Rect(0, 0, size.x, size.y)
    }

    private fun overlayParams(width: Int, height: Int) = LayoutParams(
        width, height, LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT,
    ).apply { gravity = Gravity.TOP or Gravity.START }

    private fun showBubble() {
        hideHint()
        val size = dp(56)
        val screen = screenBounds()
        val params = overlayParams(size, size).apply {
            x = (prefs.getFloat("bubbleX", 1f) * (screen.width() - size)).toInt()
            y = (prefs.getFloat("bubbleY", 0.4f) * (screen.height() - size)).toInt()
        }
        val view = ImageView(this).apply {
            setImageResource(R.drawable.ic_app)
            alpha = 0.85f
            contentDescription = getString(R.string.start_reading)
        }
        view.setOnLongClickListener { showStartPicker(); true }
        dragOrTap(view, view, params, { startReading() }) {
            prefs.edit()
                .putFloat("bubbleX", (params.x.toFloat() / (screen.width() - size)).coerceIn(0f, 1f))
                .putFloat("bubbleY", (params.y.toFloat() / (screen.height() - size)).coerceIn(0f, 1f))
                .apply()
        }
        windowManager.addView(view, params)
        bubble = view
        startWatch()
    }

    /** Liegt anstelle der Blase über der App, bis die Startstelle angetippt ist. */
    private fun showStartPicker() {
        if (panel != null) return
        bubble?.let(::remove)
        val view = View(this).apply {
            setBackgroundColor(Color.argb(70, 0, 0, 0))
            contentDescription = getString(R.string.pick_start)
        }
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        var downX = 0f; var downY = 0f
        view.setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                downX = event.rawX; downY = event.rawY
            }
            if (event.actionMasked == MotionEvent.ACTION_UP && bubble === view) {
                remove(view)
                bubble = null
                showBubble()
                // Wischen bricht die Auswahl ab.
                val tapped = abs(event.rawX - downX) <= slop && abs(event.rawY - downY) <= slop
                if (tapped) startReading(Point(event.rawX.toInt(), event.rawY.toInt()))
            }
            true
        }
        windowManager.addView(view, overlayParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        bubble = view
        showHint(R.string.pick_start)
    }

    /** Ein Toast bliebe ab Android 13 unsichtbar, weil die App keine Benachrichtigungen schicken darf. */
    private fun showHint(text: Int) {
        hideHint()
        val view = TextView(this).apply {
            setText(text)
            textSize = 16f
            setTextColor(Color.WHITE)
            background = background(Color.rgb(24, 27, 36), 20)
            setPadding(dp(20), dp(12), dp(20), dp(12))
        }
        windowManager.addView(view, overlayParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = dp(64)
            flags = flags or LayoutParams.FLAG_NOT_TOUCHABLE
        })
        hint = view
        handler.postDelayed(hintTimeout, 3000)
    }

    private val hintTimeout = Runnable { hideHint() }

    private fun hideHint() {
        handler.removeCallbacks(hintTimeout)
        hint?.let(::remove)
        hint = null
    }

    /** Das Lesefenster bedeckt immer den ganzen Bildschirm. */
    private fun placePanel(params: LayoutParams) {
        params.width = LayoutParams.MATCH_PARENT
        params.height = LayoutParams.MATCH_PARENT
        params.x = 0
        params.y = 0
    }

    @Suppress("DEPRECATION")
    private fun showPanel() {
        val params = overlayParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT).also(::placePanel).apply {
            // Der Text kann aus einem geschützten Fenster stammen, etwa einem Inkognito-Tab.
            flags = flags or LayoutParams.FLAG_SECURE or LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                LayoutParams.FLAG_LAYOUT_NO_LIMITS or LayoutParams.FLAG_FULLSCREEN
            // Auch Status-, Navigationsleiste und Aussparungen überdecken.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                fitInsetsTypes = 0
                fitInsetsSides = 0
                layoutInDisplayCutoutMode = LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        panelOnlyViews.clear()
        rowOnlyViews.clear()
        wordView = WordView(this).apply {
            setReaderStyle(fontKey, fontSizeStep)
            setOnClickListener { if (playing) pause() else play() }
        }
        val reader = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val closeReaderButton = TextView(this).apply {
            setText(R.string.close)
            textSize = 15f
            gravity = Gravity.CENTER
            setTextColor(Color.LTGRAY)
            background = background(Color.rgb(38, 43, 56), 12)
            setPadding(dp(16), 0, dp(16), 0)
            contentDescription = getString(R.string.close)
            setOnClickListener { closePanel() }
        }
        val closeRow = LinearLayout(this).apply {
            gravity = Gravity.END
            setPadding(0, 0, 0, dp(4))
            addView(closeReaderButton, LinearLayout.LayoutParams(-2, dp(40)))
        }
        panelOnlyViews += closeRow
        reader.addView(closeRow, LinearLayout.LayoutParams(-1, -2))
        reader.addView(wordView, LinearLayout.LayoutParams(-1, 0, 1f))

        val modeRow = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, 0)
        }
        panelOnlyViews += modeRow
        fun modeButton(label: Int, description: Int, mode: ReadingMode) = TextView(this).apply {
            setText(label)
            textSize = 15f
            gravity = Gravity.CENTER
            contentDescription = getString(description)
            setOnClickListener { setMode(mode) }
            modeRow.addView(this, LinearLayout.LayoutParams(0, dp(44), 1f).apply {
                marginStart = dp(4)
                marginEnd = dp(4)
            })
        }
        wordModeButton = modeButton(R.string.mode_word, R.string.mode_word_description, ReadingMode.WORD)
        phraseModeButton = modeButton(R.string.mode_phrase, R.string.mode_phrase_description, ReadingMode.PHRASE)
        sentenceModeButton = modeButton(R.string.mode_sentence, R.string.mode_sentence_description, ReadingMode.SENTENCE)
        modeRow.addView(TextView(this).apply {
            text = "Aa"
            textSize = 17f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = background(Color.rgb(38, 43, 56), 12)
            contentDescription = getString(R.string.font_description)
            setOnClickListener { openFontEditor() }
        }, LinearLayout.LayoutParams(dp(52), dp(44)).apply {
            marginStart = dp(4)
            marginEnd = dp(4)
        })
        reader.addView(modeRow, LinearLayout.LayoutParams(-1, -2))

        val row = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, 0)
        }
        fun button(label: String, description: Int, action: () -> Unit) = TextView(this).apply {
            text = label
            textSize = 22f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            contentDescription = getString(description)
            setOnClickListener { action() }
            row.addView(this, LinearLayout.LayoutParams(0, dp(56), 1f))
        }
        backButton = button("⏮\uFE0E", R.string.sentence_back, ::back)
        playButton = button("❚❚", R.string.play_pause) { if (playing) pause() else play() }
        val slowerButton = button("−", R.string.slower) { changeSpeed(-1) }
        speedLabel = TextView(this).apply {
            text = "$wpm"
            textSize = 18f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = background(Color.rgb(38, 43, 56), 10)
            contentDescription = getString(R.string.speed_description, wpm)
            setOnClickListener { editSpeed() }
            row.addView(this, LinearLayout.LayoutParams(0, dp(48), 1.3f))
        }
        val fasterButton = button("+", R.string.faster) { changeSpeed(+1) }
        toggleControlsButton = button("✕", R.string.show_controls) { toggleControls() }
        rowOnlyViews += listOf(backButton, slowerButton, speedLabel, fasterButton)
        reader.addView(row, LinearLayout.LayoutParams(-1, -2))
        readerView = reader

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(24, 27, 36))
            setPadding(dp(12), dp(16), dp(12), dp(12))
            addView(reader, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        styleModeButtons()
        controlsVisible = false
        applyControlsVisibility()
        windowManager.addView(container, params)
        hideSystemBars(container)
        panel = container
        panelParams = params
        startWatch()
    }

    /** Zeigt beim Lesen nur Pause und das Schaltfeld; der Rest erscheint auf Tippen auf das ✕. */
    private fun toggleControls() {
        controlsVisible = !controlsVisible
        applyControlsVisibility()
    }

    private fun applyControlsVisibility() {
        if (!::toggleControlsButton.isInitialized) return
        panelOnlyViews.forEach { it.visibility = if (controlsVisible) View.VISIBLE else View.GONE }
        // Die unsichtbaren Schaltflächen behalten ihren Platz, damit Pause und ✕ nicht springen.
        rowOnlyViews.forEach { it.visibility = if (controlsVisible) View.VISIBLE else View.INVISIBLE }
        toggleControlsButton.background =
            if (controlsVisible) null else background(Color.argb(150, 18, 21, 29), 14)
        playButton.background =
            if (controlsVisible) null else background(Color.argb(150, 18, 21, 29), 14)
        val iconColor = if (controlsVisible) Color.WHITE else Color.argb(190, 218, 222, 230)
        toggleControlsButton.setTextColor(iconColor)
        playButton.setTextColor(iconColor)
        toggleControlsButton.contentDescription =
            getString(if (controlsVisible) R.string.hide_controls else R.string.show_controls)
    }

    /** Blendet Status- und Navigationsleiste auch im Overlay-Fenster aus. */
    @Suppress("DEPRECATION")
    private fun hideSystemBars(view: View) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            view.post {
                view.windowInsetsController?.let { controller ->
                    controller.hide(WindowInsets.Type.systemBars())
                    controller.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                }
            }
        } else {
            view.systemUiVisibility = (View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY)
        }
    }

    private fun styleModeButtons() {
        fun style(button: TextView, active: Boolean) {
            button.background = background(if (active) WordView.ACCENT else Color.rgb(38, 43, 56), 12)
            button.setTextColor(if (active) Color.rgb(24, 27, 36) else Color.LTGRAY)
        }
        style(wordModeButton, readingMode == ReadingMode.WORD)
        style(phraseModeButton, readingMode == ReadingMode.PHRASE)
        style(sentenceModeButton, readingMode == ReadingMode.SENTENCE)
        backButton.contentDescription = getString(
            when (readingMode) {
                ReadingMode.WORD -> R.string.sentence_back
                ReadingMode.PHRASE -> R.string.phrase_back
                ReadingMode.SENTENCE -> R.string.sentence_back
            },
        )
    }

    // --- Schrift und Größe ---

    private fun openFontEditor() {
        val container = panel ?: return
        if (editingSpeed || editingFont || finding) return
        resumeAfterEdit = playing
        phraseWordsAtEdit = phraseWords
        pause()
        editingFont = true
        container.removeAllViews()
        container.addView(buildFontEditor(), LinearLayout.LayoutParams(-1, -1))
    }

    private fun applyReaderStyle() {
        wordView.setReaderStyle(fontKey, fontSizeStep)
    }

    private fun buildFontEditor(): LinearLayout {
        val editor = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(12), dp(8), dp(8))
        }
        editor.addView(TextView(this).apply {
            setText(R.string.font_title)
            textSize = 20f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
        }, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = dp(4)
            bottomMargin = dp(8)
        })

        // Jede Schrift zeigt sich selbst, damit man die Wirkung vor der Wahl sieht.
        val sample = getString(R.string.font_sample)
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val rows = mutableListOf<Pair<String, TextView>>()
        fun paintSelection() {
            for ((key, view) in rows) {
                val active = key == fontKey
                view.background = background(if (active) Color.rgb(38, 43, 56) else Color.TRANSPARENT, 12)
                view.setTextColor(if (active) WordView.ACCENT else Color.WHITE)
            }
        }
        for (option in READER_FONTS) {
            val label = if (option.key == FONT_SYSTEM) getString(R.string.font_system) else option.name
            val row = TextView(this).apply {
                text = "$label\n$sample"
                textSize = 18f
                setLineSpacing(0f, 1.15f)
                setPadding(dp(14), dp(10), dp(14), dp(10))
                readerTypeface(this@ReaderService, option.key)?.let(::setTypeface)
                setOnClickListener {
                    fontKey = normalizeFontKey(option.key)
                    prefs.edit().putString("font", fontKey).apply()
                    applyReaderStyle()
                    paintSelection()
                }
            }
            rows += option.key to row
            list.addView(row, LinearLayout.LayoutParams(-1, -2).apply {
                topMargin = dp(3)
                bottomMargin = dp(3)
            })
        }
        paintSelection()
        editor.addView(ScrollView(this).apply { addView(list) }, LinearLayout.LayoutParams(-1, 0, 1f))

        editor.addView(TextView(this).apply {
            setText(R.string.font_size)
            textSize = 15f
            gravity = Gravity.CENTER
            setTextColor(Color.LTGRAY)
        }, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = dp(10)
            bottomMargin = dp(6)
        })
        val sizeRow = LinearLayout(this).apply { gravity = Gravity.CENTER }
        val sizeButtons = mutableListOf<TextView>()
        fun paintSizes() {
            sizeButtons.forEachIndexed { step, view ->
                val active = step == fontSizeStep
                view.background = background(if (active) WordView.ACCENT else Color.rgb(38, 43, 56), 12)
                view.setTextColor(if (active) Color.rgb(24, 27, 36) else Color.LTGRAY)
            }
        }
        listOf(R.string.size_normal, R.string.size_large, R.string.size_xlarge).forEachIndexed { step, label ->
            val view = TextView(this).apply {
                setText(label)
                textSize = 15f
                gravity = Gravity.CENTER
                setOnClickListener {
                    fontSizeStep = clampFontSizeStep(step)
                    prefs.edit().putInt("fontSize", fontSizeStep).apply()
                    applyReaderStyle()
                    paintSizes()
                }
            }
            sizeButtons += view
            sizeRow.addView(view, LinearLayout.LayoutParams(0, dp(46), 1f).apply {
                marginStart = dp(4)
                marginEnd = dp(4)
            })
        }
        paintSizes()
        editor.addView(sizeRow, LinearLayout.LayoutParams(-1, -2))

        // Maximale Wörter pro Satzteil im Frase-Modus; längere natürliche Phrasen werden gleichmäßig geteilt.
        editor.addView(TextView(this).apply {
            setText(R.string.phrase_words_title)
            textSize = 15f
            gravity = Gravity.CENTER
            setTextColor(Color.LTGRAY)
        }, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = dp(10)
            bottomMargin = dp(2)
        })
        val phraseWordsLabel = TextView(this).apply {
            textSize = 15f
            gravity = Gravity.END
            setTextColor(Color.WHITE)
            text = phraseWordsText(phraseWords)
        }
        val phraseWordsBar = SeekBar(this).apply {
            max = MAX_PHRASE_WORDS - MIN_PHRASE_WORDS
            progress = clampPhraseWords(phraseWords) - MIN_PHRASE_WORDS
            contentDescription = getString(R.string.phrase_words_title)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, value: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    phraseWords = clampPhraseWords(value + MIN_PHRASE_WORDS)
                    phraseWordsLabel.text = phraseWordsText(phraseWords)
                    prefs.edit().putInt("phraseWords", phraseWords).apply()
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
                override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
            })
        }
        val phraseWordsRow = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(phraseWordsBar, LinearLayout.LayoutParams(0, dp(40), 1f))
            addView(phraseWordsLabel, LinearLayout.LayoutParams(dp(110), -2))
        }
        editor.addView(phraseWordsRow, LinearLayout.LayoutParams(-1, -2))
        editor.addView(TextView(this).apply {
            setText(R.string.phrase_words_hint)
            textSize = 12f
            gravity = Gravity.CENTER
            setTextColor(Color.LTGRAY)
        }, LinearLayout.LayoutParams(-1, -2))

        // Übergang zwischen Blöcken in den Modi Frase und Oración; 0 ms bedeutet sofort.
        editor.addView(TextView(this).apply {
            setText(R.string.transition_title)
            textSize = 15f
            gravity = Gravity.CENTER
            setTextColor(Color.LTGRAY)
        }, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = dp(10)
            bottomMargin = dp(2)
        })
        val transitionLabel = TextView(this).apply {
            textSize = 15f
            gravity = Gravity.END
            setTextColor(Color.WHITE)
            text = transitionText(transitionMs)
        }
        val transitionBar = SeekBar(this).apply {
            max = MAX_TRANSITION_MS / TRANSITION_STEP_MS
            progress = clampTransitionMs(transitionMs) / TRANSITION_STEP_MS
            contentDescription = getString(R.string.transition_title)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, value: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    transitionMs = clampTransitionMs(value * TRANSITION_STEP_MS)
                    transitionLabel.text = transitionText(transitionMs)
                    prefs.edit().putInt("transitionMs", transitionMs).apply()
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
                override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
            })
        }
        val transitionRow = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(transitionBar, LinearLayout.LayoutParams(0, dp(40), 1f))
            addView(transitionLabel, LinearLayout.LayoutParams(dp(96), -2))
        }
        editor.addView(transitionRow, LinearLayout.LayoutParams(-1, -2))
        editor.addView(TextView(this).apply {
            setText(R.string.transition_hint)
            textSize = 12f
            gravity = Gravity.CENTER
            setTextColor(Color.LTGRAY)
        }, LinearLayout.LayoutParams(-1, -2))

        editor.addView(TextView(this).apply {
            setText(R.string.font_back)
            textSize = 16f
            gravity = Gravity.CENTER
            setTextColor(Color.LTGRAY)
            contentDescription = getString(R.string.font_back)
            setOnClickListener { closeFontEditor() }
        }, LinearLayout.LayoutParams(-1, dp(52)).apply { topMargin = dp(8) })
        return editor
    }

    private fun transitionText(ms: Int): String =
        if (ms <= 0) getString(R.string.transition_instant) else getString(R.string.transition_ms, ms)

    private fun phraseWordsText(words: Int): String = getString(R.string.phrase_words_value, words)

    private fun closeFontEditor() {
        if (!editingFont) return
        editingFont = false
        val resume = resumeAfterEdit
        resumeAfterEdit = false
        val container = panel ?: return
        if (phraseWordsAtEdit != phraseWords && readingMode == ReadingMode.PHRASE && words.isNotEmpty() && !atEnd) {
            // Mit neuem Maximum den Satzteil neu bestimmen, in dem das zuletzt Gelesene liegt.
            index = phraseStart(words, (index - 1).coerceAtLeast(0), phraseWords)
            if (!resume) showBlockAt(index)
        }
        container.removeAllViews()
        container.addView(readerView, LinearLayout.LayoutParams(-1, -1))
        if (resume) play()
    }

    // --- Geschwindigkeit von Hand eingeben ---

    /**
     * Eigener Ziffernblock statt der Systemtastatur: Die Tastatur liegt hinter einem
     * Bedienungshilfen-Fenster und wäre im Vollbild nicht zu sehen.
     */
    private fun editSpeed() {
        val container = panel ?: return
        if (editingSpeed || editingFont || finding) return
        resumeAfterEdit = playing
        pause()
        editingSpeed = true
        speedEntry = ""
        container.removeAllViews()
        container.addView(buildSpeedEditor(), LinearLayout.LayoutParams(-1, -1))
    }

    private fun buildSpeedEditor(): LinearLayout {
        val editor = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(0, dp(16), 0, dp(8))
            addView(TextView(this@ReaderService).apply {
                setText(R.string.speed_title)
                textSize = 20f
                gravity = Gravity.CENTER
                setTextColor(Color.WHITE)
            }, LinearLayout.LayoutParams(-1, -2))
            speedDisplay = TextView(this@ReaderService).apply {
                textSize = 64f
                gravity = Gravity.CENTER
                setTextColor(Color.WHITE)
                setTypeface(typeface, Typeface.BOLD)
            }
            addView(speedDisplay, LinearLayout.LayoutParams(-1, -2))
            speedMessage = TextView(this@ReaderService).apply {
                textSize = 16f
                gravity = Gravity.CENTER
                setTextColor(Color.LTGRAY)
            }
            addView(speedMessage, LinearLayout.LayoutParams(-1, -2))
        }
        editor.addView(header, LinearLayout.LayoutParams(-1, 0, 1f))

        fun key(label: String, size: Float, action: () -> Unit) = TextView(this@ReaderService).apply {
            text = label
            textSize = size
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = background(Color.rgb(38, 43, 56), 14)
            setOnClickListener { action() }
        }
        fun addRow(vararg keys: TextView) {
            val row = LinearLayout(this@ReaderService)
            for (key in keys) row.addView(key, LinearLayout.LayoutParams(0, dp(64), 1f).apply {
                marginStart = dp(4)
                marginEnd = dp(4)
                topMargin = dp(4)
                bottomMargin = dp(4)
            })
            editor.addView(row, LinearLayout.LayoutParams(-1, -2))
        }
        addRow(
            key("1", 26f) { pressSpeedDigit("1") },
            key("2", 26f) { pressSpeedDigit("2") },
            key("3", 26f) { pressSpeedDigit("3") },
        )
        addRow(
            key("4", 26f) { pressSpeedDigit("4") },
            key("5", 26f) { pressSpeedDigit("5") },
            key("6", 26f) { pressSpeedDigit("6") },
        )
        addRow(
            key("7", 26f) { pressSpeedDigit("7") },
            key("8", 26f) { pressSpeedDigit("8") },
            key("9", 26f) { pressSpeedDigit("9") },
        )
        val delete = key("⌫\uFE0E", 24f, ::eraseSpeedDigit).apply { contentDescription = getString(R.string.speed_delete) }
        val ok = key(getString(R.string.speed_ok), 20f, ::confirmSpeed).apply { setTextColor(WordView.ACCENT) }
        addRow(delete, key("0", 26f) { pressSpeedDigit("0") }, ok)
        editor.addView(TextView(this).apply {
            setText(R.string.speed_cancel)
            textSize = 16f
            gravity = Gravity.CENTER
            setTextColor(Color.LTGRAY)
            contentDescription = getString(R.string.speed_cancel)
            setOnClickListener { closeSpeedEditor() }
        }, LinearLayout.LayoutParams(-1, dp(52)).apply { topMargin = dp(8) })
        refreshSpeedDisplay()
        return editor
    }

    private fun refreshSpeedDisplay() {
        speedDisplay.text = speedEntry.ifEmpty { "$wpm" }
        speedDisplay.alpha = if (speedEntry.isEmpty()) 0.4f else 1f
        speedMessage.setText(R.string.speed_hint)
        speedMessage.setTextColor(Color.LTGRAY)
    }

    private fun pressSpeedDigit(digit: String) {
        if (speedEntry.length >= 4) return
        if (speedEntry.isEmpty() && digit == "0") return
        speedEntry += digit
        refreshSpeedDisplay()
    }

    private fun eraseSpeedDigit() {
        speedEntry = speedEntry.dropLast(1)
        refreshSpeedDisplay()
    }

    private fun confirmSpeed() {
        // Ohne Eingabe bleibt die bisherige Geschwindigkeit.
        if (speedEntry.isEmpty()) {
            closeSpeedEditor()
            return
        }
        val value = speedEntry.toIntOrNull()
        if (value == null || value !in MIN_WPM..MAX_WPM) {
            speedMessage.setText(R.string.speed_invalid)
            speedMessage.setTextColor(WordView.ACCENT)
            return
        }
        closeSpeedEditor(value)
    }

    private fun closeSpeedEditor(value: Int? = null) {
        if (!editingSpeed) return
        editingSpeed = false
        speedEntry = ""
        val resume = resumeAfterEdit
        resumeAfterEdit = false
        if (value != null) setSpeed(value)
        val container = panel ?: return
        container.removeAllViews()
        container.addView(readerView, LinearLayout.LayoutParams(-1, -1))
        if (resume) play()
    }

    private fun closePanel() {
        hideAll()
        showBubbleIfReadable()
    }

    private fun hideAll() {
        pause()
        handler.removeCallbacksAndMessages(null)
        bubble?.let(::remove)
        panel?.let(::remove)
        bubble = null
        panel = null
        editingSpeed = false
        editingFont = false
        resumeAfterEdit = false
        speedEntry = ""
        finding = false
        findAnchor = null
        shownStart = -1
        shownEnd = -1
        hideHint()
        lastVisible = emptyList()
        words.clear()
    }

    private fun remove(view: View) = windowManager.removeView(view)

    private fun dragOrTap(handle: View, window: View, params: LayoutParams, onTap: () -> Unit, onMoved: () -> Unit) {
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        var downX = 0f; var downY = 0f; var startX = 0; var startY = 0; var dragging = false
        handle.setOnClickListener { onTap() }
        var held = false
        val longPress = Runnable {
            held = true
            handle.performLongClick()
        }
        handle.setOnTouchListener { view, event ->
            val dx = event.rawX - downX
            val dy = event.rawY - downY
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX; downY = event.rawY
                    startX = params.x; startY = params.y
                    dragging = false
                    held = false
                    if (handle.isLongClickable) handler.postDelayed(longPress, ViewConfiguration.getLongPressTimeout().toLong())
                }
                MotionEvent.ACTION_MOVE -> {
                    if (abs(dx) > slop || abs(dy) > slop) {
                        dragging = true
                        handler.removeCallbacks(longPress)
                    }
                    if (dragging) {
                        val screen = screenBounds()
                        params.x = (startX + dx.toInt()).coerceIn(0, (screen.width() - window.width).coerceAtLeast(0))
                        params.y = (startY + dy.toInt()).coerceIn(0, (screen.height() - window.height).coerceAtLeast(0))
                        windowManager.updateViewLayout(window, params)
                    }
                }
                MotionEvent.ACTION_UP -> {
                    handler.removeCallbacks(longPress)
                    // Ist die App gerade beschäftigt, kommt das Loslassen vor dem fälligen longPress an.
                    val long = handle.isLongClickable && event.eventTime - event.downTime >= ViewConfiguration.getLongPressTimeout()
                    if (dragging) onMoved() else if (!held) { if (long) longPress.run() else view.performClick() }
                }
                MotionEvent.ACTION_CANCEL -> handler.removeCallbacks(longPress)
            }
            true
        }
    }
}
