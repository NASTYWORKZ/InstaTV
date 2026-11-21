package com.instatv.app

import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.StyleSpan
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView

/** Rows for both side panels. Text from the page is shown as plain text only. */
class PanelAdapter(private val onClick: (Row) -> Unit = {}) :
    RecyclerView.Adapter<PanelAdapter.Holder>() {

    /** [key] identifies a clickable row; null = focusable but inert (e.g. a comment). */
    data class Row(
        val title: String,
        val body: String? = null,
        val header: Boolean = false,
        val key: String? = null,
    )

    class Holder(val text: TextView) : RecyclerView.ViewHolder(text)

    private var rows: List<Row> = emptyList()

    fun submit(newRows: List<Row>) {
        val old = rows
        rows = newRows
        if (newRows.size > old.size && newRows.subList(0, old.size) == old) {
            notifyItemRangeInserted(old.size, newRows.size - old.size)  // keeps focus while comments grow
        } else {
            @Suppress("NotifyDataSetChanged")
            notifyDataSetChanged()
        }
    }

    override fun getItemCount() = rows.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
        Holder(LayoutInflater.from(parent.context).inflate(R.layout.item_row, parent, false) as TextView)

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val row = rows[position]
        val tv = holder.text
        if (row.body == null) {
            tv.text = row.title
        } else {
            val sb = SpannableStringBuilder(row.title)
            sb.setSpan(StyleSpan(Typeface.BOLD), 0, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.append('\n').append(row.body)
            tv.text = sb
        }
        tv.isFocusable = !row.header
        tv.alpha = if (row.header) 0.6f else 1f
        tv.textSize = if (row.header || row.body != null) 16f else 20f
        if (row.key != null) {
            tv.setOnClickListener { onClick(row) }
        } else {
            tv.setOnClickListener(null)
            tv.isClickable = false
        }
        tv.importantForAccessibility =
            if (row.header) View.IMPORTANT_FOR_ACCESSIBILITY_NO else View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
    }
}
