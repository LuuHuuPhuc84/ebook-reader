package com.example.ebookreader

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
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
    private var pendingScrollFraction = 0f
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
    private lateinit var brightnessHud: LinearLayout
    private lateinit var tvBrightnessText: TextView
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
                Toast.makeText(this@ReaderActivity, "Đã ngắt tai nghe — tạm dừng đọc", Toast.LENGTH_SHORT).show()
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
                    Toast.makeText(this@ReaderActivity, "Có âm thanh khác / cuộc gọi — đã tạm dừng đọc", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
    private var sleepTimerMinutes = 0
    private val sleepTimerRunnable = Runnable {
        if (ttsPlaying) {
            stopTts()
            Toast.makeText(this, "Hết giờ hẹn — đã tự dừng đọc sách", Toast.LENGTH_LONG).show()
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
            Toast.makeText(this, "Đã bật chọn chữ (chạm lại để khóa)", Toast.LENGTH_SHORT).show()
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

        val bookId = intent.getStringExtra(EXTRA_BOOK_ID)
        val item = bookId?.let { repo.getBookById(it) }
        if (item == null || !File(item.filePath).exists()) {
            Toast.makeText(this, "Không tìm thấy file sách.", Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        bookItem = item
        currentChapter = item.currentChapter
        currentFraction = item.scrollFraction
        pendingScrollFraction = item.scrollFraction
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
        brightnessHud = findViewById(R.id.brightnessHud)
        tvBrightnessText = findViewById(R.id.tvBrightnessText)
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

                val anchorEsc = (anchor ?: "").replace("\\", "\\\\").replace("'", "\\'")
                val js = buildString {
                    append("if (window.__readerInit) window.__readerInit(")
                    append(if (prefs.pagedMode) "true" else "false")
                    append(", ")
                    append(frag)
                    append(", '")
                    append(anchorEsc)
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

        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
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
                // Stop TTS when user manually swipes/scrolls to read elsewhere
                if (ttsPlaying && prefs.stopTtsOnSwipe && (abs(dy) > touchSlop * 2.5f || abs(dx) > touchSlop * 2.5f)) {
                    stopTts()
                    Toast.makeText(this, "Đã dừng đọc thành tiếng", Toast.LENGTH_SHORT).show()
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
                    tvBottomInfo.text = "Chương ${progress + 1} / $count"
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
                    Toast.makeText(this, "Không mở được sách: ${e.message}", Toast.LENGTH_LONG).show()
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
                    Toast.makeText(this, "Bạn đã đến cuối sách", Toast.LENGTH_SHORT).show()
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

    private fun applySystemBarsVisibility(show: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.insetsController?.let { ctrl ->
                ctrl.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                if (show) {
                    ctrl.show(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                } else {
                    ctrl.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                }
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = if (show) {
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
            } else {
                View.SYSTEM_UI_FLAG_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                    View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            }
        }
    }

    private fun effectiveBrightness(): Float {
        val attr = window.attributes.screenBrightness
        return when {
            attr in 0.01f..1.0f -> attr
            prefs.brightness in 0.01f..1.0f -> prefs.brightness
            else -> 0.5f
        }
    }

    private fun applyBrightness(value: Float, save: Boolean) {
        val safe = value.coerceIn(0.01f, 1.0f)
        val lp = window.attributes
        lp.screenBrightness = safe
        window.attributes = lp
        if (save) {
            prefs = prefs.copy(brightness = safe)
            prefsStore.save(prefs)
        }
    }

    private fun showBrightnessHud(value: Float) {
        mainHandler.removeCallbacks(hideBrightnessHudRunnable)
        val pct = (value * 100).toInt().coerceIn(1, 100)
        tvBrightnessText.text = "☀ $pct%"
        pbBrightness.progress = pct
        brightnessHud.visibility = View.VISIBLE
    }

    private fun scheduleHideBrightnessHud() {
        mainHandler.removeCallbacks(hideBrightnessHudRunnable)
        mainHandler.postDelayed(hideBrightnessHudRunnable, 900L)
    }

    private fun applyWindowPrefs() {
        if (prefs.keepScreenOn) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        requestedOrientation = if (prefs.lockOrientation) {
            ActivityInfo.SCREEN_ORIENTATION_LOCKED
        } else {
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
        val lp = window.attributes
        lp.screenBrightness = if (prefs.brightness in 0.01f..1.0f) prefs.brightness else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        window.attributes = lp
        applySystemBarsVisibility(show = overlayVisible)
    }

    private fun applyThemeChrome() {
        val bg = Color.parseColor(prefs.theme.bgHex)
        val sub = if (prefs.theme.isDark) Color.parseColor("#8A93A2") else Color.parseColor("#6B7280")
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
            ?: "Chương ${currentChapter + 1}"
        tvFooterChapter.text = tocTitle
        tvFooterProgress.text = "$overall%"
        tvBottomInfo.text = "Chương ${currentChapter + 1}/$count · $overall%"
    }

    private fun saveProgress() {
        val item = bookItem ?: return
        val doc = document ?: return
        val now = System.currentTimeMillis()
        val elapsedSec = if (sessionStartMs > 0L) ((now - sessionStartMs) / 1000L).coerceIn(0L, 3600L) else 0L
        sessionStartMs = now
        repo.updateProgress(item.id, currentChapter, currentFraction, doc.chapterCount, elapsedSec)
    }

    // --- TTS (Nghe sách offline) ---
    private fun toggleTts() {
        if (ttsPlaying) {
            stopTts()
            Toast.makeText(this, "Đã tạm dừng đọc giọng nói", Toast.LENGTH_SHORT).show()
            return
        }
        if (tts == null) {
            Toast.makeText(this, "Đang khởi động giọng đọc…", Toast.LENGTH_SHORT).show()
            tts = TextToSpeech(this) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    val vi = Locale("vi", "VN")
                    val res = tts?.setLanguage(vi)
                    if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
                        tts?.language = Locale.getDefault()
                        runOnUiThread {
                            Toast.makeText(
                                this,
                                "Máy chưa cài giọng đọc Tiếng Việt! Vào Cài đặt → Ngôn ngữ → Chuyển văn bản thành giọng nói để tải Tiếng Việt.",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    }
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
                        Toast.makeText(this, "Thiết bị chưa hỗ trợ TTS.", Toast.LENGTH_SHORT).show()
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
                putExtra(TtsService.EXTRA_TITLE, bookItem?.title ?: "Đang đọc sách")
                putExtra(TtsService.EXTRA_BOOK_ID, bookItem?.id)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(svc)
            } else {
                startService(svc)
            }
        } catch (_: Exception) {
        }
        Toast.makeText(this, "Đang đọc từ màn hình hiện tại (${String.format(Locale.US, "%.2gx", ttsSpeed)}) • nhấn giữ để đổi tốc độ / hẹn giờ", Toast.LENGTH_SHORT).show()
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
            Toast.makeText(this, "Đã đọc xong toàn bộ sách", Toast.LENGTH_SHORT).show()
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

    private fun showTtsSpeedDialog() {
        val options = arrayOf(
            "Tốc độ 0.8x (Chậm)",
            "Tốc độ 1.0x (Chuẩn)",
            "Tốc độ 1.25x (Khá nhanh)",
            "Tốc độ 1.5x (Nhanh)",
            "Tốc độ 2.0x (Rất nhanh)",
            "⏱ Hẹn giờ tắt: Tắt hẹn giờ",
            "⏱ Hẹn giờ tắt: 15 phút",
            "⏱ Hẹn giờ tắt: 30 phút",
            "⏱ Hẹn giờ tắt: 45 phút",
            "⏱ Hẹn giờ tắt: 60 phút"
        )
        val speeds = floatArrayOf(0.8f, 1.0f, 1.25f, 1.5f, 2.0f)
        val timers = intArrayOf(0, 15, 30, 45, 60)
        val title = if (sleepTimerMinutes > 0) {
            "Giọng đọc TTS (đang hẹn ${sleepTimerMinutes}p)"
        } else {
            "Giọng đọc TTS & Hẹn giờ tắt"
        }
        AlertDialog.Builder(this)
            .setTitle(title)
            .setItems(options) { _, i ->
                if (i < 5) {
                    ttsSpeed = speeds[i]
                    tts?.setSpeechRate(ttsSpeed)
                    prefs = prefs.copy(ttsSpeed = ttsSpeed)
                    prefsStore.save(prefs)
                    Toast.makeText(this, "Đã đặt ${options[i]}", Toast.LENGTH_SHORT).show()
                } else {
                    val mins = timers[i - 5]
                    sleepTimerMinutes = mins
                    mainHandler.removeCallbacks(sleepTimerRunnable)
                    if (mins > 0) {
                        mainHandler.postDelayed(sleepTimerRunnable, mins * 60_000L)
                        Toast.makeText(this, "Sẽ tự dừng đọc sau $mins phút", Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(this, "Đã tắt hẹn giờ đọc sách", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .show()
    }

    // --- Auto-scroll (cuộn tự động rảnh tay) ---
    private fun cycleAutoScroll() {
        if (prefs.pagedMode) {
            Toast.makeText(this, "Hãy tắt chế độ Lật trang ngang để dùng Cuộn tự động.", Toast.LENGTH_SHORT).show()
            return
        }
        autoScrollLevel = (autoScrollLevel + 1) % 4
        mainHandler.removeCallbacks(autoScrollRunnable)
        when (autoScrollLevel) {
            0 -> {
                btnAutoScroll.text = "Cuộn tự động"
                btnAutoScroll.setTextColor(Color.parseColor("#E5E7EB"))
            }
            1 -> {
                btnAutoScroll.text = "Cuộn: Chậm"
                btnAutoScroll.setTextColor(Color.parseColor("#FFD166"))
                mainHandler.post(autoScrollRunnable)
            }
            2 -> {
                btnAutoScroll.text = "Cuộn: Vừa"
                btnAutoScroll.setTextColor(Color.parseColor("#FFD166"))
                mainHandler.post(autoScrollRunnable)
            }
            else -> {
                btnAutoScroll.text = "Cuộn: Nhanh"
                btnAutoScroll.setTextColor(Color.parseColor("#FF6B6B"))
                mainHandler.post(autoScrollRunnable)
            }
        }
    }

    private fun shareBookmarks() {
        val item = bookItem ?: return
        if (bookmarks.isEmpty()) {
            Toast.makeText(this, "Chưa có trang đánh dấu nào để xuất.", Toast.LENGTH_SHORT).show()
            return
        }
        val sb = StringBuilder("# Đánh dấu & Ghi chú: ${item.title}\n")
        sb.append("Tác giả: ${item.author}\n\n")
        bookmarks.forEach { bm ->
            sb.append("- **Chương ${bm.chapterIndex + 1}**: ${bm.label}\n")
        }
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "Ghi chú: ${item.title}")
            putExtra(Intent.EXTRA_TEXT, sb.toString())
        }
        startActivity(Intent.createChooser(shareIntent, "Xuất / chia sẻ ghi chú"))
    }

    private fun toggleBookmark() {
        val item = bookItem ?: return
        val existing = bookmarks.firstOrNull {
            it.chapterIndex == currentChapter && abs(it.scrollFraction - currentFraction) < 0.06f
        }
        if (existing != null) {
            bookmarks.remove(existing)
            Toast.makeText(this, "Đã bỏ đánh dấu trang", Toast.LENGTH_SHORT).show()
        } else {
            val pct = (currentFraction * 100).toInt()
            val tocTitle = document?.toc?.lastOrNull { it.chapterIndex <= currentChapter }?.title
                ?: "Chương ${currentChapter + 1}"
            bookmarks.add(
                0,
                BookmarkItem(
                    id = UUID.randomUUID().toString(),
                    chapterIndex = currentChapter,
                    scrollFraction = currentFraction,
                    label = "$tocTitle ($pct%)"
                )
            )
            Toast.makeText(this, "Đã đánh dấu trang", Toast.LENGTH_SHORT).show()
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

        settingsTabs.addTab(settingsTabs.newTab().setText("Hiển thị"))
        settingsTabs.addTab(settingsTabs.newTab().setText("Đọc & Lật"))
        settingsTabs.addTab(settingsTabs.newTab().setText("Giọng đọc"))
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
        val swVolumeKeys = view.findViewById<SwitchCompat>(R.id.swVolumeKeys)
        val tvTtsSpeedLabel = view.findViewById<TextView>(R.id.tvTtsSpeedLabel)
        val seekTtsSpeed = view.findViewById<SeekBar>(R.id.seekTtsSpeed)
        val tvSleepTimerStatus = view.findViewById<TextView>(R.id.tvSleepTimerStatus)
        val btnSleepOff = view.findViewById<Button>(R.id.btnSleepOff)
        val btnSleep15 = view.findViewById<Button>(R.id.btnSleep15)
        val btnSleep30 = view.findViewById<Button>(R.id.btnSleep30)
        val btnSleep60 = view.findViewById<Button>(R.id.btnSleep60)
        val swStopTtsOnSwipe = view.findViewById<SwitchCompat>(R.id.swStopTtsOnSwipe)

        val initB = (effectiveBrightness() * 100).toInt().coerceIn(1, 100)
        seekBrightness.progress = initB
        tvBrightnessLabel.text = "Độ sáng: $initB%"
        seekBrightness.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                if (fromUser) {
                    val v = p.coerceAtLeast(1) / 100f
                    tvBrightnessLabel.text = "Độ sáng: ${p.coerceAtLeast(1)}%"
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
            loadChapter(currentChapter, currentFraction)
        }

        btnThemeLight.setOnClickListener { updateAndReload(prefs.copy(theme = ReaderTheme.LIGHT)) }
        btnThemeSepia.setOnClickListener { updateAndReload(prefs.copy(theme = ReaderTheme.SEPIA)) }
        btnThemeGray.setOnClickListener { updateAndReload(prefs.copy(theme = ReaderTheme.GRAY)) }
        btnThemeDark.setOnClickListener { updateAndReload(prefs.copy(theme = ReaderTheme.DARK)) }

        btnFontSerif.setOnClickListener { updateAndReload(prefs.copy(font = ReaderFont.SERIF)) }
        btnFontSans.setOnClickListener { updateAndReload(prefs.copy(font = ReaderFont.SANS)) }
        btnFontMono.setOnClickListener { updateAndReload(prefs.copy(font = ReaderFont.MONO)) }

        tvFontSizeLabel.text = "Cỡ chữ: ${prefs.fontSizeSp}px"
        seekFontSize.progress = (prefs.fontSizeSp - 14).coerceIn(0, 18)
        seekFontSize.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                if (fromUser) tvFontSizeLabel.text = "Cỡ chữ: ${14 + p}px"
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {
                sb?.let { updateAndReload(prefs.copy(fontSizeSp = 14 + it.progress)) }
            }
        })

        tvLineHeightLabel.text = String.format(Locale.US, "Giãn dòng: %.2f", prefs.lineHeight)
        seekLineHeight.max = 20
        seekLineHeight.progress = (((prefs.lineHeight - 1.0f) / 0.05f).toInt()).coerceIn(0, 20)
        seekLineHeight.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                if (fromUser) tvLineHeightLabel.text = String.format(Locale.US, "Giãn dòng: %.2f", 1.0f + p * 0.05f)
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {
                sb?.let { updateAndReload(prefs.copy(lineHeight = 1.0f + it.progress * 0.05f)) }
            }
        })

        tvMarginLabel.text = "Lề trang: ${prefs.marginDp}px"
        seekMargin.progress = (prefs.marginDp - 4).coerceIn(0, 28)
        seekMargin.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                if (fromUser) tvMarginLabel.text = "Lề trang: ${4 + p}px"
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {
                sb?.let { updateAndReload(prefs.copy(marginDp = 4 + it.progress)) }
            }
        })

        swJustify.isChecked = prefs.justify
        swJustify.setOnCheckedChangeListener { _, checked -> updateAndReload(prefs.copy(justify = checked)) }

        fun highlightModeButtons(mode: ScrollMode) {
            val active = Color.parseColor("#FF3B5C")
            val inactive = Color.parseColor("#F3F4F6")
            btnModeVertical.setBackgroundColor(if (mode == ScrollMode.VERTICAL) active else inactive)
            btnModeVertical.setTextColor(if (mode == ScrollMode.VERTICAL) Color.WHITE else Color.parseColor("#1F2329"))
            btnModePagedH.setBackgroundColor(if (mode == ScrollMode.PAGED_HORIZONTAL) active else inactive)
            btnModePagedH.setTextColor(if (mode == ScrollMode.PAGED_HORIZONTAL) Color.WHITE else Color.parseColor("#1F2329"))
            btnModePagedV.setBackgroundColor(if (mode == ScrollMode.VERTICAL_PAGE) active else inactive)
            btnModePagedV.setTextColor(if (mode == ScrollMode.VERTICAL_PAGE) Color.WHITE else Color.parseColor("#1F2329"))
        }
        highlightModeButtons(prefs.scrollMode)
        btnModeVertical.setOnClickListener {
            highlightModeButtons(ScrollMode.VERTICAL)
            updateAndReload(prefs.copy(scrollMode = ScrollMode.VERTICAL, pagedMode = false))
        }
        btnModePagedH.setOnClickListener {
            highlightModeButtons(ScrollMode.PAGED_HORIZONTAL)
            updateAndReload(prefs.copy(scrollMode = ScrollMode.PAGED_HORIZONTAL, pagedMode = true))
        }
        btnModePagedV.setOnClickListener {
            highlightModeButtons(ScrollMode.VERTICAL_PAGE)
            updateAndReload(prefs.copy(scrollMode = ScrollMode.VERTICAL_PAGE, pagedMode = false))
        }

        // TTS Tab controls
        tvTtsSpeedLabel.text = String.format(Locale.US, "Tốc độ giọng đọc: %.2fx", ttsSpeed)
        seekTtsSpeed.progress = (((ttsSpeed - 0.8f) / 0.1f).toInt()).coerceIn(0, 12)
        seekTtsSpeed.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                if (fromUser) {
                    val v = 0.8f + p * 0.1f
                    tvTtsSpeedLabel.text = String.format(Locale.US, "Tốc độ giọng đọc: %.1fx", v)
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
            tvSleepTimerStatus.text = if (sleepTimerMinutes > 0) "Hẹn giờ tắt: sau $sleepTimerMinutes phút" else "Hẹn giờ tắt: đang tắt"
        }
        fun setSleepMinutes(mins: Int) {
            sleepTimerMinutes = mins
            mainHandler.removeCallbacks(sleepTimerRunnable)
            if (mins > 0) {
                mainHandler.postDelayed(sleepTimerRunnable, mins * 60_000L)
                Toast.makeText(this, "Sẽ tự dừng đọc sau $mins phút", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "Đã tắt hẹn giờ đọc sách", Toast.LENGTH_SHORT).show()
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
            Toast.makeText(this, if (checked) "Đã khoá xoay màn hình" else "Đã mở khoá xoay màn hình", Toast.LENGTH_SHORT).show()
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

        val tabLayout = view.findViewById<TabLayout>(R.id.tocTabLayout)
        val etTocSearch = view.findViewById<EditText>(R.id.etTocSearch)
        val lv = view.findViewById<ListView>(R.id.lvToc)
        val empty = view.findViewById<TextView>(R.id.tvTocEmpty)
        val btnExport = view.findViewById<Button>(R.id.btnExportBookmarks)
        btnExport.setOnClickListener { shareBookmarks() }

        tabLayout.addTab(tabLayout.newTab().setText("Mục lục (${doc.toc.size})"))
        tabLayout.addTab(tabLayout.newTab().setText("Đánh dấu (${bookmarks.size})"))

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
                empty.text = if (doc.toc.isEmpty()) "Sách này không có mục lục." else "Không tìm thấy chương khớp."
            } else {
                lv.visibility = View.VISIBLE
                empty.visibility = View.GONE
                val labels = filtered.map {
                    val indent = "  ".repeat(it.depth.coerceAtMost(3))
                    val mark = if (it.chapterIndex == currentChapter) "▸ " else ""
                    "$indent$mark${it.title}"
                }
                lv.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, labels)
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
                    empty.text = "Chưa có trang đánh dấu nào."
                } else {
                    lv.visibility = View.VISIBLE
                    empty.visibility = View.GONE
                    val labels = bookmarks.map { "🔖 ${it.label}" }
                    lv.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, labels)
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
            hint = "Nhập từ khóa cần tìm trong sách…"
            setPadding(48, 32, 48, 24)
        }
        AlertDialog.Builder(this)
            .setTitle("Tìm trong sách")
            .setView(input)
            .setPositiveButton("Tìm") { _, _ ->
                val q = input.text.toString().trim()
                if (q.length < 2) {
                    Toast.makeText(this, "Vui lòng nhập ít nhất 2 ký tự.", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                Toast.makeText(this, "Đang tìm \"$q\"…", Toast.LENGTH_SHORT).show()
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
                            hits.add(i to "Chương ${i + 1}: …$snippet…")
                            if (hits.size >= 40) break
                        }
                    }
                    runOnUiThread {
                        if (hits.isEmpty()) {
                            Toast.makeText(this, "Không tìm thấy \"$q\".", Toast.LENGTH_SHORT).show()
                        } else {
                            AlertDialog.Builder(this)
                                .setTitle("Kết quả (${hits.size})")
                                .setItems(hits.map { it.second }.toTypedArray()) { _, which ->
                                    loadChapter(hits[which].first, 0f, highlight = q)
                                }
                                .setNegativeButton("Đóng", null)
                                .show()
                        }
                    }
                }
            }
            .setNegativeButton("Hủy", null)
            .show()
    }

    private fun injectReaderStyles(rawHtml: String): String {
        val t = prefs.theme
        val align = if (prefs.justify) "justify" else "left"
        val pagedCss = if (prefs.pagedMode) {
            """
            html, body {
                height: 100vh !important;
                overflow: hidden !important;
                margin: 0 !important;
                padding: 0 !important;
            }
            #__ebook_wrap {
                box-sizing: border-box;
                height: 100vh;
                padding: 8px ${prefs.marginDp}px;
                column-gap: ${prefs.marginDp * 2}px;
                column-fill: auto;
            }
            """.trimIndent()
        } else {
            """
            html {
                margin: 0 !important;
                padding: 0 !important;
            }
            body {
                margin: 0 !important;
                padding: 8px ${prefs.marginDp}px 56px ${prefs.marginDp}px !important;
            }
            """.trimIndent()
        }

        val css = """
        <style id="__reader_style">
            html, body {
                background-color: ${t.bgHex} !important;
                color: ${t.textHex} !important;
                font-family: ${prefs.font.cssFamily} !important;
                font-size: ${prefs.fontSizeSp}px !important;
                line-height: ${prefs.lineHeight} !important;
                text-align: $align !important;
                word-wrap: break-word !important;
                -webkit-text-size-adjust: none !important;
                -webkit-user-select: none;
                user-select: none;
                -webkit-touch-callout: none;
            }
            body.__selectable, body.__selectable * {
                -webkit-user-select: text !important;
                user-select: text !important;
                -webkit-touch-callout: default !important;
            }
            $pagedCss
            div, section, article, main {
                margin-left: 0 !important;
                margin-right: 0 !important;
                padding-left: 0 !important;
                padding-right: 0 !important;
            }
            p {
                margin: 0.08em 0 !important;
                padding: 0 !important;
            }
            br {
                line-height: 0.45 !important;
            }
            p, div, li {
                color: ${t.textHex} !important;
                background-color: transparent !important;
                font-family: inherit !important;
                line-height: inherit !important;
            }
            span {
                color: ${t.textHex} !important;
                font-family: inherit !important;
                line-height: inherit !important;
            }
            h1, h2, h3, h4 {
                color: ${t.textHex} !important;
                line-height: 1.2 !important;
                margin: 0.4em 0 0.15em 0 !important;
                text-align: left !important;
            }
            body span.__tts_sent.__tts_active, .__tts_active {
                background-color: ${if (t.isDark) "#6B5B1A" else "#FFE57F"} !important;
                color: ${if (t.isDark) "#FFFFFF" else "#1F2329"} !important;
                border-radius: 3px !important;
                padding: 1px 0 !important;
            }
            a { color: ${t.linkHex} !important; }
            img, svg {
                max-width: 100% !important;
                height: auto !important;
                display: block !important;
                margin: 12px auto !important;
            }
            mark.__hl {
                background-color: #FFD166 !important;
                color: #1F2329 !important;
                border-radius: 3px;
                padding: 0 2px;
            }
        </style>
        """.trimIndent()

        val js = """
        <script id="__reader_js">
        (function() {
            var paged = false;
            var curPage = 0;
            var totalPages = 1;
            var pageWidth = window.innerWidth || 360;

            function reportProgress() {
                if (!window.AndroidReader) return;
                var frac = 0;
                if (paged) {
                    frac = totalPages > 1 ? (curPage / (totalPages - 1)) : 0;
                } else {
                    var maxScroll = Math.max(1, document.documentElement.scrollHeight - window.innerHeight);
                    frac = Math.min(1, Math.max(0, window.scrollY / maxScroll));
                }
                window.AndroidReader.onProgress(frac);
            }

            window.__setSelectable = function(on) {
                if (on) {
                    document.body.classList.add('__selectable');
                } else {
                    document.body.classList.remove('__selectable');
                    if (window.getSelection) window.getSelection().removeAllRanges();
                }
            };

            function scrollToAnchorOrFrac(startFrac, anchorId) {
                var targetEl = null;
                if (anchorId && anchorId.length > 0) {
                    targetEl = document.getElementById(anchorId) || (document.getElementsByName(anchorId) || [])[0];
                }
                if (paged) {
                    var wrap = document.getElementById('__ebook_wrap');
                    if (wrap) {
                        wrap.style.columnWidth = (pageWidth - ${prefs.marginDp * 2}) + 'px';
                        wrap.style.width = '100%';
                        var sw = wrap.scrollWidth;
                        totalPages = Math.max(1, Math.round(sw / pageWidth));
                        if (targetEl) {
                            var rect = targetEl.getBoundingClientRect();
                            var wrapRect = wrap.getBoundingClientRect();
                            var offsetX = rect.left - wrapRect.left;
                            curPage = Math.min(totalPages - 1, Math.max(0, Math.floor(offsetX / pageWidth)));
                        } else {
                            curPage = Math.min(totalPages - 1, Math.max(0, Math.round(startFrac * (totalPages - 1))));
                        }
                        wrap.style.transform = 'translateX(' + (-curPage * pageWidth) + 'px)';
                    }
                } else {
                    if (targetEl) {
                        targetEl.scrollIntoView({ behavior: 'auto', block: 'start' });
                    } else {
                        var maxScroll = Math.max(0, document.documentElement.scrollHeight - window.innerHeight);
                        window.scrollTo(0, Math.round(startFrac * maxScroll));
                    }
                }
            }

            window.__readerInit = function(isPaged, startFrac, anchorId) {
                paged = !!isPaged;
                pageWidth = window.innerWidth || 360;
                scrollToAnchorOrFrac(startFrac, anchorId);
                // Retry for very large chapters whose layout settles slightly later
                if (anchorId && anchorId.length > 0) {
                    setTimeout(function() { scrollToAnchorOrFrac(startFrac, anchorId); }, 160);
                    setTimeout(function() { scrollToAnchorOrFrac(startFrac, anchorId); }, 450);
                }
                setTimeout(reportProgress, 200);
            };

            // --- Universal text-node TTS engine (reads EVERY word in ANY HTML structure!) ---
            var ttsSpans = [];
            var ttsSpanIdx = 0;

            function clearTtsHighlight() {
                var prev = document.querySelectorAll('.__tts_active');
                for (var i = 0; i < prev.length; i++) prev[i].classList.remove('__tts_active');
            }

            function splitSentences(text) {
                var m = text.match(/[^.!?;…\n]+[.!?;…]*\s*/g);
                if (!m) return [text];
                var out = [];
                for (var i = 0; i < m.length; i++) {
                    if (m[i].trim().length > 0) out.push(m[i]);
                }
                return out.length > 0 ? out : [text];
            }

            function isSkippableParent(node) {
                var p = node.parentNode;
                while (p && p !== document.body) {
                    var tag = (p.tagName || '').toUpperCase();
                    if (tag === 'SCRIPT' || tag === 'STYLE' || tag === 'NOSCRIPT' || tag === 'HEAD') return true;
                    p = p.parentNode;
                }
                return false;
            }

            function ensureTtsSpans() {
                var existing = document.querySelectorAll('span.__tts_sent');
                if (existing.length > 0) return existing;

                var root = document.getElementById('__ebook_wrap') || document.body;
                var textNodes = [];
                var walker = document.createTreeWalker(root, NodeFilter.SHOW_TEXT, null, false);
                var n;
                while ((n = walker.nextNode())) {
                    if (isSkippableParent(n)) continue;
                    if ((n.nodeValue || '').trim().length > 0) textNodes.push(n);
                }

                for (var i = 0; i < textNodes.length; i++) {
                    var tn = textNodes[i];
                    var sents = splitSentences(tn.nodeValue || '');
                    var frag = document.createDocumentFragment();
                    for (var j = 0; j < sents.length; j++) {
                        var sp = document.createElement('span');
                        sp.className = '__tts_sent';
                        sp.textContent = sents[j];
                        frag.appendChild(sp);
                    }
                    if (tn.parentNode) tn.parentNode.replaceChild(frag, tn);
                }
                return document.querySelectorAll('span.__tts_sent');
            }

            function focusAndSpeakCurrent() {
                while (ttsSpanIdx < ttsSpans.length) {
                    var candTxt = (ttsSpans[ttsSpanIdx].innerText || ttsSpans[ttsSpanIdx].textContent || '').trim();
                    if (candTxt.length > 0) break;
                    ttsSpanIdx++;
                }
                if (ttsSpanIdx >= ttsSpans.length) {
                    clearTtsHighlight();
                    if (window.AndroidReader) window.AndroidReader.onTtsChapterEnd();
                    return;
                }
                clearTtsHighlight();
                var span = ttsSpans[ttsSpanIdx];
                span.classList.add('__tts_active');
                if (paged) {
                    var wrap = document.getElementById('__ebook_wrap');
                    if (wrap) {
                        var rect = span.getBoundingClientRect();
                        var wrapRect = wrap.getBoundingClientRect();
                        var targetPage = Math.min(totalPages - 1, Math.max(0, Math.floor((rect.left - wrapRect.left) / pageWidth)));
                        if (targetPage !== curPage) {
                            curPage = targetPage;
                            wrap.style.transform = 'translateX(' + (-curPage * pageWidth) + 'px)';
                        }
                    }
                } else {
                    span.scrollIntoView({ behavior: 'smooth', block: 'center' });
                }
                reportProgress();
                var txt = (span.innerText || span.textContent || '').trim();
                if (window.AndroidReader) window.AndroidReader.onTtsSpeak(txt);
            }

            window.__ttsStart = function() {
                ttsSpans = ensureTtsSpans();
                if (!ttsSpans || ttsSpans.length === 0) {
                    if (window.AndroidReader) window.AndroidReader.onTtsChapterEnd();
                    return;
                }
                // Pick the FIRST sentence span currently visible in the user's viewport/page!
                var startIdx = 0;
                if (paged) {
                    var wrap = document.getElementById('__ebook_wrap');
                    var wl = wrap ? wrap.getBoundingClientRect().left : 0;
                    var mn = curPage * pageWidth;
                    var mx = mn + pageWidth;
                    for (var i = 0; i < ttsSpans.length; i++) {
                        var r = ttsSpans[i].getBoundingClientRect();
                        var rl = r.left - wl;
                        var rr = r.right - wl;
                        if (rr > mn + 6 && rl < mx - 6 && r.bottom > 10) {
                            startIdx = i;
                            break;
                        }
                    }
                } else {
                    for (var j = 0; j < ttsSpans.length; j++) {
                        var sr = ttsSpans[j].getBoundingClientRect();
                        if (sr.bottom > 18 && sr.top >= -4 && sr.top < window.innerHeight) {
                            startIdx = j;
                            break;
                        }
                    }
                }
                ttsSpanIdx = startIdx;
                focusAndSpeakCurrent();
            };

            window.__ttsNext = function() {
                ttsSpanIdx++;
                focusAndSpeakCurrent();
            };

            window.__ttsStop = function() {
                clearTtsHighlight();
            };

            window.__readerNextPage = function() {
                if (paged) {
                    if (curPage >= totalPages - 1) return true;
                    curPage++;
                    var wrap = document.getElementById('__ebook_wrap');
                    if (wrap) wrap.style.transform = 'translateX(' + (-curPage * pageWidth) + 'px)';
                    reportProgress();
                    return false;
                } else {
                    var maxScroll = document.documentElement.scrollHeight - window.innerHeight;
                    if (window.scrollY >= maxScroll - 8) return true;
                    var step = Math.round(window.innerHeight * ${if (prefs.scrollMode == ScrollMode.VERTICAL_PAGE) "0.985" else "0.96"});
                    window.scrollBy(0, step);
                    reportProgress();
                    return false;
                }
            };

            window.__readerPrevPage = function() {
                if (paged) {
                    if (curPage <= 0) return true;
                    curPage--;
                    var wrap = document.getElementById('__ebook_wrap');
                    if (wrap) wrap.style.transform = 'translateX(' + (-curPage * pageWidth) + 'px)';
                    reportProgress();
                    return false;
                } else {
                    if (window.scrollY <= 8) return true;
                    var step = Math.round(window.innerHeight * ${if (prefs.scrollMode == ScrollMode.VERTICAL_PAGE) "0.985" else "0.96"});
                    window.scrollBy(0, -step);
                    reportProgress();
                    return false;
                }
            };

            window.__readerHighlight = function(query) {
                if (!query) return;
                try {
                    window.find(query, false, false, true);
                } catch(e) {}
            };

            var scrollTimer = null;
            window.addEventListener('scroll', function() {
                if (paged) return;
                clearTimeout(scrollTimer);
                scrollTimer = setTimeout(reportProgress, 180);
            });
        })();
        </script>
        """.trimIndent()

        var html = rawHtml
        if (prefs.pagedMode) {
            val bodyOpen = Regex("(?is)<body[^>]*>")
            val bodyClose = Regex("(?is)</body>")
            val openMatch = bodyOpen.find(html)
            val closeMatch = bodyClose.find(html)
            if (openMatch != null && closeMatch != null && closeMatch.range.first > openMatch.range.last) {
                html = html.substring(0, closeMatch.range.first) + "</div>" + html.substring(closeMatch.range.first)
                html = html.substring(0, openMatch.range.last + 1) + "<div id=\"__ebook_wrap\">" + html.substring(openMatch.range.last + 1)
            } else {
                html = "<div id=\"__ebook_wrap\">$html</div>"
            }
        }

        val viewport = "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no\"/>"
        // Use plain indexOf/substring (NEVER Regex.replaceFirst) so backslashes like \n and \s in JS stay intact!
        val headCloseIdx = html.indexOf("</head>", ignoreCase = true)
        if (headCloseIdx >= 0) {
            html = html.substring(0, headCloseIdx) + viewport + "\n" + css + "\n" + html.substring(headCloseIdx)
            val bodyCloseIdx = html.lastIndexOf("</body>", ignoreCase = true)
            return if (bodyCloseIdx >= 0) {
                html.substring(0, bodyCloseIdx) + js + "\n" + html.substring(bodyCloseIdx)
            } else {
                html + "\n" + js
            }
        }
        return "<!DOCTYPE html><html><head><meta charset=\"utf-8\"/>$viewport$css</head><body>$html$js</body></html>"
    }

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
        fun onTtsSpeak(sentence: String) {
            runOnUiThread { speakSentenceFromDom(sentence) }
        }

        @JavascriptInterface
        fun onTtsChapterEnd() {
            runOnUiThread { onTtsChapterFinished() }
        }
    }
}
