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
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs

private const val PREFETCH_WORDS = 25
private const val SCROLL_SETTLE_MS = 700L
private const val MAX_EMPTY_SCROLLS = 8
private const val MAX_MISSES = 6
private const val SYSTEM_UI = "com.android.systemui"

/** Beschriftungen von Bedienelementen und Dateinamen von Bildern sind kein Lesetext. */
private val SKIPPED_CLASSES = setOf("android.widget.Button", "android.widget.Image")

class ReaderService : AccessibilityService() {
    private val handler = Handler(Looper.getMainLooper())
    private val prefs by lazy { readerPrefs(this) }
    private val windowManager by lazy { getSystemService(WindowManager::class.java) }

    private var bubble: View? = null
    private var panel: View? = null
    private var hint: View? = null
    private var panelParams: LayoutParams? = null
    private lateinit var wordView: WordView
    private lateinit var playButton: TextView
    private lateinit var speedLabel: TextView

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

    override fun onServiceConnected() {
        wpm = prefs.getInt("wpm", 250)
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
        panel?.let { windowManager.updateViewLayout(it, panelParams?.also(::placePanel)) }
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

    /** Beginnt oben auf dem Bildschirm oder, falls angegeben, beim Satz an dieser Stelle. */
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
        val area = textArea()
        val nodes = mutableListOf<AccessibilityNodeInfo>()
        if (area == null || !appendUnread(area, nodes)) {
            showHint(R.string.no_text)
            return
        }
        if (at != null) {
            val hit = fragmentAt(lastVisible, at.x, at.y)
            val fragment = lastVisible[hit]
            val offset = letterAt(nodes[hit], fragment.text.length, at) ?: estimatedOffset(fragment, at.x, at.y)
            index = sentenceAt(lastVisible, hit, offset)
        }
        readingPackage = area.packageName?.toString()
        bubble?.let(::remove)
        bubble = null
        showPanel()
        play()
    }

    private fun play() {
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
        if (panel == null) return
        playButton.text = "▶\uFE0E"
        panel?.keepScreenOn = false
    }

    private val tick = object : Runnable {
        override fun run() {
            if (!playing) return
            val word = words.getOrNull(index)
            if (word != null) {
                index++
                wordView.word = word.text
                handler.postDelayed(this, delayMs(word, wpm))
            }
            // Das Auslesen dauert länger als ein Wort und fällt deshalb möglichst in eine Satzpause.
            val left = words.size - index
            if (left <= PREFETCH_WORDS && (left <= PREFETCH_WORDS / 3 || word != null && endsSentence(word))) loadMore()
            if (word != null) return
            if (atEnd && index >= words.size) {
                wordView.word = getString(R.string.end)
                pause()
            } else {
                handler.postDelayed(this, 100)
            }
        }
    }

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
        if (words.isEmpty()) return
        // index zeigt auf das nächste Wort, angezeigt wird index - 1.
        index = previousSentence(words, (index - 1).coerceAtLeast(0))
        if (playing) play() else wordView.word = words[index++].text
    }

    private fun changeSpeed(by: Int) {
        wpm = (wpm + by).coerceIn(100, 1000)
        prefs.edit().putInt("wpm", wpm).apply()
        speedLabel.text = "$wpm"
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

    private fun placePanel(params: LayoutParams) {
        val screen = screenBounds()
        params.width = minOf(screen.width() - dp(24), dp(640))
        params.x = (screen.width() - params.width) / 2
        params.y = screen.height() / 4
    }

    private fun showPanel() {
        val params = overlayParams(0, LayoutParams.WRAP_CONTENT).also(::placePanel)
        // Der Text kann aus einem geschützten Fenster stammen, etwa einem Inkognito-Tab.
        params.flags = params.flags or LayoutParams.FLAG_SECURE
        wordView = WordView(this)
        val view = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = background(Color.rgb(24, 27, 36), 20)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            addView(wordView, LinearLayout.LayoutParams(-1, dp(130)))
        }
        val row = LinearLayout(this).apply { gravity = Gravity.CENTER }
        fun button(label: String, description: Int, action: () -> Unit) = TextView(this).apply {
            text = label
            textSize = 22f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            contentDescription = getString(description)
            setOnClickListener { action() }
            row.addView(this, LinearLayout.LayoutParams(0, dp(52), 1f))
        }
        button("⏮\uFE0E", R.string.sentence_back, ::back)
        playButton = button("❚❚", R.string.play_pause) { if (playing) pause() else play() }
        button("−", R.string.slower) { changeSpeed(-25) }
        speedLabel = TextView(this).apply {
            text = "$wpm"
            textSize = 18f
            gravity = Gravity.CENTER
            setTextColor(Color.LTGRAY)
            row.addView(this, LinearLayout.LayoutParams(0, dp(52), 1f))
        }
        button("+", R.string.faster) { changeSpeed(25) }
        button("✕", R.string.close, ::closePanel)
        view.addView(row, LinearLayout.LayoutParams(-1, -2))
        dragOrTap(wordView, view, params, { if (playing) pause() else play() }) {}
        windowManager.addView(view, params)
        panel = view
        panelParams = params
        startWatch()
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
