package com.example.ebookreader

import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import androidx.cardview.widget.CardView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.ebookreader.data.BookRepository
import com.example.ebookreader.model.BookItem
import com.example.ebookreader.ui.BookAdapter
import com.example.ebookreader.ui.ShelfAdapter
import com.example.ebookreader.ui.ShelfRow
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.google.android.material.tabs.TabLayout
import java.util.Locale
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var repo: BookRepository
    private lateinit var bookAdapter: BookAdapter
    private lateinit var shelfAdapter: ShelfAdapter

    private lateinit var btnSync: ImageButton
    private lateinit var btnViewToggle: ImageButton
    private lateinit var btnSearch: ImageButton
    private lateinit var btnSort: ImageButton
    private lateinit var etSearch: EditText
    private lateinit var cardRecent: CardView
    private lateinit var imgRecentCover: ImageView
    private lateinit var tvRecentFallback: TextView
    private lateinit var tvRecentTitle: TextView
    private lateinit var tvRecentAuthor: TextView
    private lateinit var pbRecent: ProgressBar
    private lateinit var tvRecentPercent: TextView
    private lateinit var tabLayout: TabLayout
    private lateinit var filterBar: LinearLayout
    private lateinit var tvFilterLabel: TextView
    private lateinit var btnClearFilter: TextView
    private lateinit var recyclerBooks: RecyclerView
    private lateinit var recyclerShelves: RecyclerView
    private lateinit var emptyView: LinearLayout
    private lateinit var importLoading: LinearLayout
    private lateinit var fabImport: FloatingActionButton

    private val executor = Executors.newSingleThreadExecutor()

    private var allBooks: List<BookItem> = emptyList()
    private var currentTab = 0 // 0 = Sách, 1 = Kệ sách
    private var isGridView = false
    private var hideFinishedInMain = true
    private var searchQuery = ""
    private var activeShelfKey: String? = null
    private var activeShelfTitle: String? = null
    private var sortMode = SortMode.RECENT

    private enum class SortMode(val label: String) {
        RECENT("Đọc gần đây"),
        ADDED("Mới thêm"),
        TITLE("Tên sách (A-Z)"),
        PROGRESS("Tiến độ đọc")
    }

    private val importLauncher = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNullOrEmpty()) return@registerForActivityResult
        importUris(uris, openFirstWhenDone = uris.size == 1)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        repo = BookRepository(this)
        bindViews()
        setupTabsAndLists()
        setupActions()
        handleIncomingIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        reloadData()
    }

    override fun onDestroy() {
        executor.shutdownNow()
        super.onDestroy()
    }

    private fun bindViews() {
        btnSync = findViewById(R.id.btnSync)
        btnViewToggle = findViewById(R.id.btnViewToggle)
        btnSearch = findViewById(R.id.btnSearch)
        btnSort = findViewById(R.id.btnSort)
        etSearch = findViewById(R.id.etSearch)
        cardRecent = findViewById(R.id.cardRecent)
        imgRecentCover = findViewById(R.id.imgRecentCover)
        tvRecentFallback = findViewById(R.id.tvRecentFallback)
        tvRecentTitle = findViewById(R.id.tvRecentTitle)
        tvRecentAuthor = findViewById(R.id.tvRecentAuthor)
        pbRecent = findViewById(R.id.pbRecent)
        tvRecentPercent = findViewById(R.id.tvRecentPercent)
        tabLayout = findViewById(R.id.tabLayout)
        filterBar = findViewById(R.id.filterBar)
        tvFilterLabel = findViewById(R.id.tvFilterLabel)
        btnClearFilter = findViewById(R.id.btnClearFilter)
        recyclerBooks = findViewById(R.id.recyclerBooks)
        recyclerShelves = findViewById(R.id.recyclerShelves)
        emptyView = findViewById(R.id.emptyView)
        importLoading = findViewById(R.id.importLoading)
        fabImport = findViewById(R.id.fabImport)
    }

    private fun setupTabsAndLists() {
        tabLayout.addTab(tabLayout.newTab().setText(R.string.tab_books))
        tabLayout.addTab(tabLayout.newTab().setText(R.string.tab_shelves))
        tabLayout.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                currentTab = tab.position
                refreshUi()
            }
            override fun onTabUnselected(tab: TabLayout.Tab) {}
            override fun onTabReselected(tab: TabLayout.Tab) {}
        })

        isGridView = getSharedPreferences("ui_prefs", MODE_PRIVATE).getBoolean("is_grid", false)
        hideFinishedInMain = getSharedPreferences("ui_prefs", MODE_PRIVATE).getBoolean("hide_finished", true)
        bookAdapter = BookAdapter(
            onClick = { openBook(it) },
            onMoreClick = { book, anchor -> showBookMenu(book, anchor) }
        )
        bookAdapter.isGrid = isGridView
        applyLayoutManager()
        recyclerBooks.adapter = bookAdapter

        shelfAdapter = ShelfAdapter(
            onClick = { row ->
                if (row.key == "ADD_SHELF") {
                    showCreateShelfDialog()
                } else {
                    activeShelfKey = row.key
                    activeShelfTitle = row.title
                    tabLayout.getTabAt(0)?.select()
                    currentTab = 0
                    refreshUi()
                }
            },
            onLongClick = { row ->
                if (row.isCustom) {
                    confirmDeleteShelf(row.title)
                }
            }
        )
        recyclerShelves.layoutManager = LinearLayoutManager(this)
        recyclerShelves.adapter = shelfAdapter
    }

    private fun setupActions() {
        fabImport.setOnClickListener {
            if (currentTab == 1) {
                showCreateShelfDialog()
            } else {
                importLauncher.launch(arrayOf("*/*"))
            }
        }

        btnSync.setOnClickListener {
            startActivity(Intent(this, SyncActivity::class.java))
        }

        btnViewToggle.setOnClickListener {
            isGridView = !isGridView
            getSharedPreferences("ui_prefs", MODE_PRIVATE).edit().putBoolean("is_grid", isGridView).apply()
            bookAdapter.isGrid = isGridView
            applyLayoutManager()
            recyclerBooks.adapter = bookAdapter
        }

        btnSearch.setOnClickListener {
            val showing = etSearch.visibility == View.VISIBLE
            if (showing) {
                etSearch.setText("")
                searchQuery = ""
                etSearch.visibility = View.GONE
            } else {
                etSearch.visibility = View.VISIBLE
                etSearch.requestFocus()
            }
        }

        etSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                searchQuery = s?.toString()?.trim().orEmpty()
                refreshUi()
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        btnSort.setOnClickListener { v ->
            val popup = PopupMenu(this, v)
            SortMode.values().forEachIndexed { idx, mode ->
                val title = if (mode == sortMode) "✓ ${mode.label}" else mode.label
                popup.menu.add(0, idx, idx, title)
            }
            popup.menu.add(1, 98, 98, if (hideFinishedInMain) "✓ Ẩn sách đã đọc" else "Ẩn sách đã đọc")
            popup.menu.add(1, 99, 99, "＋ Tạo kệ sách mới")
            popup.menu.add(1, 100, 100, "＋ Thêm sách (.epub/.mobi/.prc/.pdf/.txt)")
            popup.menu.add(1, 101, 101, "🌐 Ngôn ngữ / Language")
            popup.setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    98 -> {
                        hideFinishedInMain = !hideFinishedInMain
                        getSharedPreferences("ui_prefs", MODE_PRIVATE).edit().putBoolean("hide_finished", hideFinishedInMain).apply()
                        refreshUi()
                    }
                    99 -> showCreateShelfDialog()
                    100 -> importLauncher.launch(arrayOf("*/*"))
                    101 -> showAppLanguageDialog()
                    else -> {
                        sortMode = SortMode.values()[item.itemId]
                        refreshUi()
                    }
                }
                true
            }
            popup.show()
        }

        btnClearFilter.setOnClickListener {
            activeShelfKey = null
            activeShelfTitle = null
            refreshUi()
        }
    }

    private fun handleIncomingIntent(intent: Intent?) {
        val uri = intent?.data ?: return
        if (intent.action == Intent.ACTION_VIEW) {
            intent.data = null
            importUris(listOf(uri), openFirstWhenDone = true)
        }
    }

    private fun importUris(uris: List<Uri>, openFirstWhenDone: Boolean) {
        importLoading.visibility = View.VISIBLE
        executor.execute {
            var importedCount = 0
            var firstBook: BookItem? = null
            var lastError: String? = null
            for (uri in uris) {
                val res = repo.importBook(uri)
                res.onSuccess { book ->
                    importedCount++
                    if (firstBook == null) firstBook = book
                }.onFailure { err ->
                    lastError = err.message
                }
            }
            runOnUiThread {
                importLoading.visibility = View.GONE
                reloadData()
                if (importedCount > 0) {
                    Toast.makeText(
                        this,
                        if (importedCount == 1) "Đã thêm: ${firstBook?.title}" else "Đã thêm $importedCount cuốn sách",
                        Toast.LENGTH_SHORT
                    ).show()
                    if (openFirstWhenDone && firstBook != null) {
                        openBook(firstBook!!)
                    }
                } else {
                    Toast.makeText(this, lastError ?: "Không thêm được file đã chọn.", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun reloadData() {
        allBooks = repo.loadBooks()
        refreshUi()
    }

    private fun refreshUi() {
        // Recently Read featured card (prefer unfinished book)
        val recent = allBooks.filter { !it.isFinished && it.lastReadAt > 0L }.maxByOrNull { it.lastReadAt }
            ?: allBooks.filter { !it.isFinished }.maxByOrNull { it.addedAt }
            ?: allBooks.maxByOrNull { it.lastReadAt }
        if (recent != null && currentTab == 0 && searchQuery.isBlank() && activeShelfKey == null) {
            cardRecent.visibility = View.VISIBLE
            tvRecentTitle.text = recent.title
            tvRecentAuthor.text = recent.author
            pbRecent.progress = recent.overallProgress
            tvRecentPercent.text = "${recent.overallProgress}% · ${recent.format}"
            BookAdapter.bindCover(imgRecentCover, tvRecentFallback, recent)
            cardRecent.setOnClickListener { openBook(recent) }
        } else {
            cardRecent.visibility = View.GONE
        }

        // Filter bar
        if (activeShelfKey != null && currentTab == 0) {
            filterBar.visibility = View.VISIBLE
            tvFilterLabel.text = "Kệ: $activeShelfTitle"
        } else {
            filterBar.visibility = View.GONE
        }

        if (currentTab == 0) {
            recyclerShelves.visibility = View.GONE
            val filtered = filterAndSortBooks()
            bookAdapter.submitList(filtered)
            recyclerBooks.visibility = if (filtered.isEmpty()) View.GONE else View.VISIBLE
            emptyView.visibility = if (filtered.isEmpty()) View.VISIBLE else View.GONE
        } else {
            recyclerBooks.visibility = View.GONE
            emptyView.visibility = View.GONE
            recyclerShelves.visibility = View.VISIBLE
            shelfAdapter.submitList(buildShelves())
        }
    }

    private fun filterAndSortBooks(): List<BookItem> {
        var list = allBooks
        when (activeShelfKey) {
            null -> {
                if (hideFinishedInMain && searchQuery.isBlank()) {
                    list = list.filter { !it.isFinished }
                }
            }
            "READING" -> list = list.filter { !it.isFinished && it.overallProgress > 0 }
            "UNREAD" -> list = list.filter { !it.isFinished && it.overallProgress == 0 }
            "FINISHED" -> list = list.filter { it.isFinished }
            "FMT_EPUB" -> list = list.filter { it.format.equals("EPUB", true) }
            "FMT_MOBI" -> list = list.filter { it.format.equals("MOBI", true) }
            "FMT_PRC" -> list = list.filter { it.format.equals("PRC", true) }
            "FMT_PDF" -> list = list.filter { it.format.equals("PDF", true) }
            "FMT_TXT" -> list = list.filter { it.format.equals("TXT", true) }
            else -> {
                if (activeShelfKey!!.startsWith("CUSTOM:")) {
                    val name = activeShelfKey!!.removePrefix("CUSTOM:")
                    list = list.filter { it.shelfName.equals(name, ignoreCase = true) }
                }
            }
        }
        if (searchQuery.isNotBlank()) {
            val q = searchQuery.lowercase(Locale.ROOT)
            list = list.filter {
                it.title.lowercase(Locale.ROOT).contains(q) ||
                    it.author.lowercase(Locale.ROOT).contains(q) ||
                    it.shelfName.lowercase(Locale.ROOT).contains(q)
            }
        }
        return when (sortMode) {
            SortMode.RECENT -> list.sortedWith(compareByDescending<BookItem> { it.lastReadAt }.thenByDescending { it.addedAt })
            SortMode.ADDED -> list.sortedByDescending { it.addedAt }
            SortMode.TITLE -> list.sortedBy { it.title.lowercase(Locale.ROOT) }
            SortMode.PROGRESS -> list.sortedByDescending { it.overallProgress }
        }
    }

    private fun buildShelves(): List<ShelfRow> {
        val rows = mutableListOf<ShelfRow>()
        rows.add(ShelfRow("READING", "Đang đọc", allBooks.count { !it.isFinished && it.overallProgress > 0 }, Color.parseColor("#FF3B5C")))
        rows.add(ShelfRow("UNREAD", "Chưa đọc", allBooks.count { !it.isFinished && it.overallProgress == 0 }, Color.parseColor("#6B7280")))
        rows.add(ShelfRow("FINISHED", "Sách đã đọc", allBooks.count { it.isFinished }, Color.parseColor("#059669")))
        rows.add(ShelfRow("FMT_EPUB", "Định dạng EPUB", allBooks.count { it.format.equals("EPUB", true) }, Color.parseColor("#2563EB")))
        rows.add(ShelfRow("FMT_MOBI", "Định dạng MOBI", allBooks.count { it.format.equals("MOBI", true) }, Color.parseColor("#7C3AED")))
        rows.add(ShelfRow("FMT_PRC", "Định dạng PRC", allBooks.count { it.format.equals("PRC", true) }, Color.parseColor("#D97706")))
        rows.add(ShelfRow("FMT_PDF", "Định dạng PDF", allBooks.count { it.format.equals("PDF", true) }, Color.parseColor("#DC2626")))
        rows.add(ShelfRow("FMT_TXT", "Định dạng TXT", allBooks.count { it.format.equals("TXT", true) }, Color.parseColor("#0D9488")))

        val customShelves = repo.loadCustomShelves()
        for (name in customShelves) {
            val count = allBooks.count { it.shelfName.equals(name, ignoreCase = true) }
            rows.add(ShelfRow("CUSTOM:$name", name, count, Color.parseColor("#EC4899"), isCustom = true))
        }
        rows.add(ShelfRow("ADD_SHELF", "＋ Tạo kệ sách mới", customShelves.size, Color.parseColor("#FF6B6B")))
        return rows
    }

    private fun applyLayoutManager() {
        if (isGridView) {
            recyclerBooks.layoutManager = GridLayoutManager(this, 3)
            btnViewToggle.setImageResource(R.drawable.ic_list_view)
        } else {
            recyclerBooks.layoutManager = LinearLayoutManager(this)
            btnViewToggle.setImageResource(R.drawable.ic_grid_view)
        }
    }

    private fun openBook(book: BookItem) {
        val target = if (book.format.equals("PDF", ignoreCase = true)) {
            PdfReaderActivity::class.java
        } else {
            ReaderActivity::class.java
        }
        val intent = Intent(this, target)
        intent.putExtra(ReaderActivity.EXTRA_BOOK_ID, book.id)
        startActivity(intent)
    }

    private fun showBookMenu(book: BookItem, anchor: View) {
        val popup = PopupMenu(this, anchor)
        popup.menu.add(0, 1, 1, "Đọc sách")
        popup.menu.add(0, 2, 2, "Chuyển vào kệ sách")
        popup.menu.add(0, 3, 3, "Sửa tên / tác giả")
        popup.menu.add(0, 4, 4, if (book.isFinished) "Chuyển lại chưa đọc" else "Đánh dấu đã đọc")
        popup.menu.add(0, 7, 7, "Đọc lại từ đầu (0%)")
        popup.menu.add(0, 5, 5, "Thông tin file")
        popup.menu.add(0, 6, 6, "Xóa khỏi thư viện")
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> openBook(book)
                2 -> showAssignShelfDialog(book)
                3 -> showEditBookDialog(book)
                4 -> {
                    repo.toggleFinished(book.id)
                    reloadData()
                }
                7 -> {
                    repo.resetBookProgress(book.id)
                    reloadData()
                    Toast.makeText(this, "Đã đặt lại tiến độ về 0%", Toast.LENGTH_SHORT).show()
                }
                5 -> showBookInfoDialog(book)
                6 -> confirmDeleteBook(book)
            }
            true
        }
        popup.show()
    }

    private fun showCreateShelfDialog() {
        val input = EditText(this).apply {
            hint = "Ví dụ: Tiểu thuyết, Kiếm hiệp, Yêu thích…"
            setPadding(48, 32, 48, 24)
        }
        AlertDialog.Builder(this)
            .setTitle("Tạo kệ sách mới")
            .setView(input)
            .setPositiveButton("Tạo") { _, _ ->
                val name = input.text.toString().trim()
                if (name.isNotEmpty()) {
                    repo.addCustomShelf(name)
                    reloadData()
                    Toast.makeText(this, "Đã tạo kệ \"$name\"", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Hủy", null)
            .show()
    }

    private fun confirmDeleteShelf(name: String) {
        AlertDialog.Builder(this)
            .setTitle("Xóa kệ sách?")
            .setMessage("Xóa kệ \"$name\"? Sách trong kệ vẫn được giữ nguyên trong thư viện.")
            .setPositiveButton("Xóa") { _, _ ->
                repo.deleteCustomShelf(name)
                if (activeShelfKey == "CUSTOM:$name") {
                    activeShelfKey = null
                    activeShelfTitle = null
                }
                reloadData()
            }
            .setNegativeButton("Hủy", null)
            .show()
    }

    private fun showAssignShelfDialog(book: BookItem) {
        val shelves = repo.loadCustomShelves()
        val options = mutableListOf("(Không xếp kệ)")
        options.addAll(shelves)
        options.add("＋ Tạo kệ mới…")
        val checked = if (book.shelfName.isBlank()) 0 else (shelves.indexOfFirst { it.equals(book.shelfName, true) } + 1).coerceAtLeast(0)

        AlertDialog.Builder(this)
            .setTitle("Chọn kệ cho \"${book.title}\"")
            .setSingleChoiceItems(options.toTypedArray(), checked) { dialog, which ->
                dialog.dismiss()
                when (which) {
                    0 -> {
                        repo.assignShelf(book.id, "")
                        reloadData()
                    }
                    options.lastIndex -> showCreateShelfDialog()
                    else -> {
                        val chosen = options[which]
                        repo.assignShelf(book.id, chosen)
                        reloadData()
                        Toast.makeText(this, "Đã chuyển vào kệ \"$chosen\"", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .setNegativeButton("Đóng", null)
            .show()
    }

    private fun showEditBookDialog(book: BookItem) {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 8)
        }
        val etTitle = EditText(this).apply {
            hint = "Tên sách"
            setText(book.title)
        }
        val etAuthor = EditText(this).apply {
            hint = "Tác giả"
            setText(book.author)
        }
        container.addView(etTitle)
        container.addView(etAuthor)

        AlertDialog.Builder(this)
            .setTitle("Sửa thông tin sách")
            .setView(container)
            .setPositiveButton("Lưu") { _, _ ->
                repo.updateBookMeta(book.id, etTitle.text.toString(), etAuthor.text.toString(), book.shelfName)
                reloadData()
            }
            .setNegativeButton("Hủy", null)
            .show()
    }

    private fun showBookInfoDialog(book: BookItem) {
        val sizeKb = book.fileSize / 1024.0
        val sizeText = if (sizeKb >= 1024) String.format(Locale.US, "%.2f MB", sizeKb / 1024.0) else String.format(Locale.US, "%.0f KB", sizeKb)
        val shelf = if (book.shelfName.isBlank()) "Chưa xếp kệ" else book.shelfName
        val readMins = book.totalReadingSeconds / 60L
        val timeText = if (readMins >= 60) "${readMins / 60} giờ ${readMins % 60} phút" else "$readMins phút"
        AlertDialog.Builder(this)
            .setTitle(book.title)
            .setMessage(
                "Tác giả: ${book.author}\n" +
                    "Định dạng: ${book.format}\n" +
                    "Kệ sách: $shelf\n" +
                    "Dung lượng: $sizeText\n" +
                    "Số chương/phần: ${book.chapterCount}\n" +
                    "Thời gian đã đọc: $timeText\n" +
                    "Tiến độ: ${book.overallProgress}% (Chương ${book.currentChapter + 1}/${book.chapterCount})"
            )
            .setPositiveButton("Đọc ngay") { _, _ -> openBook(book) }
            .setNegativeButton("Đóng", null)
            .show()
    }

    private fun showAppLanguageDialog() {
        val labels = arrayOf("Tiếng Việt", "English", "Theo ngôn ngữ máy (System)")
        val tags = arrayOf("vi", "en", "")
        val cur = AppCompatDelegate.getApplicationLocales().toLanguageTags()
        val checked = when {
            cur.startsWith("en") -> 1
            cur.startsWith("vi") -> 0
            else -> 2
        }
        AlertDialog.Builder(this)
            .setTitle("Ngôn ngữ / App Language")
            .setSingleChoiceItems(labels, checked) { dialog, which ->
                dialog.dismiss()
                val locales = if (tags[which].isEmpty()) {
                    LocaleListCompat.getEmptyLocaleList()
                } else {
                    LocaleListCompat.forLanguageTags(tags[which])
                }
                AppCompatDelegate.setApplicationLocales(locales)
            }
            .setNegativeButton("Đóng", null)
            .show()
    }

    private fun confirmDeleteBook(book: BookItem) {
        AlertDialog.Builder(this)
            .setTitle("Xóa sách?")
            .setMessage("Bạn có chắc muốn xóa \"${book.title}\" khỏi thư viện?")
            .setPositiveButton("Xóa") { _, _ ->
                repo.deleteBook(book.id)
                reloadData()
            }
            .setNegativeButton("Hủy", null)
            .show()
    }
}
