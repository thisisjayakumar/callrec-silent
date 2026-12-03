package com.callrec.app.ui

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.ImageView
import android.widget.TextView
import com.callrec.app.R
import com.callrec.app.Recording
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class RowAdapter(private val context: Context) : BaseAdapter() {

    private val items = mutableListOf<Recording>()
    private val inflater = LayoutInflater.from(context)
    private val dateFmt = SimpleDateFormat("dd MMM HH:mm", Locale.US)

    fun submit(list: List<Recording>) {
        items.clear()
        items.addAll(list)
        notifyDataSetChanged()
    }

    override fun getCount(): Int = items.size

    override fun getItem(position: Int): Recording = items[position]

    override fun getItemId(position: Int): Long = items[position].id

    override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
        val view: View
        val holder: ViewHolder
        if (convertView == null) {
            view = inflater.inflate(R.layout.row_recording, parent, false)
            holder = ViewHolder(
                dot = view.findViewById(R.id.rowDot),
                date = view.findViewById(R.id.rowDate),
                duration = view.findViewById(R.id.rowDuration),
                subtitle = view.findViewById(R.id.rowSubtitle),
                meta = view.findViewById(R.id.rowMeta)
            )
            view.tag = holder
        } else {
            view = convertView
            holder = view.tag as ViewHolder
        }

        val rec = items[position]
        holder.date.text = formatDate(rec.startedAt)
        holder.duration.text = formatDuration(rec.durationS)

        val displayLabel = when {
            !rec.name.isNullOrBlank() && !rec.number.isNullOrBlank() -> "${rec.name} (${rec.number})"
            !rec.name.isNullOrBlank() -> rec.name
            !rec.number.isNullOrBlank() -> rec.number
            else -> context.getString(R.string.unknown_number)
        }
        val dir = if (rec.inbound) "IN" else "OUT"
        holder.subtitle.text = "$dir · $displayLabel"

        val flags = buildList {
            if (rec.encrypted) add("ENC")
            if (!rec.speaker) add("MIC")
            if (rec.multiParty) add("3WAY")
        }.joinToString(" ")
        val sizeStr = formatSize(rec.sizeBytes)
        holder.meta.text = if (flags.isNotEmpty()) "$flags · $sizeStr" else sizeStr
        holder.dot.alpha = if (rec.speaker) 1.0f else 0.5f

        return view
    }

    private fun formatDate(epochMs: Long): String = dateFmt.format(Date(epochMs))

    private class ViewHolder(
        val dot: ImageView,
        val date: TextView,
        val duration: TextView,
        val subtitle: TextView,
        val meta: TextView
    )

    companion object {
        fun formatDuration(seconds: Long): String {
            val s = seconds.coerceAtLeast(0)
            val h = s / 3600
            val m = (s % 3600) / 60
            val sec = s % 60
            return String.format(Locale.US, "%02d:%02d:%02d", h, m, sec)
        }

        fun formatSize(bytes: Long): String {
            if (bytes < 1024L) return "$bytes B"
            val kb = bytes / 1024.0
            if (kb < 1024.0) return String.format(Locale.US, "%.0f KB", kb)
            val mb = kb / 1024.0
            return String.format(Locale.US, "%.1f MB", mb)
        }
    }
}
