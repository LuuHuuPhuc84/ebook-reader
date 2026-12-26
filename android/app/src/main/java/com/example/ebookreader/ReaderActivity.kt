package com.example.ebookreader

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.res.ColorStateList
import android.graphics.Color
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.view.ActionMode
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.text.Editable
import android.text.TextWatcher
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.example.ebookreader.data.BookRepository
import com.example.ebookreader.data.ReaderPrefsStore
import com.example.ebookreader.model.BookDocument
import com.example.ebookreader.model.BookItem
import com.example.ebookreader.model.BookmarkItem
import com.example.ebookreader.model.ReaderFont
import com.example.ebookreader.model.ReaderPrefs
import com.example.ebookreader.model.ReaderTheme
import com.example.ebookreader.model.ScrollMode
import com.example.ebookreader.parser.BookOpener
import com.example.ebookreader.reader.ReaderChromeHelper
import com.example.ebookreader.reader.ReaderHtmlBuilder
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.tabs.TabLayout
import java.io.ByteArrayInputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors
import kotlin.math.abs

class ReaderActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_BOOK_ID = "extra_book_id"
        private const val VIRTUAL_HOST = "book.local"
    }

    private lateinit var repo: BookRepository
    private lateinit var prefsStore: ReaderPrefsStore
    private lateinit var prefs: ReaderPrefs

    private var bookItem: BookItem? = null
    private var document: BookDocument? = null
    private var bookmarks: MutableList<BookmarkItem> = mutableListOf()

    private var currentChapter = 0
    private var currentFraction = 0f
    private var currentSnippet = ""
    private var pendingScrollFraction = 0f
    private var pendingSnippet = ""
    private var pendingHighlight: String? = null
    private var pendingFragment: String? = null
    private var overlayVisible = false
    private var allowEdgeSelection = false

    private lateinit var readerRoot: FrameLayout
    private lateinit var webView: WebView
    private lateinit var readerFooter: LinearLayout
    private lateinit var tvFooterChapter: TextView
    private lateinit var tvFooterProgress: TextView
    private lateinit var tvFooterTime: TextView
    private lateinit var readerLoading: ProgressBar
    private lateinit var dimOverlay: View
    private lateinit var brightnessHud: LinearLayout
    private lateinit var tvBrightnessText: TextView
    private lateinit var tvHudSubtitle: TextView
    private lateinit var pbBrightness: ProgressBar
    private lateinit var topBar: LinearLayout
    private lateinit var bottomBar: LinearLayout
    private lateinit var btnBack: ImageButton
    private lateinit var tvBookTitle: TextView
    private lateinit var btnTts: ImageButton
    private lateinit var btnSearchBook: ImageButton
    private lateinit var btnBookmark: ImageButton
    private lateinit var btnToc: ImageButton
    private lateinit var btnPrevChapter: ImageButton
    private lateinit var btnNextChapter: ImageButton
    private lateinit var seekChapter: SeekBar
    private lateinit var tvBottomInfo: TextView
    private lateinit var btnAutoScroll: TextView
    private lateinit var btnSettings: TextView

    // Reading stats
    private var sessionStartMs = 0L

    // TTS (Nghe sách offline)
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var ttsPlaying = false
    private var ttsSpeed = 1.0f
    private var ttsQueue: MutableList<String> = mutableListOf()
    private var audioManager: AudioManager? = null
    private var audioFocusReq: AudioFocusRequest? = null
    private var noisyReceiverRegistered = false
    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY && ttsPlaying) {
                stopTts()
                Toast.makeText(this@ReaderActivity, getString(R.string.tts_noisy_stop), Toast.LENGTH_SHORT).show()
            }
        }
    }
    private val audioFocusListener = AudioManager.OnAudioFocusChangeListener { focus ->
        when (focus) {
            AudioManager.AUDIOFOCUS_LOSS,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                if (ttsPlaying) {
                    stopTts()
                    Toast.makeText(this@ReaderActivity, getString(R.string.tts_focus_stop), Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
    private var sleepTimerMinutes = 0
    private val sleepTimerRunnable = Runnable {
        if (ttsPlaying) {
            stopTts()
            Toast.makeText(this, getString(R.string.tts_sleep_expired), Toast.LENGTH_LONG).show()
        }
        sleepTimerMinutes = 0
    }

    // Auto-scroll (0 = off, 1 = slow, 2 = medium, 3 = fast)
    private var autoScrollLevel = 0
    private val autoScrollRunnable = object : Runnable {
        override fun run() {
            if (autoScrollLevel == 0 || prefs.pagedMode) return
            val px = when (autoScrollLevel) {
                1 -> 1
                2 -> 2
                else -> 4
            }
            webView.scrollBy(0, px)
            mainHandler.postDelayed(this, 32L)
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()
    private val timeFormat = SimpleDateFormat("HH:mm", Locale.getDefault())

    // Touch / Brightness gesture state
    private var touchSlop = 16
    private var downX = 0f
    private var downY = 0f
    private var downTime = 0L
    private var lastY = 0f
    private var startBrightness = 0.5f
    private var isAdjustingBrightness = false
    private var longPressArmed = false
    private var movedTooFar = false
    private var pinchConsumed = false
    private var pinchStartFontSize = 18
    private var pinchAccumScale = 1f
    private lateinit var fontScaleDetector: ScaleGestureDetector
    private val hideBrightnessHudRunnable = Runnable { brightnessHud.visibility = View.GONE }
    private val longPressBrightnessRunnable = Runnable {
        if (!movedTooFar) {
            longPressArmed = true
            isAdjustingBrightness = true
            allowEdgeSelection = false
            startBrightness = effectiveBrightness()
            webView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            showBrightnessHud(startBrightness)
        }
    }
    private val longPressEdgeSelectRunnable = Runnable {
        if (!movedTooFar) {
            allowEdgeSelection = true
            webView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            webView.evaluateJavascript("if (window.__setSelectable) window.__setSelectable(true);", null)
            Toast.makeText(this, getString(R.string.select_mode_on), Toast.LENGTH_SHORT).show()
        }
    }

    private val clockRunnable = object : Runnable {
        override fun run() {
            tvFooterTime.text = timeFormat.format(Date())
            mainHandler.postDelayed(this, 30_000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_reader)

        repo = BookRepository(this)
        prefsStore = ReaderPrefsStore(this)
        prefs = prefsStore.load()
        ttsSpeed = prefs.ttsSpeed
        audioManager = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        fontScaleDetector = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                pinchConsumed = true
                isAdjustingBrightness = false
                longPressArmed = false
                mainHandler.removeCallbacks(longPressBrightnessRunnable)
                mainHandler.removeCallbacks(longPressEdgeSelectRunnable)
                brightnessHud.visibility = View.GONE
                pinchStartFontSize = prefs.fontSizeSp
                pinchAccumScale = 1f
                return true
            }

            override fun onScale(detector: ScaleGestureDetector): Boolean {
                pinchAccumScale *= detector.scaleFactor
                val target = (pinchStartFontSize * pinchAccumScale).toInt().coerceIn(14, 32)
                if (target != prefs.fontSizeSp) {
                    prefs = prefs.copy(fontSizeSp = target)
                    showFontSizeHud(target)
                }
                return true
            }

            override fun onScaleEnd(detector: ScaleGestureDetector) {
                if (prefs.fontSizeSp != pinchStartFontSize) {
                    prefsStore.save(prefs)
                    pendingSnippet = currentSnippet
                    loadChapter(currentChapter, currentFraction)
                }
                scheduleHideBrightnessHud()
            }
        })

        val bookId = intent.getStringExtra(EXTRA_BOOK_ID)
        val item = bookId?.let { repo.getBookById(it) }
        if (item == null || !File(item.filePath).exists()) {
            Toast.makeText(this, getString(R.string.book_not_found), Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        bookItem = item
        currentChapter = item.currentChapter
        currentFraction = item.scrollFraction
        currentSnippet = item.lastSnippet
        pendingScrollFraction = item.scrollFraction
        pendingSnippet = item.lastSnippet
        bookmarks = repo.loadBookmarks(item.id)

        bindViews()
        setupWebView()
        setupControls()
        applyWindowPrefs()
        applyThemeChrome()
        openBookAsync(item)
    }

    override fun onResume() {
        super.onResume()
        sessionStartMs = System.currentTimeMillis()
        mainHandler.post(clockRunnable)
        if (autoScrollLevel > 0) mainHandler.post(autoScrollRunnable)
    }

    override fun onPause() {
        mainHandler.removeCallbacks(clockRunnable)
        mainHandler.removeCallbacks(longPressBrightnessRunnable)
        mainHandler.removeCallbacks(autoScrollRunnable)
        saveProgress()
        super.onPause()
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        stopTts()
        tts?.shutdown()
        document?.close()
        executor.shutdownNow()
        webView.destroy()
        super.onDestroy()
    }

    private fun bindViews() {
        readerRoot = findViewById(R.id.readerRoot)
        webView = findViewById(R.id.webView)
        readerFooter = findViewById(R.id.readerFooter)
        tvFooterChapter = findViewById(R.id.tvFooterChapter)
        tvFooterProgress = findViewById(R.id.tvFooterProgress)
        tvFooterTime = findViewById(R.id.tvFooterTime)
        readerLoading = findViewById(R.id.readerLoading)
        dimOverlay = findViewById(R.id.dimOverlay)
        brightnessHud = findViewById(R.id.brightnessHud)
        tvBrightnessText = findViewById(R.id.tvBrightnessText)
        tvHudSubtitle = findViewById(R.id.tvHudSubtitle)
        pbBrightness = findViewById(R.id.pbBrightness)
        topBar = findViewById(R.id.topBar)
        bottomBar = findViewById(R.id.bottomBar)
        btnBack = findViewById(R.id.btnBack)
        tvBookTitle = findViewById(R.id.tvBookTitle)
        btnTts = findViewById(R.id.btnTts)
        btnSearchBook = findViewById(R.id.btnSearchBook)
        btnBookmark = findViewById(R.id.btnBookmark)
        btnToc = findViewById(R.id.btnToc)
        btnPrevChapter = findViewById(R.id.btnPrevChapter)
        btnNextChapter = findViewById(R.id.btnNextChapter)
        seekChapter = findViewById(R.id.seekChapter)
        tvBottomInfo = findViewById(R.id.tvBottomInfo)
        btnAutoScroll = findViewById(R.id.btnAutoScroll)
        btnSettings = findViewById(R.id.btnSettings)

        tvBookTitle.text = bookItem?.title.orEmpty()

        // Ensure overlay toolbars sit cleanly below the status bar & above the nav bar when visible
        ViewCompat.setOnApplyWindowInsetsListener(readerRoot) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            (topBar.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
                lp.topMargin = bars.top
                topBar.layoutParams = lp
            }
            (bottomBar.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
                lp.bottomMargin = bars.bottom
                bottomBar.layoutParams = lp
            }
            insets
        }
    }

    @SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
    private fun setupWebView() {
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = false
            allowFileAccess = false
            allowContentAccess = false
            builtInZoomControls = false
            displayZoomControls = false
            loadWithOverviewMode = false
            useWideViewPort = false
            textZoom = 100
        }
        webView.setBackgroundColor(Color.parseColor(prefs.theme.bgHex))
        webView.addJavascriptInterface(ReaderJsBridge(), "AndroidReader")

        webView.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                val uri = request?.url ?: return null
                if (!uri.host.equals(VIRTUAL_HOST, ignoreCase = true)) return null
                val doc = document ?: return null
                val path = uri.encodedPath?.trimStart('/').orEmpty()

                if (path == doc.getChapterPath(currentChapter) || path.equals(doc.getChapterPath(currentChapter), true)) {
                    val res = doc.getChapterResource(currentChapter) ?: return null
                    val injected = injectReaderStyles(String(res.bytes, Charsets.UTF_8))
                    return WebResourceResponse("text/html", "UTF-8", ByteArrayInputStream(injected.toByteArray(Charsets.UTF_8)))
                }

                val res = doc.getResource(path) ?: return null
                val encoding = if (res.mimeType.startsWith("text/") || res.mimeType.contains("xml")) "UTF-8" else null
                return WebResourceResponse(res.mimeType, encoding, ByteArrayInputStream(res.bytes))
            }

            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val uri = request?.url ?: return false
                val host = uri.host ?: return true
                if (!host.equals(VIRTUAL_HOST, ignoreCase = true)) return true
                val doc = document ?: return true
                val path = uri.encodedPath?.trimStart('/').orEmpty()
                val frag = uri.fragment?.takeIf { it.isNotBlank() }
                val targetIdx = if (path.isBlank()) currentChapter else doc.findChapterIndex(path)
                if (targetIdx >= 0) {
                    loadChapter(targetIdx, 0f, fragment = frag)
                    return true
                }
                return false
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                readerLoading.visibility = View.GONE
                val frag = pendingScrollFraction
                pendingScrollFraction = 0f
                val highlight = pendingHighlight
                pendingHighlight = null
                val anchor = pendingFragment
                pendingFragment = null
                val snippetToRestore = pendingSnippet
                pendingSnippet = ""

                val anchorEsc = (anchor ?: "").replace("\\", "\\\\").replace("'", "\\'")
                val snipEsc = snippetToRestore.replace("\\", "\\\\").replace("'", "\\'").replace("\n", " ")
                val js = buildString {
                    append("if (window.__readerInit) window.__readerInit(")
                    append(if (prefs.pagedMode) "true" else "false")
                    append(", ")
                    append(frag)
                    append(", '")
                    append(anchorEsc)
                    append("', '")
                    append(snipEsc)
                    append("');")
                    if (!highlight.isNullOrBlank()) {
                        val esc = highlight.replace("\\", "\\\\").replace("'", "\\'")
                        append(" if (window.__readerHighlight) window.__readerHighlight('$esc');")
                    }
                }
                webView.evaluateJavascript(js, null)
                updateBookmarkIcon()
                updateFooter()
            }
        }

        // Combined gesture handler:
        //  1. Left edge swipe UP/DOWN -> adjust brightness immediately
        //  2. Hold (~220ms) + swipe UP/DOWN anywhere -> adjust brightness
        //  3. In Paged mode, vertical swipe anywhere -> adjust brightness; horizontal swipe -> turn page
        //  4. Tap center -> toggle overlay toolbars; tap left/right -> turn page
        // Block Android text-selection ActionMode (Copy/Share) unless edge long-press enabled it
        webView.setOnLongClickListener { !allowEdgeSelection }
        webView.setOnTouchListener { _, ev -> handleReaderTouch(ev) }
    }

    override fun onActionModeStarted(mode: ActionMode?) {
        super.onActionModeStarted(mode)
        if (!allowEdgeSelection && !ttsPlaying) {
            mode?.finish()
        }
    }

    private fun handleReaderTouch(ev: MotionEvent): Boolean {
        val width = webView.width.coerceAtLeast(1)
        val height = webView.height.coerceAtLeast(1)
        fontScaleDetector.onTouchEvent(ev)

        // Immediately cancel brightness / copy / swipe the moment 2+ fingers touch the screen!
        if (ev.pointerCount >= 2 || ev.actionMasked == MotionEvent.ACTION_POINTER_DOWN) {
            pinchConsumed = true
            isAdjustingBrightness = false
            longPressArmed = false
            mainHandler.removeCallbacks(longPressBrightnessRunnable)
            mainHandler.removeCallbacks(longPressEdgeSelectRunnable)
            return true
        }
        if (pinchConsumed) {
            if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) {
                pinchConsumed = false
            }
            return true
        }

        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pinchConsumed = false
                downX = ev.x
                downY = ev.y
                lastY = ev.y
                downTime = ev.eventTime
                movedTooFar = false
                longPressArmed = false
                isAdjustingBrightness = false
                startBrightness = effectiveBrightness()
                mainHandler.removeCallbacks(longPressBrightnessRunnable)
                mainHandler.removeCallbacks(longPressEdgeSelectRunnable)
                val inCenter = ev.x in (width * 0.22f)..(width * 0.78f)
                if (inCenter) {
                    // Center hold -> brightness adjustment (never triggers Copy menu)
                    mainHandler.postDelayed(longPressBrightnessRunnable, 220L)
                } else {
                    // Edge hold -> unlock text selection / Copy; edge vertical swipe still adjusts brightness
                    mainHandler.postDelayed(longPressEdgeSelectRunnable, 360L)
                }
                return false
            }

            MotionEvent.ACTION_MOVE -> {
                val dx = ev.x - downX
                val dy = ev.y - downY
                if (abs(dx) > touchSlop || abs(dy) > touchSlop) {
                    movedTooFar = true
                    if (!longPressArmed) {
                        mainHandler.removeCallbacks(longPressBrightnessRunnable)
                        mainHandler.removeCallbacks(longPressEdgeSelectRunnable)
                    }
                }

                val startedOnLeftEdge = downX < width * 0.24f
                val isVerticalSwipe = abs(dy) > touchSlop && abs(dy) > abs(dx) * 1.15f

                // Activate immediate brightness gesture if on left edge OR in paged mode
                if (!isAdjustingBrightness && isVerticalSwipe && (startedOnLeftEdge || prefs.pagedMode)) {
                    isAdjustingBrightness = true
                    startBrightness = effectiveBrightness()
                    downY = ev.y
                }

                if (isAdjustingBrightness) {
                    val totalDy = downY - ev.y // positive when swiping UP (brighter), negative when swiping DOWN (dimmer)
                    val delta = totalDy / (height * 0.65f)
                    val next = (startBrightness + delta).coerceIn(0.01f, 1.0f)
                    applyBrightness(next, save = false)
                    showBrightnessHud(next)
                    lastY = ev.y
                    return true // consume event so WebView doesn't scroll while adjusting brightness
                }
                // Live finger-drag preview in horizontal paged mode
                if (prefs.pagedMode && abs(dx) > touchSlop && abs(dx) > abs(dy) * 1.15f) {
                    val density = resources.displayMetrics.density.coerceAtLeast(1f)
                    val dxCss = dx / density
                    webView.evaluateJavascript("if (window.__readerDrag) window.__readerDrag($dxCss);", null)
                }
                // Stop TTS when user manually swipes/scrolls to read elsewhere
                if (ttsPlaying && prefs.stopTtsOnSwipe && (abs(dy) > touchSlop * 2.5f || abs(dx) > touchSlop * 2.5f)) {
                    stopTts()
                    Toast.makeText(this, getString(R.string.tts_stopped_swipe), Toast.LENGTH_SHORT).show()
                }
                return false
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                mainHandler.removeCallbacks(longPressBrightnessRunnable)
                mainHandler.removeCallbacks(longPressEdgeSelectRunnable)
                if (isAdjustingBrightness) {
                    isAdjustingBrightness = false
                    longPressArmed = false
                    val currentB = effectiveBrightness()
                    applyBrightness(currentB, save = true)
                    scheduleHideBrightnessHud()
                    return true
                }

                val dx = ev.x - downX
                val dy = ev.y - downY
                val elapsed = ev.eventTime - downTime

                // Horizontal swipe left/right -> turn page in ALL reading modes!
                if (ev.actionMasked == MotionEvent.ACTION_UP &&
                    abs(dx) > width * 0.08f && abs(dx) > abs(dy) * 1.15f
                ) {
                    if (dx < 0) turnPageNext() else turnPagePrev()
                    return true
                }
                if (ev.actionMasked == MotionEvent.ACTION_UP && prefs.pagedMode && abs(dx) > touchSlop) {
                    webView.evaluateJavascript("if (window.__readerSnapBack) window.__readerSnapBack();", null)
                }

                // Clean tap: first check if tapping an <a> link inside the book (TOC/footnote!),
                // otherwise clear edge selection / turn page / toggle overlay
                if (ev.actionMasked == MotionEvent.ACTION_UP && elapsed < 320 && !movedTooFar) {
                    if (allowEdgeSelection) {
                        allowEdgeSelection = false
                        webView.evaluateJavascript("if (window.__setSelectable) window.__setSelectable(false);", null)
                        return true
                    }
                    val density = resources.displayMetrics.density.coerceAtLeast(1f)
                    val cssX = ev.x / density
                    val cssY = ev.y / density
                    val rx = ev.x / width
                    webView.evaluateJavascript(
                        "(function(){ var el = document.elementFromPoint($cssX, $cssY); var a = el && el.closest ? el.closest('a[href]') : null; return a ? a.href : ''; })()"
                    ) { result ->
                        val href = result?.trim('"')?.replace("\\/", "/")?.takeIf { it.isNotBlank() && it != "null" }
                        if (href != null) {
                            handleVirtualLink(href)
                        } else {
                            when {
                                rx < 0.28f -> turnPagePrev()
                                rx > 0.72f -> turnPageNext()
                                else -> toggleOverlay()
                            }
                        }
                    }
                    return true
                }
                return false
            }
        }
        return false
    }

    private fun setupControls() {
        btnBack.setOnClickListener {
            saveProgress()
            finish()
        }
        btnTts.setOnClickListener { toggleTts() }
        btnTts.setOnLongClickListener {
            showTtsSpeedDialog()
            true
        }
        btnSearchBook.setOnClickListener { showSearchDialog() }
        btnBookmark.setOnClickListener { toggleBookmark() }
        btnToc.setOnClickListener { showTocAndBookmarksSheet() }
        btnAutoScroll.setOnClickListener { cycleAutoScroll() }
        btnSettings.setOnClickListener { showSettingsSheet() }

        btnPrevChapter.setOnClickListener {
            if (currentChapter > 0) loadChapter(currentChapter - 1, 0f)
        }
        btnNextChapter.setOnClickListener {
            val count = document?.chapterCount ?: 1
            if (currentChapter < count - 1) loadChapter(currentChapter + 1, 0f)
        }

        seekChapter.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    val count = (document?.chapterCount ?: 1).coerceAtLeast(1)
                    tvBottomInfo.text = getString(R.string.chapter_of, progress + 1, count)
                }
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {
                val target = sb?.progress ?: return
                loadChapter(target, 0f)
            }
        })
    }

    private fun openBookAsync(item: BookItem) {
        readerLoading.visibility = View.VISIBLE
        executor.execute {
            try {
                val doc = BookOpener.open(File(item.filePath), item.format, item.title)
                runOnUiThread {
                    document = doc
                    currentChapter = currentChapter.coerceIn(0, (doc.chapterCount - 1).coerceAtLeast(0))
                    seekChapter.max = (doc.chapterCount - 1).coerceAtLeast(0)
                    seekChapter.progress = currentChapter
                    loadChapter(currentChapter, pendingScrollFraction)
                }
            } catch (e: Exception) {
                runOnUiThread {
                    readerLoading.visibility = View.GONE
                    Toast.makeText(this, getString(R.string.open_book_error, e.message ?: ""), Toast.LENGTH_LONG).show()
                    finish()
                }
            }
        }
    }

    private fun loadChapter(index: Int, startFraction: Float, highlight: String? = null, fragment: String? = null) {
        val doc = document ?: return
        val safe = index.coerceIn(0, (doc.chapterCount - 1).coerceAtLeast(0))
        currentChapter = safe
        currentFraction = startFraction.coerceIn(0f, 1f)
        pendingScrollFraction = currentFraction
        pendingHighlight = highlight
        pendingFragment = fragment
        allowEdgeSelection = false
        seekChapter.progress = safe
        readerLoading.visibility = View.VISIBLE
        val path = doc.getChapterPath(safe)
        val url = if (!fragment.isNullOrBlank()) "https://$VIRTUAL_HOST/$path#$fragment" else "https://$VIRTUAL_HOST/$path"
        webView.loadUrl(url)
        updateFooter()
        updateBookmarkIcon()
        saveProgress()
    }

    private fun turnPageNext() {
        webView.evaluateJavascript("window.__readerNextPage ? window.__readerNextPage() : true") { result ->
            if (result == "true") {
                val count = document?.chapterCount ?: 1
                if (currentChapter < count - 1) {
                    loadChapter(currentChapter + 1, 0f)
                } else {
                    Toast.makeText(this, getString(R.string.end_of_book), Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun turnPagePrev() {
        webView.evaluateJavascript("window.__readerPrevPage ? window.__readerPrevPage() : true") { result ->
            if (result == "true") {
                if (currentChapter > 0) {
                    loadChapter(currentChapter - 1, 0.99f)
                }
            }
        }
    }

    private fun handleVirtualLink(rawUrl: String) {
        try {
            val uri = android.net.Uri.parse(rawUrl)
            val host = uri.host ?: return
            if (!host.equals(VIRTUAL_HOST, ignoreCase = true)) return
            val doc = document ?: return
            val path = uri.encodedPath?.trimStart('/').orEmpty()
            val frag = uri.fragment?.takeIf { it.isNotBlank() }
            val targetIdx = if (path.isBlank()) currentChapter else doc.findChapterIndex(path)
            if (targetIdx >= 0) {
                loadChapter(targetIdx, 0f, fragment = frag)
            } else if (!frag.isNullOrBlank()) {
                loadChapter(currentChapter, 0f, fragment = frag)
            }
        } catch (_: Exception) {
        }
    }

    private fun toggleOverlay() {
        overlayVisible = !overlayVisible
        val vis = if (overlayVisible) View.VISIBLE else View.GONE
        topBar.visibility = vis
        bottomBar.visibility = vis
        applySystemBarsVisibility(show = overlayVisible)
    }

    private fun applySystemBarsVisibility(show: Boolean) = ReaderChromeHelper.applySystemBarsVisibility(this, show)

    private fun effectiveBrightness(): Float = ReaderChromeHelper.effectiveBrightness(this, prefs)

    private fun applyBrightness(value: Float, save: Boolean) {
        val safe = ReaderChromeHelper.applyBrightness(this, value, dimOverlay)
        if (save) {
            prefs = prefs.copy(brightness = safe)
            prefsStore.save(prefs)
        }
    }

    private fun showBrightnessHud(value: Float) {
        mainHandler.removeCallbacks(hideBrightnessHudRunnable)
        val pct = (value * 100).toInt().coerceIn(1, 100)
        tvBrightnessText.text = "$pct%"
        tvHudSubtitle.text = getString(R.string.reader_brightness_hint)
        pbBrightness.progress = pct
        brightnessHud.visibility = View.VISIBLE
    }

    private fun showFontSizeHud(sizeSp: Int) {
        mainHandler.removeCallbacks(hideBrightnessHudRunnable)
        tvBrightnessText.text = "Aa ${sizeSp}px"
        tvHudSubtitle.text = getString(R.string.reader_font_size)
        pbBrightness.progress = (((sizeSp - 14).toFloat() / 18f) * 100f).toInt().coerceIn(0, 100)
        brightnessHud.visibility = View.VISIBLE
    }

    private fun scheduleHideBrightnessHud() {
        mainHandler.removeCallbacks(hideBrightnessHudRunnable)
        mainHandler.postDelayed(hideBrightnessHudRunnable, 900L)
    }

    private fun applyWindowPrefs() = ReaderChromeHelper.applyWindowPrefs(this, prefs, overlayVisible, dimOverlay)

    private fun applyThemeChrome() {
        val bg = Color.parseColor(prefs.theme.bgHex)
        val sub = if (prefs.theme.isDark) Color.parseColor("#8A93A2") else Color.parseColor("#6B7280")
        window.decorView.setBackgroundColor(bg)
        readerRoot.setBackgroundColor(bg)
        readerFooter.setBackgroundColor(bg)
        webView.setBackgroundColor(bg)
        tvFooterChapter.setTextColor(sub)
        tvFooterProgress.setTextColor(sub)
        tvFooterTime.setTextColor(sub)

        window.statusBarColor = bg
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.insetsController?.setSystemBarsAppearance(
                if (prefs.theme.isDark) 0 else WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS,
                WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
            )
        }
    }

    private fun updateFooter() {
        val count = (document?.chapterCount ?: 1).coerceAtLeast(1)
        val overall = (((currentChapter + currentFraction) / count.toFloat()) * 100f).toInt().coerceIn(0, 100)
        val tocTitle = document?.toc?.lastOrNull { it.chapterIndex <= currentChapter }?.title
            ?: getString(R.string.chapter_num, currentChapter + 1)
        tvFooterChapter.text = tocTitle
        tvFooterProgress.text = "$overall%"
        tvBottomInfo.text = getString(R.string.chapter_progress, currentChapter + 1, count, overall)
    }

    private fun saveProgress() {
        val item = bookItem ?: return
        val doc = document ?: return
        val now = System.currentTimeMillis()
        val elapsedSec = if (sessionStartMs > 0L) ((now - sessionStartMs) / 1000L).coerceIn(0L, 3600L) else 0L
        sessionStartMs = now
        repo.updateProgress(item.id, currentChapter, currentFraction, doc.chapterCount, elapsedSec, currentSnippet)
    }

    // --- TTS (Nghe sách offline) ---
    private fun toggleTts() {
        if (ttsPlaying) {
            stopTts()
            Toast.makeText(this, getString(R.string.tts_paused), Toast.LENGTH_SHORT).show()
            return
        }
        if (tts == null) {
            Toast.makeText(this, getString(R.string.tts_starting), Toast.LENGTH_SHORT).show()
            tts = TextToSpeech(this) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    applyTtsLanguageAndVoice(showMissingToast = true)
                    tts?.setSpeechRate(ttsSpeed)
                    tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) {}
                        override fun onError(utteranceId: String?) {
                            mainHandler.post { if (ttsPlaying) webView.evaluateJavascript("if (window.__ttsNext) window.__ttsNext();", null) }
                        }
                        override fun onDone(utteranceId: String?) {
                            mainHandler.post { if (ttsPlaying) webView.evaluateJavascript("if (window.__ttsNext) window.__ttsNext();", null) }
                        }
                    })
                    ttsReady = true
                    runOnUiThread { startTtsForCurrentChapter() }
                } else {
                    runOnUiThread {
                        Toast.makeText(this, getString(R.string.tts_not_supported), Toast.LENGTH_SHORT).show()
                    }
                }
            }
        } else if (ttsReady) {
            startTtsForCurrentChapter()
        }
    }

    private fun startTtsForCurrentChapter() {
        ttsPlaying = true
        btnTts.setColorFilter(Color.parseColor("#FF3B5C"))
        requestTtsAudioFocus()
        registerNoisyReceiver()
        TtsService.onStopRequested = { runOnUiThread { stopTts() } }
        TtsService.onPrevChapterRequested = {
            runOnUiThread {
                if (currentChapter > 0) {
                    loadChapter(currentChapter - 1, 0f)
                    mainHandler.postDelayed({
                        if (ttsPlaying) webView.evaluateJavascript("if (window.__ttsStart) window.__ttsStart();", null)
                    }, 900L)
                }
            }
        }
        TtsService.onNextChapterRequested = {
            runOnUiThread {
                val doc = document ?: return@runOnUiThread
                if (currentChapter < doc.chapterCount - 1) {
                    loadChapter(currentChapter + 1, 0f)
                    mainHandler.postDelayed({
                        if (ttsPlaying) webView.evaluateJavascript("if (window.__ttsStart) window.__ttsStart();", null)
                    }, 900L)
                }
            }
        }
        try {
            val svc = Intent(this, TtsService::class.java).apply {
                action = TtsService.ACTION_START
                putExtra(TtsService.EXTRA_TITLE, bookItem?.title ?: getString(R.string.app_name))
                putExtra(TtsService.EXTRA_BOOK_ID, bookItem?.id)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(svc)
            } else {
                startService(svc)
            }
        } catch (_: Exception) {
        }
        Toast.makeText(this, getString(R.string.tts_reading_now, ttsSpeed), Toast.LENGTH_SHORT).show()
        webView.evaluateJavascript("if (window.__ttsStart) window.__ttsStart();", null)
    }

    private fun speakSentenceFromDom(sentence: String) {
        if (!ttsPlaying) return
        val clean = sentence.trim()
        if (clean.isEmpty()) {
            webView.evaluateJavascript("if (window.__ttsNext) window.__ttsNext();", null)
            return
        }
        tts?.speak(clean, TextToSpeech.QUEUE_FLUSH, null, "tts_${System.currentTimeMillis()}")
    }

    private fun onTtsChapterFinished() {
        if (!ttsPlaying) return
        val doc = document ?: return
        if (currentChapter < doc.chapterCount - 1) {
            loadChapter(currentChapter + 1, 0f)
            mainHandler.postDelayed({
                if (ttsPlaying) webView.evaluateJavascript("if (window.__ttsStart) window.__ttsStart();", null)
            }, 900L)
        } else {
            stopTts()
            Toast.makeText(this, getString(R.string.tts_finished_book), Toast.LENGTH_SHORT).show()
        }
    }

    private fun stopTts() {
        ttsPlaying = false
        ttsQueue.clear()
        tts?.stop()
        btnTts.clearColorFilter()
        mainHandler.removeCallbacks(sleepTimerRunnable)
        TtsService.onStopRequested = null
        TtsService.onPrevChapterRequested = null
        TtsService.onNextChapterRequested = null
        unregisterNoisyReceiver()
        abandonTtsAudioFocus()
        try {
            stopService(Intent(this, TtsService::class.java))
        } catch (_: Exception) {
        }
        webView.evaluateJavascript("if (window.__ttsStop) window.__ttsStop();", null)
    }

    private fun registerNoisyReceiver() {
        if (noisyReceiverRegistered) return
        try {
            registerReceiver(noisyReceiver, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
            noisyReceiverRegistered = true
        } catch (_: Exception) {
        }
    }

    private fun unregisterNoisyReceiver() {
        if (!noisyReceiverRegistered) return
        try {
            unregisterReceiver(noisyReceiver)
        } catch (_: Exception) {
        }
        noisyReceiverRegistered = false
    }

    private fun requestTtsAudioFocus() {
        val am = audioManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setOnAudioFocusChangeListener(audioFocusListener)
                .build()
            audioFocusReq = req
            am.requestAudioFocus(req)
        } else {
            @Suppress("DEPRECATION")
            am.requestAudioFocus(audioFocusListener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN)
        }
    }

    private fun abandonTtsAudioFocus() {
        val am = audioManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            audioFocusReq?.let { am.abandonAudioFocusRequest(it) }
            audioFocusReq = null
        } else {
            @Suppress("DEPRECATION")
            am.abandonAudioFocus(audioFocusListener)
        }
    }

    private fun applyTtsLanguageAndVoice(showMissingToast: Boolean) {
        val engine = tts ?: return
        val locale = if (prefs.ttsLanguage == "auto") {
            Locale.getDefault()
        } else {
            Locale.forLanguageTag(prefs.ttsLanguage)
        }
        val res = engine.setLanguage(locale)
        if (showMissingToast && (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED)) {
            engine.language = Locale.getDefault()
            runOnUiThread {
                Toast.makeText(
                    this,
                    getString(R.string.tts_missing_voice, locale.displayLanguage),
                    Toast.LENGTH_LONG
                ).show()
            }
        }
        val savedVoice = prefs.ttsVoiceName
        if (savedVoice.isNotBlank()) {
            val match = engine.voices?.firstOrNull { it.name == savedVoice }
            if (match != null) {
                try {
                    engine.voice = match
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun darkDialogBuilder(): AlertDialog.Builder =
        AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)

    private fun showTtsLanguageDialog() {
        val labels = arrayOf("Tiếng Việt (vi-VN)", "English (en-US)", "中文 (zh-CN)", "日本語 (ja-JP)", "한국어 (ko-KR)", getString(R.string.tts_lang_system))
        val codes = arrayOf("vi-VN", "en-US", "zh-CN", "ja-JP", "ko-KR", "auto")
        val checked = codes.indexOf(prefs.ttsLanguage).coerceAtLeast(0)
        darkDialogBuilder()
            .setTitle(getString(R.string.tts_lang_title))
            .setSingleChoiceItems(labels, checked) { dialog, which ->
                dialog.dismiss()
                prefs = prefs.copy(ttsLanguage = codes[which], ttsVoiceName = "")
                prefsStore.save(prefs)
                if (ttsReady) applyTtsLanguageAndVoice(showMissingToast = true)
                Toast.makeText(this, "${labels[which]}", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(getString(R.string.common_close), null)
            .show()
    }

    private fun showTtsVoiceDialog() {
        val engine = tts
        if (engine == null || !ttsReady) {
            Toast.makeText(this, getString(R.string.tts_voice_need_start), Toast.LENGTH_SHORT).show()
            return
        }
        val allVoices = engine.voices?.toList().orEmpty()
        if (allVoices.isEmpty()) {
            Toast.makeText(this, getString(R.string.tts_voice_empty), Toast.LENGTH_SHORT).show()
            return
        }
        val targetLang = if (prefs.ttsLanguage == "auto") Locale.getDefault().language else Locale.forLanguageTag(prefs.ttsLanguage).language
        val matching = allVoices.filter { it.locale.language.equals(targetLang, ignoreCase = true) }
        val pool = (if (matching.isNotEmpty()) matching else allVoices).sortedBy { it.name }
        val labels = pool.mapIndexed { idx, v ->
            val net = if (v.isNetworkConnectionRequired) " (online)" else " (offline)"
            val mark = if (v.name == prefs.ttsVoiceName) "✓ " else ""
            "$mark${idx + 1}. ${v.locale.displayName} — ${v.name.substringAfterLast('-')}$net"
        }.toTypedArray()

        darkDialogBuilder()
            .setTitle(getString(R.string.tts_voice_title, pool.size))
            .setItems(labels) { _, which ->
                val chosen = pool[which]
                try {
                    engine.voice = chosen
                    prefs = prefs.copy(ttsVoiceName = chosen.name)
                    prefsStore.save(prefs)
                    Toast.makeText(this, getString(R.string.tts_voice_changed, chosen.name.substringAfterLast('-')), Toast.LENGTH_SHORT).show()
                } catch (e: Exception) {
                    Toast.makeText(this, "${e.message}", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton(getString(R.string.common_close), null)
            .show()
    }

    private fun showTtsSpeedDialog() {
        val options = arrayOf(
            "0.8x",
            "1.0x",
            "1.25x",
            "1.5x",
            "2.0x",
            "⏱ ${getString(R.string.sleep_off)}",
            "⏱ 15 min",
            "⏱ 30 min",
            "⏱ 45 min",
            "⏱ 60 min"
        )
        val speeds = floatArrayOf(0.8f, 1.0f, 1.25f, 1.5f, 2.0f)
        val timers = intArrayOf(0, 15, 30, 45, 60)
        val title = if (sleepTimerMinutes > 0) {
            getString(R.string.reader_tts_sleep_on, sleepTimerMinutes)
        } else {
            getString(R.string.reader_tab_tts)
        }
        darkDialogBuilder()
            .setTitle(title)
            .setItems(options) { _, i ->
                if (i < 5) {
                    ttsSpeed = speeds[i]
                    tts?.setSpeechRate(ttsSpeed)
                    prefs = prefs.copy(ttsSpeed = ttsSpeed)
                    prefsStore.save(prefs)
                    Toast.makeText(this, getString(R.string.reader_tts_speed_label, ttsSpeed), Toast.LENGTH_SHORT).show()
                } else {
                    val mins = timers[i - 5]
                    sleepTimerMinutes = mins
                    mainHandler.removeCallbacks(sleepTimerRunnable)
                    if (mins > 0) {
                        mainHandler.postDelayed(sleepTimerRunnable, mins * 60_000L)
                        Toast.makeText(this, getString(R.string.tts_sleep_set, mins), Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(this, getString(R.string.tts_sleep_cleared), Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .show()
    }

    // --- Auto-scroll (cuộn tự động rảnh tay) ---
    private fun cycleAutoScroll() {
        if (prefs.pagedMode) {
            Toast.makeText(this, getString(R.string.reader_auto_disable_paged), Toast.LENGTH_SHORT).show()
            return
        }
        autoScrollLevel = (autoScrollLevel + 1) % 4
        mainHandler.removeCallbacks(autoScrollRunnable)
        when (autoScrollLevel) {
            0 -> {
                btnAutoScroll.text = getString(R.string.reader_auto_scroll)
                btnAutoScroll.setTextColor(Color.parseColor("#E5E7EB"))
            }
            1 -> {
                btnAutoScroll.text = getString(R.string.reader_auto_slow)
                btnAutoScroll.setTextColor(Color.parseColor("#FFD166"))
                mainHandler.post(autoScrollRunnable)
            }
            2 -> {
                btnAutoScroll.text = getString(R.string.reader_auto_med)
                btnAutoScroll.setTextColor(Color.parseColor("#FFD166"))
                mainHandler.post(autoScrollRunnable)
            }
            else -> {
                btnAutoScroll.text = getString(R.string.reader_auto_fast)
                btnAutoScroll.setTextColor(Color.parseColor("#FF6B6B"))
                mainHandler.post(autoScrollRunnable)
            }
        }
    }

    private fun shareBookmarks() {
        val item = bookItem ?: return
        if (bookmarks.isEmpty()) {
            Toast.makeText(this, getString(R.string.bookmark_export_empty), Toast.LENGTH_SHORT).show()
            return
        }
        val sb = StringBuilder("# ${item.title}\n")
        sb.append("${item.author}\n\n")
        bookmarks.forEach { bm ->
            sb.append("- **${getString(R.string.chapter_num, bm.chapterIndex + 1)}**: ${bm.label}\n")
        }
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, item.title)
            putExtra(Intent.EXTRA_TEXT, sb.toString())
        }
        startActivity(Intent.createChooser(shareIntent, getString(R.string.bookmark_export_chooser)))
    }

    private fun toggleBookmark() {
        val item = bookItem ?: return
        val existing = bookmarks.firstOrNull {
            it.chapterIndex == currentChapter && abs(it.scrollFraction - currentFraction) < 0.06f
        }
        if (existing != null) {
            bookmarks.remove(existing)
            Toast.makeText(this, getString(R.string.bookmark_removed), Toast.LENGTH_SHORT).show()
        } else {
            val pct = (currentFraction * 100).toInt()
            val tocTitle = document?.toc?.lastOrNull { it.chapterIndex <= currentChapter }?.title
                ?: getString(R.string.chapter_num, currentChapter + 1)
            bookmarks.add(
                0,
                BookmarkItem(
                    id = UUID.randomUUID().toString(),
                    chapterIndex = currentChapter,
                    scrollFraction = currentFraction,
                    label = "$tocTitle ($pct%)"
                )
            )
            Toast.makeText(this, getString(R.string.bookmark_added), Toast.LENGTH_SHORT).show()
        }
        repo.saveBookmarks(item.id, bookmarks)
        updateBookmarkIcon()
    }

    private fun updateBookmarkIcon() {
        val isMarked = bookmarks.any {
            it.chapterIndex == currentChapter && abs(it.scrollFraction - currentFraction) < 0.06f
        }
        btnBookmark.setImageResource(if (isMarked) R.drawable.ic_bookmark_filled else R.drawable.ic_bookmark_outline)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // When TTS is playing, let Volume Up/Down adjust TTS audio volume normally!
        if (ttsPlaying) {
            return super.dispatchKeyEvent(event)
        }
        if (prefs.volumeKeysTurnPage && event.action == KeyEvent.ACTION_DOWN) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_VOLUME_DOWN -> {
                    turnPageNext()
                    return true
                }
                KeyEvent.KEYCODE_VOLUME_UP -> {
                    turnPagePrev()
                    return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun showSettingsSheet() {
        val dialog = BottomSheetDialog(this)
        val view = LayoutInflater.from(this).inflate(R.layout.sheet_reader_settings, null)
        dialog.setContentView(view)

        val settingsTabs = view.findViewById<TabLayout>(R.id.settingsTabLayout)
        val panelDisplay = view.findViewById<LinearLayout>(R.id.panelDisplay)
        val panelReading = view.findViewById<LinearLayout>(R.id.panelReading)
        val panelTts = view.findViewById<LinearLayout>(R.id.panelTts)

        settingsTabs.addTab(settingsTabs.newTab().setText(R.string.reader_tab_display))
        settingsTabs.addTab(settingsTabs.newTab().setText(R.string.reader_tab_reading))
        settingsTabs.addTab(settingsTabs.newTab().setText(R.string.reader_tab_tts))
        settingsTabs.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                panelDisplay.visibility = if (tab.position == 0) View.VISIBLE else View.GONE
                panelReading.visibility = if (tab.position == 1) View.VISIBLE else View.GONE
                panelTts.visibility = if (tab.position == 2) View.VISIBLE else View.GONE
            }
            override fun onTabUnselected(tab: TabLayout.Tab) {}
            override fun onTabReselected(tab: TabLayout.Tab) {}
        })

        val tvBrightnessLabel = view.findViewById<TextView>(R.id.tvBrightnessLabel)
        val seekBrightness = view.findViewById<SeekBar>(R.id.seekBrightness)
        val btnThemeLight = view.findViewById<Button>(R.id.btnThemeLight)
        val btnThemeSepia = view.findViewById<Button>(R.id.btnThemeSepia)
        val btnThemeGray = view.findViewById<Button>(R.id.btnThemeGray)
        val btnThemeDark = view.findViewById<Button>(R.id.btnThemeDark)
        val btnFontSerif = view.findViewById<Button>(R.id.btnFontSerif)
        val btnFontSans = view.findViewById<Button>(R.id.btnFontSans)
        val btnFontMono = view.findViewById<Button>(R.id.btnFontMono)
        val tvFontSizeLabel = view.findViewById<TextView>(R.id.tvFontSizeLabel)
        val seekFontSize = view.findViewById<SeekBar>(R.id.seekFontSize)
        val tvLineHeightLabel = view.findViewById<TextView>(R.id.tvLineHeightLabel)
        val seekLineHeight = view.findViewById<SeekBar>(R.id.seekLineHeight)
        val tvMarginLabel = view.findViewById<TextView>(R.id.tvMarginLabel)
        val seekMargin = view.findViewById<SeekBar>(R.id.seekMargin)
        val swJustify = view.findViewById<SwitchCompat>(R.id.swJustify)
        val btnModeVertical = view.findViewById<Button>(R.id.btnModeVertical)
        val btnModePagedH = view.findViewById<Button>(R.id.btnModePagedH)
        val btnModePagedV = view.findViewById<Button>(R.id.btnModePagedV)
        val swKeepScreenOn = view.findViewById<SwitchCompat>(R.id.swKeepScreenOn)
        val swLockOrientation = view.findViewById<SwitchCompat>(R.id.swLockOrientation)
        val swFullScreenCutout = view.findViewById<SwitchCompat>(R.id.swFullScreenCutout)
        val swVolumeKeys = view.findViewById<SwitchCompat>(R.id.swVolumeKeys)
        val tvTtsSpeedLabel = view.findViewById<TextView>(R.id.tvTtsSpeedLabel)
        val seekTtsSpeed = view.findViewById<SeekBar>(R.id.seekTtsSpeed)
        val tvSleepTimerStatus = view.findViewById<TextView>(R.id.tvSleepTimerStatus)
        val btnSleepOff = view.findViewById<Button>(R.id.btnSleepOff)
        val btnSleep15 = view.findViewById<Button>(R.id.btnSleep15)
        val btnSleep30 = view.findViewById<Button>(R.id.btnSleep30)
        val btnSleep60 = view.findViewById<Button>(R.id.btnSleep60)
        val swStopTtsOnSwipe = view.findViewById<SwitchCompat>(R.id.swStopTtsOnSwipe)

        val btnTtsLang = view.findViewById<Button>(R.id.btnTtsLang)
        val btnTtsVoice = view.findViewById<Button>(R.id.btnTtsVoice)
        val sheetRoot = view.findViewById<LinearLayout>(R.id.settingsSheetRoot)

        fun highlightModeButtons(mode: ScrollMode, isDark: Boolean) {
            val active = Color.parseColor("#FF3B5C")
            val inactive = if (isDark) Color.parseColor("#252830") else Color.parseColor("#F3F4F6")
            val inactiveText = if (isDark) Color.parseColor("#C8CCD4") else Color.parseColor("#1F2329")
            btnModeVertical.backgroundTintList = ColorStateList.valueOf(if (mode == ScrollMode.VERTICAL) active else inactive)
            btnModeVertical.setTextColor(if (mode == ScrollMode.VERTICAL) Color.WHITE else inactiveText)
            btnModePagedH.backgroundTintList = ColorStateList.valueOf(if (mode == ScrollMode.PAGED_HORIZONTAL) active else inactive)
            btnModePagedH.setTextColor(if (mode == ScrollMode.PAGED_HORIZONTAL) Color.WHITE else inactiveText)
            btnModePagedV.backgroundTintList = ColorStateList.valueOf(if (mode == ScrollMode.VERTICAL_PAGE) active else inactive)
            btnModePagedV.setTextColor(if (mode == ScrollMode.VERTICAL_PAGE) Color.WHITE else inactiveText)
        }

        fun applySheetTheme(isDark: Boolean) {
            val bgColor = if (isDark) Color.parseColor("#14161B") else Color.WHITE
            val primaryText = if (isDark) Color.parseColor("#C8CCD4") else Color.parseColor("#1F2329")
            val secondaryText = if (isDark) Color.parseColor("#8A93A2") else Color.parseColor("#6B7280")
            val btnBg = if (isDark) Color.parseColor("#252830") else Color.parseColor("#F3F4F6")
            val tabActive = if (isDark) Color.parseColor("#FF5C77") else Color.parseColor("#FF3B5C")

            sheetRoot.setBackgroundColor(bgColor)
            dialog.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
                ?.setBackgroundColor(bgColor)
            settingsTabs.setBackgroundColor(bgColor)
            settingsTabs.setTabTextColors(secondaryText, tabActive)
            settingsTabs.setSelectedTabIndicatorColor(tabActive)

            listOf(
                R.id.tvThemeLabel, R.id.tvFontLabel, R.id.tvFontSizeLabel,
                R.id.tvLineHeightLabel, R.id.tvMarginLabel, R.id.tvBrightnessLabel,
                R.id.tvScrollModeLabel, R.id.tvTtsSpeedLabel, R.id.tvSleepTimerStatus
            ).forEach { id ->
                view.findViewById<TextView>(id)?.setTextColor(primaryText)
            }
            listOf(R.id.tvBrightnessTip, R.id.tvTtsTips).forEach { id ->
                view.findViewById<TextView>(id)?.setTextColor(secondaryText)
            }
            listOf(swJustify, swKeepScreenOn, swLockOrientation, swFullScreenCutout, swVolumeKeys, swStopTtsOnSwipe).forEach { sw ->
                sw.setTextColor(primaryText)
            }
            listOf(btnFontSerif, btnFontSans, btnFontMono, btnSleepOff, btnSleep15, btnSleep30, btnSleep60).forEach { btn ->
                btn.backgroundTintList = ColorStateList.valueOf(btnBg)
                btn.setTextColor(primaryText)
            }
            btnTtsLang.backgroundTintList = ColorStateList.valueOf(Color.parseColor(if (isDark) "#1E293B" else "#EEF2FF"))
            btnTtsLang.setTextColor(Color.parseColor(if (isDark) "#93C5FD" else "#1E40AF"))
            btnTtsVoice.backgroundTintList = ColorStateList.valueOf(Color.parseColor(if (isDark) "#3B1D26" else "#FFF0F3"))
            btnTtsVoice.setTextColor(Color.parseColor(if (isDark) "#FF7A93" else "#FF3B5C"))
            highlightModeButtons(prefs.scrollMode, isDark)
        }

        applySheetTheme(true)

        val initB = (effectiveBrightness() * 100).toInt().coerceIn(1, 100)
        seekBrightness.progress = initB
        tvBrightnessLabel.text = getString(R.string.reader_brightness_label, initB)
        seekBrightness.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                if (fromUser) {
                    val v = p.coerceAtLeast(1) / 100f
                    tvBrightnessLabel.text = getString(R.string.reader_brightness_label, p.coerceAtLeast(1))
                    applyBrightness(v, save = false)
                }
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {
                val p = (sb?.progress ?: initB).coerceAtLeast(1)
                applyBrightness(p / 100f, save = true)
            }
        })

        fun updateAndReload(newPrefs: ReaderPrefs) {
            prefs = newPrefs
            prefsStore.save(prefs)
            applyWindowPrefs()
            applyThemeChrome()
            applySheetTheme(true)
            loadChapter(currentChapter, currentFraction)
        }

        btnThemeLight.setOnClickListener { updateAndReload(prefs.copy(theme = ReaderTheme.LIGHT)) }
        btnThemeSepia.setOnClickListener { updateAndReload(prefs.copy(theme = ReaderTheme.SEPIA)) }
        btnThemeGray.setOnClickListener { updateAndReload(prefs.copy(theme = ReaderTheme.GRAY)) }
        btnThemeDark.setOnClickListener { updateAndReload(prefs.copy(theme = ReaderTheme.DARK)) }

        btnFontSerif.setOnClickListener { updateAndReload(prefs.copy(font = ReaderFont.SERIF)) }
        btnFontSans.setOnClickListener { updateAndReload(prefs.copy(font = ReaderFont.SANS)) }
        btnFontMono.setOnClickListener { updateAndReload(prefs.copy(font = ReaderFont.MONO)) }

        tvFontSizeLabel.text = getString(R.string.reader_font_size_label, prefs.fontSizeSp)
        seekFontSize.progress = (prefs.fontSizeSp - 14).coerceIn(0, 18)
        seekFontSize.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                if (fromUser) tvFontSizeLabel.text = getString(R.string.reader_font_size_label, 14 + p)
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {
                sb?.let { updateAndReload(prefs.copy(fontSizeSp = 14 + it.progress)) }
            }
        })

        tvLineHeightLabel.text = getString(R.string.reader_line_height_label, prefs.lineHeight)
        seekLineHeight.max = 20
        seekLineHeight.progress = (((prefs.lineHeight - 1.0f) / 0.05f).toInt()).coerceIn(0, 20)
        seekLineHeight.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                if (fromUser) tvLineHeightLabel.text = getString(R.string.reader_line_height_label, 1.0f + p * 0.05f)
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {
                sb?.let { updateAndReload(prefs.copy(lineHeight = 1.0f + it.progress * 0.05f)) }
            }
        })

        tvMarginLabel.text = getString(R.string.reader_margin_label, prefs.marginDp)
        seekMargin.progress = (prefs.marginDp - 4).coerceIn(0, 28)
        seekMargin.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                if (fromUser) tvMarginLabel.text = getString(R.string.reader_margin_label, 4 + p)
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {
                sb?.let { updateAndReload(prefs.copy(marginDp = 4 + it.progress)) }
            }
        })

        swJustify.isChecked = prefs.justify
        swJustify.setOnCheckedChangeListener { _, checked -> updateAndReload(prefs.copy(justify = checked)) }

        btnModeVertical.setOnClickListener {
            highlightModeButtons(ScrollMode.VERTICAL, true)
            updateAndReload(prefs.copy(scrollMode = ScrollMode.VERTICAL, pagedMode = false))
        }
        btnModePagedH.setOnClickListener {
            highlightModeButtons(ScrollMode.PAGED_HORIZONTAL, true)
            updateAndReload(prefs.copy(scrollMode = ScrollMode.PAGED_HORIZONTAL, pagedMode = true))
        }
        btnModePagedV.setOnClickListener {
            highlightModeButtons(ScrollMode.VERTICAL_PAGE, true)
            updateAndReload(prefs.copy(scrollMode = ScrollMode.VERTICAL_PAGE, pagedMode = false))
        }

        // TTS Tab controls
        tvTtsSpeedLabel.text = getString(R.string.reader_tts_speed_label, ttsSpeed)
        seekTtsSpeed.progress = (((ttsSpeed - 0.8f) / 0.1f).toInt()).coerceIn(0, 12)
        seekTtsSpeed.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                if (fromUser) {
                    val v = 0.8f + p * 0.1f
                    tvTtsSpeedLabel.text = getString(R.string.reader_tts_speed_label, v)
                }
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {
                sb?.let {
                    ttsSpeed = 0.8f + it.progress * 0.1f
                    tts?.setSpeechRate(ttsSpeed)
                    prefs = prefs.copy(ttsSpeed = ttsSpeed)
                    prefsStore.save(prefs)
                }
            }
        })

        fun updateSleepLabel() {
            tvSleepTimerStatus.text = if (sleepTimerMinutes > 0) getString(R.string.reader_tts_sleep_on, sleepTimerMinutes) else getString(R.string.reader_tts_sleep_off)
        }
        fun setSleepMinutes(mins: Int) {
            sleepTimerMinutes = mins
            mainHandler.removeCallbacks(sleepTimerRunnable)
            if (mins > 0) {
                mainHandler.postDelayed(sleepTimerRunnable, mins * 60_000L)
                Toast.makeText(this, getString(R.string.tts_sleep_set, mins), Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, getString(R.string.tts_sleep_cleared), Toast.LENGTH_SHORT).show()
            }
            updateSleepLabel()
        }
        updateSleepLabel()
        btnSleepOff.setOnClickListener { setSleepMinutes(0) }
        btnSleep15.setOnClickListener { setSleepMinutes(15) }
        btnSleep30.setOnClickListener { setSleepMinutes(30) }
        btnSleep60.setOnClickListener { setSleepMinutes(60) }

        swStopTtsOnSwipe.isChecked = prefs.stopTtsOnSwipe
        swStopTtsOnSwipe.setOnCheckedChangeListener { _, checked ->
            prefs = prefs.copy(stopTtsOnSwipe = checked)
            prefsStore.save(prefs)
        }

        view.findViewById<Button>(R.id.btnTtsLang).setOnClickListener { showTtsLanguageDialog() }
        view.findViewById<Button>(R.id.btnTtsVoice).setOnClickListener { showTtsVoiceDialog() }

        swKeepScreenOn.isChecked = prefs.keepScreenOn
        swKeepScreenOn.setOnCheckedChangeListener { _, checked ->
            prefs = prefs.copy(keepScreenOn = checked)
            prefsStore.save(prefs)
            applyWindowPrefs()
        }

        swLockOrientation.isChecked = prefs.lockOrientation
        swLockOrientation.setOnCheckedChangeListener { _, checked ->
            prefs = prefs.copy(lockOrientation = checked)
            prefsStore.save(prefs)
            applyWindowPrefs()
            Toast.makeText(this, if (checked) getString(R.string.toast_lock_on) else getString(R.string.toast_lock_off), Toast.LENGTH_SHORT).show()
        }

        swFullScreenCutout.isChecked = prefs.useFullScreenCutout
        swFullScreenCutout.setOnCheckedChangeListener { _, checked ->
            prefs = prefs.copy(useFullScreenCutout = checked)
            prefsStore.save(prefs)
            applyWindowPrefs()
            Toast.makeText(
                this,
                if (checked) getString(R.string.toast_cutout_on) else getString(R.string.toast_cutout_off),
                Toast.LENGTH_SHORT
            ).show()
        }

        swVolumeKeys.isChecked = prefs.volumeKeysTurnPage
        swVolumeKeys.setOnCheckedChangeListener { _, checked ->
            prefs = prefs.copy(volumeKeysTurnPage = checked)
            prefsStore.save(prefs)
        }

        dialog.show()
    }

    private fun showTocAndBookmarksSheet() {
        val doc = document ?: return
        val dialog = BottomSheetDialog(this)
        val view = LayoutInflater.from(this).inflate(R.layout.sheet_toc_bookmarks, null)
        dialog.setContentView(view)
        dialog.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
            ?.setBackgroundColor(Color.parseColor("#14161B"))
        // Prevent swipe-down inside the 2000+ chapter ListView from closing the sheet;
        // only tapping the dimmed area outside (or selecting a chapter / Back) closes it.
        dialog.behavior.isDraggable = false
        dialog.setCanceledOnTouchOutside(true)

        val tabLayout = view.findViewById<TabLayout>(R.id.tocTabLayout)
        val etTocSearch = view.findViewById<EditText>(R.id.etTocSearch)
        val lv = view.findViewById<ListView>(R.id.lvToc).apply {
            isNestedScrollingEnabled = true
        }
        val empty = view.findViewById<TextView>(R.id.tvTocEmpty)
        val btnExport = view.findViewById<Button>(R.id.btnExportBookmarks)
        btnExport.setOnClickListener { shareBookmarks() }

        tabLayout.addTab(tabLayout.newTab().setText(getString(R.string.toc_tab, doc.toc.size)))
        tabLayout.addTab(tabLayout.newTab().setText(getString(R.string.bookmarks_tab, bookmarks.size)))

        var activeTab = 0
        var tocFilter = ""

        fun bindTocList() {
            val filtered = if (tocFilter.isBlank()) {
                doc.toc
            } else {
                val q = tocFilter.lowercase(Locale.ROOT)
                doc.toc.filter { it.title.lowercase(Locale.ROOT).contains(q) }
            }
            if (filtered.isEmpty()) {
                lv.visibility = View.GONE
                empty.visibility = View.VISIBLE
                empty.text = if (doc.toc.isEmpty()) getString(R.string.toc_empty) else getString(R.string.toc_no_match)
            } else {
                lv.visibility = View.VISIBLE
                empty.visibility = View.GONE
                val labels = filtered.map {
                    val indent = "  ".repeat(it.depth.coerceAtMost(3))
                    val mark = if (it.chapterIndex == currentChapter) "▸ " else ""
                    "$indent$mark${it.title}"
                }
                lv.adapter = object : ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, labels) {
                    override fun getView(position: Int, convertView: View?, parent: android.view.ViewGroup): View {
                        val tv = super.getView(position, convertView, parent) as TextView
                        tv.setTextColor(Color.parseColor("#C8CCD4"))
                        return tv
                    }
                }
                if (tocFilter.isBlank()) {
                    val curPos = filtered.indexOfLast { it.chapterIndex <= currentChapter }
                    if (curPos >= 0) lv.setSelection((curPos - 2).coerceAtLeast(0))
                }
                lv.setOnItemClickListener { _, _, i, _ ->
                    val entry = filtered[i]
                    dialog.dismiss()
                    loadChapter(entry.chapterIndex, 0f, fragment = entry.fragment)
                }
                lv.setOnItemLongClickListener(null)
            }
        }

        etTocSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                tocFilter = s?.toString()?.trim().orEmpty()
                if (activeTab == 0) bindTocList()
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        fun showTab(pos: Int) {
            activeTab = pos
            if (pos == 0) {
                btnExport.visibility = View.GONE
                etTocSearch.visibility = if (doc.toc.isNotEmpty()) View.VISIBLE else View.GONE
                bindTocList()
            } else {
                etTocSearch.visibility = View.GONE
                btnExport.visibility = if (bookmarks.isNotEmpty()) View.VISIBLE else View.GONE
                if (bookmarks.isEmpty()) {
                    lv.visibility = View.GONE
                    empty.visibility = View.VISIBLE
                    empty.text = getString(R.string.bookmarks_empty)
                } else {
                    lv.visibility = View.VISIBLE
                    empty.visibility = View.GONE
                    val labels = bookmarks.map { "🔖 ${it.label}" }
                    lv.adapter = object : ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, labels) {
                    override fun getView(position: Int, convertView: View?, parent: android.view.ViewGroup): View {
                        val tv = super.getView(position, convertView, parent) as TextView
                        tv.setTextColor(Color.parseColor("#C8CCD4"))
                        return tv
                    }
                }
                    lv.setOnItemClickListener { _, _, i, _ ->
                        val bm = bookmarks[i]
                        dialog.dismiss()
                        loadChapter(bm.chapterIndex, bm.scrollFraction)
                    }
                    lv.setOnItemLongClickListener { _, _, i, _ ->
                        val bm = bookmarks[i]
                        bookmarks.remove(bm)
                        bookItem?.let { repo.saveBookmarks(it.id, bookmarks) }
                        updateBookmarkIcon()
                        showTab(1)
                        true
                    }
                }
            }
        }

        tabLayout.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) = showTab(tab.position)
            override fun onTabUnselected(tab: TabLayout.Tab) {}
            override fun onTabReselected(tab: TabLayout.Tab) {}
        })
        showTab(0)
        dialog.show()
    }

    private fun showSearchDialog() {
        val doc = document ?: return
        val input = EditText(this).apply {
            hint = getString(R.string.search_book_hint)
            setTextColor(Color.parseColor("#E5E7EB"))
            setHintTextColor(Color.parseColor("#8A93A2"))
            setPadding(48, 32, 48, 24)
        }
        darkDialogBuilder()
            .setTitle(getString(R.string.search_book_title))
            .setView(input)
            .setPositiveButton(getString(R.string.search_btn)) { _, _ ->
                val q = input.text.toString().trim()
                if (q.length < 2) {
                    Toast.makeText(this, getString(R.string.search_min_chars), Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                Toast.makeText(this, getString(R.string.search_running, q), Toast.LENGTH_SHORT).show()
                executor.execute {
                    val hits = mutableListOf<Pair<Int, String>>()
                    val qLower = q.lowercase(Locale.ROOT)
                    for (i in 0 until doc.chapterCount) {
                        val plain = doc.getChapterPlainText(i)
                        val idx = plain.lowercase(Locale.ROOT).indexOf(qLower)
                        if (idx >= 0) {
                            val start = (idx - 35).coerceAtLeast(0)
                            val end = (idx + q.length + 55).coerceAtMost(plain.length)
                            val snippet = plain.substring(start, end)
                            hits.add(i to "${getString(R.string.chapter_num, i + 1)}: …$snippet…")
                            if (hits.size >= 40) break
                        }
                    }
                    runOnUiThread {
                        if (hits.isEmpty()) {
                            Toast.makeText(this, getString(R.string.search_none, q), Toast.LENGTH_SHORT).show()
                        } else {
                            darkDialogBuilder()
                                .setTitle(getString(R.string.search_results, hits.size))
                                .setItems(hits.map { it.second }.toTypedArray()) { _, which ->
                                    loadChapter(hits[which].first, 0f, highlight = q)
                                }
                                .setNegativeButton(getString(R.string.common_close), null)
                                .show()
                        }
                    }
                }
            }
            .setNegativeButton(getString(R.string.common_cancel), null)
            .show()
    }

    private fun injectReaderStyles(rawHtml: String): String = ReaderHtmlBuilder.build(rawHtml, prefs)

    private inner class ReaderJsBridge {
        @JavascriptInterface
        fun onProgress(fraction: Double) {
            val safe = fraction.toFloat().coerceIn(0f, 1f)
            currentFraction = safe
            runOnUiThread {
                updateFooter()
                updateBookmarkIcon()
            }
        }

        @JavascriptInterface
        fun onSnippet(snippet: String) {
            val clean = snippet.trim()
            if (clean.length >= 10) currentSnippet = clean.take(64)
        }

        @JavascriptInterface
        fun onTtsSpeak(sentence: String) {
            runOnUiThread { speakSentenceFromDom(sentence) }
        }

        @JavascriptInterface
        fun onTtsChapterEnd() {
            runOnUiThread { onTtsChapterFinished() }
        }
    }
}
