package com.example.ebookreader

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrixColorFilter
import android.graphics.pdf.PdfRenderer
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.util.LruCache
import android.view.GestureDetector
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import android.content.pm.ActivityInfo
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.ebookreader.data.BookRepository
import com.example.ebookreader.data.ReaderPrefsStore
import com.example.ebookreader.model.BookItem
import com.example.ebookreader.model.ReaderPrefs
import java.io.File
import kotlin.math.abs

class PdfReaderActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_BOOK_ID = "extra_book_id"
    }

    private lateinit var repo: BookRepository
    private lateinit var prefsStore: ReaderPrefsStore
    private lateinit var prefs: ReaderPrefs

    private var bookItem: BookItem? = null
    private var fileDescriptor: ParcelFileDescriptor? = null
    private var renderer: PdfRenderer? = null
    private lateinit var layoutManager: LinearLayoutManager

    // Memory-safe page bitmap cache (capped at max 48 MB or 1/6 heap)
    private lateinit var pageCache: LruCache<Int, Bitmap>

    // Pinch-to-zoom state applied smoothly to rvPages
    private var zoomScale = 1.0f
    private var panX = 0f
    private lateinit var scaleDetector: ScaleGestureDetector
    private lateinit var doubleTapDetector: GestureDetector
    private var lastPanX = 0f

    private lateinit var rvPages: RecyclerView
    private lateinit var tvFooterPage: TextView
    private lateinit var tvFooterPercent: TextView
    private lateinit var brightnessHud: LinearLayout
    private lateinit var tvBrightnessText: TextView
    private lateinit var pbBrightness: ProgressBar
    private lateinit var topBar: LinearLayout
    private lateinit var bottomBar: LinearLayout
    private lateinit var tvTitle: TextView
    private lateinit var btnNight: TextView
    private lateinit var seekPage: SeekBar
    private lateinit var tvBottomInfo: TextView

    private var currentPage = 0
    private var pageCount = 1
    private var nightInvert = false
    private var overlayVisible = false
    private var sessionStartMs = 0L

    private val mainHandler = Handler(Looper.getMainLooper())
    private var touchSlop = 16
    private var downX = 0f
    private var downY = 0f
    private var downTime = 0L
    private var startBrightness = 0.5f
    private var isAdjustingBrightness = false
    private var longPressArmed = false
    private var movedTooFar = false
    private val hideHudRunnable = Runnable { brightnessHud.visibility = View.GONE }
    private val longPressBrightnessRunnable = Runnable {
        if (!movedTooFar && zoomScale <= 1.05f) {
            longPressArmed = true
            isAdjustingBrightness = true
            startBrightness = effectiveBrightness()
            rvPages.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            showBrightnessHud(startBrightness)
        }
    }

    private val invertFilter = ColorMatrixColorFilter(
        floatArrayOf(
            -1f, 0f, 0f, 0f, 240f,
            0f, -1f, 0f, 0f, 240f,
            0f, 0f, -1f, 0f, 232f,
            0f, 0f, 0f, 1f, 0f
        )
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_pdf_reader)

        val maxMemKb = (Runtime.getRuntime().maxMemory() / 1024L).toInt()
        val cacheKb = (maxMemKb / 6).coerceIn(8 * 1024, 48 * 1024)
        pageCache = object : LruCache<Int, Bitmap>(cacheKb) {
            override fun sizeOf(key: Int, value: Bitmap): Int = value.byteCount / 1024
        }

        repo = BookRepository(this)
        prefsStore = ReaderPrefsStore(this)
        prefs = prefsStore.load()
        nightInvert = getSharedPreferences("pdf_prefs", MODE_PRIVATE).getBoolean("night_invert", false)
        touchSlop = ViewConfiguration.get(this).scaledTouchSlop

        val bookId = intent.getStringExtra(EXTRA_BOOK_ID)
        val item = bookId?.let { repo.getBookById(it) }
        if (item == null || !File(item.filePath).exists()) {
            Toast.makeText(this, "Không tìm thấy file PDF.", Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        bookItem = item
        currentPage = item.currentChapter

        bindViews()
        setupZoomDetectors()
        applyWindowPrefs()
        openPdf(File(item.filePath))
    }

    override fun onResume() {
        super.onResume()
        sessionStartMs = System.currentTimeMillis()
    }

    override fun onPause() {
        mainHandler.removeCallbacks(longPressBrightnessRunnable)
        saveProgress()
        super.onPause()
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        pageCache.evictAll()
        try {
            renderer?.close()
            fileDescriptor?.close()
        } catch (_: Exception) {
        }
        super.onDestroy()
    }

    private fun setupZoomDetectors() {
        scaleDetector = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val next = (zoomScale * detector.scaleFactor).coerceIn(1.0f, 3.0f)
                zoomScale = next
                applyZoomTransform()
                return true
            }
        })
        doubleTapDetector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDoubleTap(e: MotionEvent): Boolean {
                zoomScale = if (zoomScale > 1.2f) 1.0f else 2.0f
                if (zoomScale <= 1.01f) panX = 0f
                applyZoomTransform()
                return true
            }
        })
    }

    private fun applyZoomTransform() {
        rvPages.scaleX = zoomScale
        rvPages.scaleY = zoomScale
        val maxPan = (rvPages.width * (zoomScale - 1f)) / 2f
        panX = panX.coerceIn(-maxPan, maxPan)
        rvPages.translationX = panX
    }

    private fun bindViews() {
        rvPages = findViewById(R.id.rvPdfPages)
        tvFooterPage = findViewById(R.id.tvPdfFooterPage)
        tvFooterPercent = findViewById(R.id.tvPdfFooterPercent)
        brightnessHud = findViewById(R.id.pdfBrightnessHud)
        tvBrightnessText = findViewById(R.id.tvPdfBrightnessText)
        pbBrightness = findViewById(R.id.pbPdfBrightness)
        topBar = findViewById(R.id.pdfTopBar)
        bottomBar = findViewById(R.id.pdfBottomBar)
        tvTitle = findViewById(R.id.tvPdfTitle)
        btnNight = findViewById(R.id.btnPdfNight)
        seekPage = findViewById(R.id.seekPdfPage)
        tvBottomInfo = findViewById(R.id.tvPdfBottomInfo)

        tvTitle.text = bookItem?.title.orEmpty()
        updateNightLabel()

        findViewById<ImageButton>(R.id.btnPdfBack).setOnClickListener {
            saveProgress()
            finish()
        }
        btnNight.setOnClickListener {
            nightInvert = !nightInvert
            getSharedPreferences("pdf_prefs", MODE_PRIVATE).edit().putBoolean("night_invert", nightInvert).apply()
            updateNightLabel()
            rvPages.adapter?.notifyDataSetChanged()
        }
        findViewById<ImageButton>(R.id.btnPdfPrev).setOnClickListener { jumpToPage(currentPage - 1) }
        findViewById<ImageButton>(R.id.btnPdfNext).setOnClickListener { jumpToPage(currentPage + 1) }

        seekPage.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) tvBottomInfo.text = "Trang ${progress + 1} / $pageCount"
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {
                sb?.let { jumpToPage(it.progress) }
            }
        })

        layoutManager = LinearLayoutManager(this)
        rvPages.layoutManager = layoutManager
        rvPages.setItemViewCacheSize(3)
        rvPages.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                val pos = layoutManager.findFirstVisibleItemPosition()
                if (pos >= 0 && pos != currentPage) {
                    currentPage = pos
                    updatePageLabels()
                }
            }
        })

        rvPages.setOnTouchListener { _, ev -> handleTouch(ev) }
    }

    private fun openPdf(file: File) {
        try {
            fileDescriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            renderer = PdfRenderer(fileDescriptor!!)
            pageCount = (renderer?.pageCount ?: 1).coerceAtLeast(1)
            currentPage = currentPage.coerceIn(0, pageCount - 1)
            seekPage.max = (pageCount - 1).coerceAtLeast(0)
            rvPages.adapter = PdfPageAdapter()
            rvPages.scrollToPosition(currentPage)
            updatePageLabels()
        } catch (e: Exception) {
            Toast.makeText(this, "Không mở được PDF: ${e.message}", Toast.LENGTH_LONG).show()
            finish()
        }
    }

    private fun jumpToPage(index: Int) {
        val safe = index.coerceIn(0, (pageCount - 1).coerceAtLeast(0))
        currentPage = safe
        layoutManager.scrollToPositionWithOffset(safe, 0)
        updatePageLabels()
        saveProgress()
    }

    private fun updatePageLabels() {
        val pct = if (pageCount <= 1) 100 else (((currentPage + 1).toFloat() / pageCount) * 100f).toInt().coerceIn(1, 100)
        tvFooterPage.text = "Trang ${currentPage + 1} / $pageCount"
        tvFooterPercent.text = "$pct%"
        tvBottomInfo.text = "Trang ${currentPage + 1} / $pageCount · $pct%"
        seekPage.progress = currentPage
    }

    private fun updateNightLabel() {
        btnNight.text = if (nightInvert) "☀ Chế độ sáng" else "🌙 Chế độ đêm"
    }

    private fun handleTouch(ev: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(ev)
        doubleTapDetector.onTouchEvent(ev)
        if (scaleDetector.isInProgress) {
            mainHandler.removeCallbacks(longPressBrightnessRunnable)
            return true
        }

        val w = rvPages.width.coerceAtLeast(1)
        val h = rvPages.height.coerceAtLeast(1)
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x
                downY = ev.y
                lastPanX = ev.x
                downTime = ev.eventTime
                movedTooFar = false
                longPressArmed = false
                isAdjustingBrightness = false
                startBrightness = effectiveBrightness()
                mainHandler.removeCallbacks(longPressBrightnessRunnable)
                if (zoomScale <= 1.05f) {
                    mainHandler.postDelayed(longPressBrightnessRunnable, 220L)
                }
                return false
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = ev.x - downX
                val dy = ev.y - downY
                if (abs(dx) > touchSlop || abs(dy) > touchSlop) {
                    movedTooFar = true
                    if (!longPressArmed) mainHandler.removeCallbacks(longPressBrightnessRunnable)
                }
                // Horizontal panning when zoomed in
                if (zoomScale > 1.05f) {
                    val stepX = ev.x - lastPanX
                    lastPanX = ev.x
                    panX += stepX * zoomScale
                    applyZoomTransform()
                    return false
                }
                val leftEdge = downX < w * 0.24f
                if (!isAdjustingBrightness && leftEdge && abs(dy) > touchSlop && abs(dy) > abs(dx) * 1.15f) {
                    isAdjustingBrightness = true
                    startBrightness = effectiveBrightness()
                    downY = ev.y
                }
                if (isAdjustingBrightness) {
                    val delta = (downY - ev.y) / (h * 0.65f)
                    val next = (startBrightness + delta).coerceIn(0.01f, 1.0f)
                    applyBrightness(next, false)
                    showBrightnessHud(next)
                    return true
                }
                return false
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                mainHandler.removeCallbacks(longPressBrightnessRunnable)
                if (isAdjustingBrightness) {
                    isAdjustingBrightness = false
                    longPressArmed = false
                    applyBrightness(effectiveBrightness(), true)
                    mainHandler.removeCallbacks(hideHudRunnable)
                    mainHandler.postDelayed(hideHudRunnable, 900L)
                    return true
                }
                if (ev.actionMasked == MotionEvent.ACTION_UP && ev.eventTime - downTime < 280 && !movedTooFar) {
                    val rx = ev.x / w
                    if (rx in 0.28f..0.72f) {
                        overlayVisible = !overlayVisible
                        val v = if (overlayVisible) View.VISIBLE else View.GONE
                        topBar.visibility = v
                        bottomBar.visibility = v
                        applySystemBarsVisibility(show = overlayVisible)
                        return true
                    }
                }
                return false
            }
        }
        return false
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (prefs.volumeKeysTurnPage && event.action == KeyEvent.ACTION_DOWN) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_VOLUME_DOWN -> {
                    jumpToPage(currentPage + 1)
                    return true
                }
                KeyEvent.KEYCODE_VOLUME_UP -> {
                    jumpToPage(currentPage - 1)
                    return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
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
        mainHandler.removeCallbacks(hideHudRunnable)
        val pct = (value * 100).toInt().coerceIn(1, 100)
        tvBrightnessText.text = "☀ $pct%"
        pbBrightness.progress = pct
        brightnessHud.visibility = View.VISIBLE
    }

    private fun applyWindowPrefs() {
        if (prefs.keepScreenOn) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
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
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            }
        }
    }

    private fun saveProgress() {
        val item = bookItem ?: return
        val now = System.currentTimeMillis()
        val elapsedSec = if (sessionStartMs > 0L) ((now - sessionStartMs) / 1000L).coerceIn(0L, 3600L) else 0L
        sessionStartMs = now
        val frac = if (pageCount <= 1) 1f else 0f
        repo.updateProgress(item.id, currentPage, frac, pageCount, elapsedSec)
    }

    private inner class PdfPageAdapter : RecyclerView.Adapter<PdfPageAdapter.PageVH>() {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PageVH {
            val iv = ImageView(parent.context).apply {
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { setMargins(0, 0, 0, 12) }
                adjustViewBounds = true
                scaleType = ImageView.ScaleType.FIT_CENTER
                setBackgroundColor(Color.WHITE)
            }
            return PageVH(iv)
        }

        override fun onBindViewHolder(holder: PageVH, position: Int) {
            val cached = pageCache.get(position)
            if (cached != null && !cached.isRecycled) {
                holder.iv.setImageBitmap(cached)
                holder.iv.colorFilter = if (nightInvert) invertFilter else null
                return
            }

            val r = renderer ?: return
            val targetW = resources.displayMetrics.widthPixels.coerceIn(720, 1440)
            try {
                r.openPage(position).use { page ->
                    val scale = targetW.toFloat() / page.width.toFloat()
                    val bmpW = targetW
                    val bmpH = (page.height * scale).toInt().coerceAtLeast(100)
                    val bmp = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
                    val canvas = Canvas(bmp)
                    canvas.drawColor(Color.WHITE)
                    page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    pageCache.put(position, bmp)
                    holder.iv.setImageBitmap(bmp)
                    holder.iv.colorFilter = if (nightInvert) invertFilter else null
                }
            } catch (_: Exception) {
            }
        }

        override fun onViewRecycled(holder: PageVH) {
            holder.iv.setImageDrawable(null)
            super.onViewRecycled(holder)
        }

        override fun getItemCount(): Int = pageCount

        inner class PageVH(val iv: ImageView) : RecyclerView.ViewHolder(iv)
    }
}
