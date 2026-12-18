package com.inkhtml.app.ui

import android.graphics.BitmapFactory
import android.graphics.Color
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.PopupMenu
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.inkhtml.app.R
import com.inkhtml.app.model.DocumentItem
import com.inkhtml.app.model.DocumentType
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class DocumentAdapter(
    private val thumbLookup: (String) -> File,
    private val onOpen: (DocumentItem) -> Unit,
    private val onToggleFavorite: (DocumentItem) -> Unit,
    private val onRename: (DocumentItem) -> Unit,
    private val onExportJson: (DocumentItem) -> Unit,
    private val onDelete: (DocumentItem) -> Unit
) : RecyclerView.Adapter<DocumentAdapter.Holder>() {

    private var items: List<DocumentItem> = emptyList()
    private val dateFormat = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())

    fun submitList(newItems: List<DocumentItem>) {
        items = newItems
        notifyDataSetChanged()
    }

    class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val coverContainer: FrameLayout = view.findViewById(R.id.coverContainer)
        val ivThumb: ImageView = view.findViewById(R.id.ivThumb)
        val placeholderGroup: View = view.findViewById(R.id.placeholderGroup)
        val tvPlaceholder: TextView = view.findViewById(R.id.tvPlaceholderBadge)
        val tvTypeChip: TextView = view.findViewById(R.id.tvTypeChip)
        val btnFavorite: ImageButton = view.findViewById(R.id.btnFavorite)
        val tvTitle: TextView = view.findViewById(R.id.tvTitle)
        val tvStrokeBadge: TextView = view.findViewById(R.id.tvStrokeBadge)
        val tvMeta: TextView = view.findViewById(R.id.tvMeta)
        val btnMore: ImageButton = view.findViewById(R.id.btnMore)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val v = LayoutInflater.from(parent.context).inflate(R.layout.item_document_card, parent, false)
        return Holder(v)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val item = items[position]
        holder.tvTitle.text = item.title

        val (typeLabel, typeColorHex, coverBgRes, placeholderCode) = when (item.type) {
            DocumentType.LOCAL_FILE -> TypeStyle("本地 HTML", "#2563EB", R.drawable.bg_cover_html, "</>")
            DocumentType.LOCAL_FOLDER -> TypeStyle("网页文件夹", "#0D9488", R.drawable.bg_cover_folder, "SITE")
            DocumentType.WEB_URL -> TypeStyle("在线网页", "#4F46E5", R.drawable.bg_cover_web, "WEB")
            DocumentType.SAMPLE -> TypeStyle("交互示例", "#1D4ED8", R.drawable.bg_cover_sample, "GUIDE")
        }
        val accentColor = Color.parseColor(typeColorHex)
        holder.tvTypeChip.text = typeLabel
        holder.tvTypeChip.setTextColor(accentColor)
        holder.coverContainer.setBackgroundResource(coverBgRes)

        if (item.strokeCount > 0) {
            holder.tvStrokeBadge.text = "${item.strokeCount} 笔"
            holder.tvStrokeBadge.setTextColor(Color.parseColor("#2563EB"))
        } else {
            holder.tvStrokeBadge.text = "待批注"
            holder.tvStrokeBadge.setTextColor(Color.parseColor("#64748B"))
        }
        holder.tvMeta.text = dateFormat.format(Date(item.updatedAt))

        holder.btnFavorite.setImageResource(
            if (item.favorite) R.drawable.ic_star_filled else R.drawable.ic_star_outline
        )

        val thumbFile = thumbLookup(item.id)
        val bmp = if (thumbFile.exists()) {
            runCatching { BitmapFactory.decodeFile(thumbFile.absolutePath) }.getOrNull()
        } else {
            null
        }
        if (bmp != null) {
            holder.ivThumb.setImageBitmap(bmp)
            holder.ivThumb.visibility = View.VISIBLE
            holder.placeholderGroup.visibility = View.GONE
        } else {
            holder.ivThumb.setImageDrawable(null)
            holder.ivThumb.visibility = View.GONE
            holder.tvPlaceholder.text = placeholderCode
            holder.tvPlaceholder.setTextColor(accentColor)
            holder.placeholderGroup.visibility = View.VISIBLE
        }

        holder.itemView.setOnClickListener { onOpen(item) }
        holder.btnFavorite.setOnClickListener { onToggleFavorite(item) }
        holder.btnMore.setOnClickListener { anchor ->
            val popup = PopupMenu(anchor.context, anchor)
            popup.menu.add(0, 1, 0, "打开笔记")
            popup.menu.add(0, 2, 1, "重命名")
            popup.menu.add(0, 3, 2, if (item.favorite) "取消收藏" else "加入收藏")
            popup.menu.add(0, 4, 3, "导出笔迹 JSON")
            popup.menu.add(0, 5, 4, "删除")
            popup.setOnMenuItemClickListener { menuItem ->
                when (menuItem.itemId) {
                    1 -> onOpen(item)
                    2 -> onRename(item)
                    3 -> onToggleFavorite(item)
                    4 -> onExportJson(item)
                    5 -> onDelete(item)
                }
                true
            }
            popup.show()
        }
    }

    private data class TypeStyle(
        val label: String,
        val colorHex: String,
        val coverBgRes: Int,
        val code: String
    )
}
