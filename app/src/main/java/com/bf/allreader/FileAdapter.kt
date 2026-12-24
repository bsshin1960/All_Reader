package com.bf.allreader

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.PopupMenu
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

class FileAdapter(
    private val onClick: (DocFile) -> Unit,
    private val onStar: (DocFile) -> Unit,
    private val isFavorite: (DocFile) -> Boolean,
    private val onInfo: (DocFile) -> Unit,
    private val onShare: (DocFile) -> Unit = {},
    /** 이름 바꾸기(1)·복사본 만들기(2)·삭제(3) */
    private val onFileOp: (DocFile, Int) -> Unit = { _, _ -> }
) : RecyclerView.Adapter<FileAdapter.VH>() {

    private var items: List<DocFile> = emptyList()

    fun submit(list: List<DocFile>) {
        items = list
        notifyDataSetChanged()
    }

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val icon: FileIconView = v.findViewById(R.id.icon)
        val name: TextView = v.findViewById(R.id.name)
        val sub: TextView = v.findViewById(R.id.sub)
        val star: ImageView = v.findViewById(R.id.star)
        val more: ImageView = v.findViewById(R.id.more)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(LayoutInflater.from(parent.context).inflate(R.layout.item_file, parent, false))

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val d = items[position]
        if (d.isDir || d.isUp) {
            holder.icon.color = 0xFFE0A526.toInt()
            holder.icon.label = if (d.isUp) "▲" else "폴더"
            holder.name.text = d.name
            holder.sub.text = if (d.isUp) "위 폴더로" else "폴더"
            holder.star.visibility = View.INVISIBLE
            holder.more.visibility = View.INVISIBLE
            holder.itemView.setOnClickListener { onClick(d) }
            return
        }
        holder.star.visibility = View.VISIBLE
        holder.more.visibility = View.VISIBLE
        val fmt = d.format
        holder.icon.color = fmt?.color ?: 0xFF8A93A3.toInt()
        holder.icon.label = if (fmt == DocFormat.HWP) {
            d.name.substringAfterLast('.', "HWP").uppercase().take(4)
        } else {
            fmt?.badge ?: "?"
        }
        holder.name.text = d.name
        holder.sub.text = subText(d)
        val fav = isFavorite(d)
        holder.star.setImageResource(if (fav) R.drawable.ic_star else R.drawable.ic_star_border)
        holder.star.setColorFilter(if (fav) 0xFFF5A623.toInt() else 0xFFB8BFCA.toInt())
        holder.itemView.setOnClickListener { onClick(d) }
        holder.star.setOnClickListener {
            onStar(d)
            notifyDataSetChanged()
        }
        holder.more.setOnClickListener { v ->
            val menu = PopupMenu(v.context, v)
            menu.menu.add(0, 1, 0, "열기")
            menu.menu.add(0, 2, 1, if (isFavorite(d)) "즐겨찾기 해제" else "즐겨찾기 추가")
            menu.menu.add(0, 3, 2, "파일 정보")
            menu.menu.add(0, 4, 3, "공유")
            if (!d.isUri) {
                menu.menu.add(0, 11, 4, "이름 바꾸기")
                menu.menu.add(0, 12, 5, "복사본 만들기")
                menu.menu.add(0, 13, 6, "삭제")
            }
            menu.setOnMenuItemClickListener {
                when (it.itemId) {
                    1 -> onClick(d)
                    2 -> {
                        onStar(d)
                        notifyDataSetChanged()
                    }
                    3 -> onInfo(d)
                    4 -> onShare(d)
                    11 -> onFileOp(d, 1)
                    12 -> onFileOp(d, 2)
                    13 -> onFileOp(d, 3)
                }
                true
            }
            menu.show()
        }
    }

    private fun subText(d: DocFile): String {
        val parts = ArrayList<String>()
        if (d.modified > 0) parts.add(dateText(d.modified))
        if (d.size >= 0) parts.add(sizeText(d.size))
        return parts.joinToString("  ·  ")
    }

    companion object {
        fun sizeText(b: Long): String = when {
            b >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB", b / 1048576.0)
            b >= 1024L -> String.format(Locale.US, "%d KB", b / 1024L)
            else -> "$b B"
        }

        fun dateText(t: Long): String {
            val now = Calendar.getInstance()
            val c = Calendar.getInstance()
            c.timeInMillis = t
            val sameDay = now.get(Calendar.YEAR) == c.get(Calendar.YEAR) &&
                now.get(Calendar.DAY_OF_YEAR) == c.get(Calendar.DAY_OF_YEAR)
            return if (sameDay) "오늘 " + SimpleDateFormat("HH:mm", Locale.KOREA).format(Date(t))
            else SimpleDateFormat("yyyy.MM.dd", Locale.KOREA).format(Date(t))
        }
    }
}
