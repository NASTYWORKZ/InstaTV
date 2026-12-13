package com.instatv.app

import android.graphics.Typeface
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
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
        val body: TextView = view.findViewById(R.id.rowBody)
        val thumb: ImageView = view.findViewById<ImageView>(R.id.thumb).apply { clipToOutline = true }
        val media: ImageView = view.findViewById<ImageView>(R.id.media).apply { clipToOutline = true }
        val titleColor = view.context.getColor(R.color.panel_text)
        val headerColor = view.context.getColor(R.color.panel_accent)
        val likedColor = view.context.getColor(R.color.panel_liked)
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
        val heartIndex = if (row.key?.startsWith("comment:") == true) row.title.lastIndexOf('♥') else -1
        tv.text = if (heartIndex >= 0) {
            SpannableString(row.title).apply {
                setSpan(
                    ForegroundColorSpan(holder.likedColor), heartIndex, heartIndex + 1,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                )
            }
        } else {
            row.title
        }
        tv.setTextColor(if (row.header) holder.headerColor else holder.titleColor)
        tv.letterSpacing = if (row.header) 0.04f else 0f
        root.isFocusable = !row.header
        root.isEnabled = !row.header
        tv.textSize = when {
            row.card -> 21f
            row.header -> 15f
            row.body != null -> 17f
            else -> 20f
        }
        holder.body.text = row.body
        holder.body.visibility = if (row.body.isNullOrEmpty()) View.GONE else View.VISIBLE
        holder.body.setTypeface(null, if (row.subtle) Typeface.ITALIC else Typeface.NORMAL)
        if (row.card) {
            holder.thumb.visibility = View.VISIBLE
            ImageLoader.load(holder.thumb, row.thumb, hideUntilLoaded = false)
            if (row.icon != 0) holder.thumb.setImageResource(row.icon)   // replaced if the thumb loads
        } else {
            ImageLoader.load(holder.thumb, null, hideUntilLoaded = true)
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
        ImageLoader.load(holder.thumb, null, hideUntilLoaded = true)
        ImageLoader.load(holder.media, null, hideUntilLoaded = true)
        super.onViewRecycled(holder)
    }
}
