package com.example.ebookreader.ui

import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.example.ebookreader.R
import com.example.ebookreader.model.BookItem
import java.io.File
import kotlin.math.abs

class BookAdapter(
    private val onClick: (BookItem) -> Unit,
    private val onMoreClick: (BookItem, View) -> Unit
) : RecyclerView.Adapter<BookAdapter.VH>() {

    private var items: List<BookItem> = emptyList()
    var isGrid: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                notifyDataSetChanged()
            }
        }

    fun submitList(list: List<BookItem>) {
        items = list
        notifyDataSetChanged()
    }

    override fun getItemViewType(position: Int): Int = if (isGrid) 1 else 0

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val layout = if (viewType == 1) R.layout.item_book_grid else R.layout.item_book
        val v = LayoutInflater.from(parent.context).inflate(layout, parent, false)
        return VH(v)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val b = items[position]
        holder.tvTitle.text = b.title
        holder.tvAuthor.text = if (b.shelfName.isNotBlank()) "${b.author} · ${b.shelfName}" else b.author
        holder.tvFormatBadge.text = b.format
        holder.tvFormatBadge.background = GradientDrawable().apply {
            cornerRadius = 10f
            setColor(formatColor(b.format))
        }

        holder.pbBook.progress = b.overallProgress
        val mins = b.totalReadingSeconds / 60L
        holder.tvProgressText.text = if (!isGrid && mins > 0L) "${b.overallProgress}% · ${mins}p" else "${b.overallProgress}%"
        holder.tvFinishedBadge.visibility = if (!isGrid && b.isFinished) View.VISIBLE else View.GONE

        bindCover(holder.imgCover, holder.tvCoverFallback, b)

        holder.itemView.setOnClickListener { onClick(b) }
        holder.btnMore.setOnClickListener { onMoreClick(b, it) }
    }

    override fun getItemCount(): Int = items.size

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val imgCover: ImageView = v.findViewById(R.id.imgCover)
        val tvCoverFallback: TextView = v.findViewById(R.id.tvCoverFallback)
        val tvTitle: TextView = v.findViewById(R.id.tvTitle)
        val tvAuthor: TextView = v.findViewById(R.id.tvAuthor)
        val tvFormatBadge: TextView = v.findViewById(R.id.tvFormatBadge)
        val tvProgressText: TextView = v.findViewById(R.id.tvProgressText)
        val tvFinishedBadge: TextView = v.findViewById(R.id.tvFinishedBadge)
        val pbBook: ProgressBar = v.findViewById(R.id.pbBook)
        val btnMore: ImageButton = v.findViewById(R.id.btnMore)
    }

    companion object {
        private val COVER_GRADIENTS = arrayOf(
            intArrayOf(Color.parseColor("#FF5F6D"), Color.parseColor("#FFC371")),
            intArrayOf(Color.parseColor("#36D1DC"), Color.parseColor("#5B86E5")),
            intArrayOf(Color.parseColor("#8E2DE2"), Color.parseColor("#4A00E0")),
            intArrayOf(Color.parseColor("#11998E"), Color.parseColor("#38EF7D")),
            intArrayOf(Color.parseColor("#F2994A"), Color.parseColor("#F2C94C")),
            intArrayOf(Color.parseColor("#EC008C"), Color.parseColor("#FC6767"))
        )

        fun formatColor(format: String): Int = when (format.uppercase()) {
            "EPUB" -> Color.parseColor("#2563EB")
            "MOBI" -> Color.parseColor("#7C3AED")
            "PRC" -> Color.parseColor("#D97706")
            "PDF" -> Color.parseColor("#DC2626")
            "TXT" -> Color.parseColor("#0D9488")
            else -> Color.parseColor("#4B5563")
        }

        fun bindCover(img: ImageView, fallback: TextView, book: BookItem) {
            val coverFile = book.coverPath?.let { File(it) }
            if (coverFile != null && coverFile.exists()) {
                val bmp = BitmapFactory.decodeFile(coverFile.absolutePath)
                if (bmp != null) {
                    img.setImageBitmap(bmp)
                    img.visibility = View.VISIBLE
                    fallback.visibility = View.GONE
                    return
                }
            }
            img.visibility = View.GONE
            fallback.visibility = View.VISIBLE
            val colors = COVER_GRADIENTS[abs(book.title.hashCode()) % COVER_GRADIENTS.size]
            fallback.background = GradientDrawable(GradientDrawable.Orientation.TL_BR, colors).apply {
                cornerRadius = 12f
            }
            fallback.text = book.title.take(18)
        }
    }
}

data class ShelfRow(
    val key: String,
    val title: String,
    val count: Int,
    val color: Int,
    val isCustom: Boolean = false
)

class ShelfAdapter(
    private val onClick: (ShelfRow) -> Unit,
    private val onLongClick: (ShelfRow) -> Unit
) : RecyclerView.Adapter<ShelfAdapter.VH>() {

    private var items: List<ShelfRow> = emptyList()

    fun submitList(list: List<ShelfRow>) {
        items = list
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val v = LayoutInflater.from(parent.context).inflate(R.layout.item_shelf, parent, false)
        return VH(v)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val row = items[position]
        val ctx = holder.itemView.context
        holder.tvTitle.text = row.title
        holder.tvCount.text = if (row.isCustom) {
            ctx.getString(R.string.shelf_count_custom, row.count)
        } else {
            ctx.getString(R.string.shelf_count_books, row.count)
        }
        holder.colorDot.background = GradientDrawable().apply {
            cornerRadius = 10f
            setColor(row.color)
        }
        holder.itemView.setOnClickListener { onClick(row) }
        holder.itemView.setOnLongClickListener {
            if (row.isCustom) {
                onLongClick(row)
                true
            } else false
        }
    }

    override fun getItemCount(): Int = items.size

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val colorDot: View = v.findViewById(R.id.shelfColorDot)
        val tvTitle: TextView = v.findViewById(R.id.tvShelfTitle)
        val tvCount: TextView = v.findViewById(R.id.tvShelfCount)
    }
}
