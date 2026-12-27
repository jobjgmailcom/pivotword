package io.github.lbruegg.pivotword

import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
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
import android.widget.Toast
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

    private fun visibleFragments(area: AccessibilityNodeInfo): List<Fragment> {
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
            // Browser melden auch Text außerhalb des Bildschirms als sichtbar, aber ohne Höhe.
            if (bounds.intersect(areaBounds) && bounds.height() > 1) {
                found += Fragment(text, bounds.left, bounds.top, bounds.right, bounds.bottom)
            }
        }
        visit(area)
        return found
    }

    /** Übernimmt, was auf dem Bildschirm neu ist. Falsch, wenn es nichts Neues gab. */
    private fun appendUnread(area: AccessibilityNodeInfo): Boolean {
        val visible = visibleFragments(area)
        if (visible.isEmpty()) return false
        val new = unreadFragments(lastVisible, visible)
        lastVisible = visible
        words += toWords(new)
        return new.isNotEmpty()
    }

    // --- Ablauf ---

    private fun startReading() {
        lastVisible = emptyList()
        words.clear()
        index = 0
        atEnd = false
        loading = false
        emptyScrolls = 0
        val area = textArea()
        if (area == null || !appendUnread(area)) {
            Toast.makeText(this, R.string.no_text, Toast.LENGTH_SHORT).show()
            return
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

    private fun overlayParams(width: Int, height: Int) = LayoutParams(
        width, height, LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT,
    ).apply { gravity = Gravity.TOP or Gravity.START }

    private fun showBubble() {
        val size = dp(56)
        val screen = windowManager.currentWindowMetrics.bounds
        val params = overlayParams(size, size).apply {
            x = (prefs.getFloat("bubbleX", 1f) * (screen.width() - size)).toInt()
            y = (prefs.getFloat("bubbleY", 0.4f) * (screen.height() - size)).toInt()
        }
        val view = ImageView(this).apply {
            setImageResource(R.drawable.ic_app)
            alpha = 0.85f
            contentDescription = getString(R.string.start_reading)
        }
        dragOrTap(view, view, params, ::startReading) {
            prefs.edit()
                .putFloat("bubbleX", (params.x.toFloat() / (screen.width() - size)).coerceIn(0f, 1f))
                .putFloat("bubbleY", (params.y.toFloat() / (screen.height() - size)).coerceIn(0f, 1f))
                .apply()
        }
        windowManager.addView(view, params)
        bubble = view
        startWatch()
    }

    private fun placePanel(params: LayoutParams) {
        val screen = windowManager.currentWindowMetrics.bounds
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
        lastVisible = emptyList()
        words.clear()
    }

    private fun remove(view: View) = windowManager.removeView(view)

    private fun dragOrTap(handle: View, window: View, params: LayoutParams, onTap: () -> Unit, onMoved: () -> Unit) {
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        var downX = 0f; var downY = 0f; var startX = 0; var startY = 0; var dragging = false
        handle.setOnClickListener { onTap() }
        handle.setOnTouchListener { view, event ->
            val dx = event.rawX - downX
            val dy = event.rawY - downY
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX; downY = event.rawY
                    startX = params.x; startY = params.y
                    dragging = false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (abs(dx) > slop || abs(dy) > slop) dragging = true
                    if (dragging) {
                        val screen = windowManager.currentWindowMetrics.bounds
                        params.x = (startX + dx.toInt()).coerceIn(0, (screen.width() - window.width).coerceAtLeast(0))
                        params.y = (startY + dy.toInt()).coerceIn(0, (screen.height() - window.height).coerceAtLeast(0))
                        windowManager.updateViewLayout(window, params)
                    }
                }
                MotionEvent.ACTION_UP -> if (dragging) onMoved() else view.performClick()
            }
            true
        }
    }
}
