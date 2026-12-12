package com.instatv.app

import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.StyleSpan
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView

/** Rows for both side panels. Text from the page is shown as plain text only. */
class PanelAdapter(private val onClick: (Row) -> Unit = {}) :
    RecyclerView.Adapter<PanelAdapter.Holder>() {

    /**
     * [key] identifies a clickable row; null = focusable but inert. [header] rows are not focusable.
     * [thumb]: cover image at the left (collection cards); [media]: image under the text (comment GIF).
     */
    data class Row(
        val title: String,
        val body: String? = null,
        val header: Boolean = false,
        val key: String? = null,
        val thumb: String? = null,
        val media: String? = null,
        val card: Boolean = false,
        val subtle: Boolean = false,   // e.g. the caption above the comments: dimmer, italic
        val icon: Int = 0,             // drawable shown on a card while [thumb] is null / loading
    )

    class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val text: TextView = view.findViewById(R.id.text)
        val thumb: ImageView = view.findViewById(R.id.thumb)
        val media: ImageView = view.findViewById(R.id.media)
    }

    private var rows: List<Row> = emptyList()

    fun submit(newRows: List<Row>) {
        val old = rows
        rows = newRows
        when {
            newRows.size > old.size && newRows.subList(0, old.size) == old ->
                notifyItemRangeInserted(old.size, newRows.size - old.size)   // keeps focus while comments grow
            newRows.size == old.size -> {
                for (i in newRows.indices) if (newRows[i] != old[i]) notifyItemChanged(i)
            }
            else -> {
                @Suppress("NotifyDataSetChanged")
                notifyDataSetChanged()
            }
        }
    }

    override fun getItemCount() = rows.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
        Holder(LayoutInflater.from(parent.context).inflate(R.layout.item_row, parent, false))

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val row = rows[position]
        val root = holder.itemView
        val tv = holder.text
        if (row.body == null) {
            tv.text = row.title
        } else {
            val sb = SpannableStringBuilder(row.title)
            sb.setSpan(StyleSpan(Typeface.BOLD), 0, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (row.body.isNotEmpty()) sb.append('\n').append(row.body)
            tv.text = sb
        }
        root.isFocusable = !row.header
        root.alpha = if (row.header) 0.6f else if (row.subtle) 0.75f else 1f
        tv.setTypeface(null, if (row.subtle) Typeface.ITALIC else Typeface.NORMAL)
        tv.textSize = when {
            row.card -> 22f
            row.header || row.body != null -> 16f
            else -> 20f
        }
        if (row.card) {
            holder.thumb.visibility = View.VISIBLE
            ImageLoader.load(holder.thumb, row.thumb, hideUntilLoaded = false)
            if (row.icon != 0) holder.thumb.setImageResource(row.icon)   // replaced if the thumb loads
        } else {
            ImageLoader.cancel(holder.thumb)   // the holder may still have a card's download running
            holder.thumb.tag = null
            holder.thumb.visibility = View.GONE
        }
        ImageLoader.load(holder.media, row.media, hideUntilLoaded = true)
        if (row.key != null) {
            root.setOnClickListener { onClick(row) }
        } else {
            root.setOnClickListener(null)
            root.isClickable = false
        }
        root.importantForAccessibility =
            if (row.header) View.IMPORTANT_FOR_ACCESSIBILITY_NO else View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
    }

    override fun onViewRecycled(holder: Holder) {
        ImageLoader.cancel(holder.thumb)   // the row is gone, so are its downloads
        ImageLoader.cancel(holder.media)
        super.onViewRecycled(holder)
    }
}
