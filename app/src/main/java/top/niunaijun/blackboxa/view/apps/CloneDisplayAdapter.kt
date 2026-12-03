package top.niunaijun.blackboxa.view.apps

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.othershe.cornerlabelview.CornerLabelView
import top.niunaijun.blackboxa.R
import top.niunaijun.blackboxa.app.AppManager
import top.niunaijun.blackboxa.bean.AppInfo
import top.niunaijun.blackboxa.util.CloneLayoutMode
import top.niunaijun.blackboxa.util.ShortcutUtil

/**
 * Shared adapter supporting List and 2/3/4-column Grid layouts + same-app GroupHeaders
 * across Main Screen (AppsFragment) and Floating Quick Switch (FloatingBubbleService).
 */
class CloneDisplayAdapter(
    private val inflaterProvider: (Context) -> LayoutInflater = { LayoutInflater.from(it) },
    private val compactMode: Boolean = false,
    private val onOpenClick: (AppInfo) -> Unit,
    private val onMoreClick: ((AppInfo) -> Unit)? = null,
    private val onQuickCloneClick: ((AppInfo) -> Unit)? = null,
    private val onGroupQuickCloneClick: ((packageName: String) -> Unit)? = null
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    var layoutMode: CloneLayoutMode = CloneLayoutMode.LIST
        private set
    var showSpaceAlways: Boolean = true
    private var rows: List<CloneDisplayRow> = emptyList()

    fun submitRows(newRows: List<CloneDisplayRow>, mode: CloneLayoutMode) {
        rows = newRows
        layoutMode = mode
        notifyDataSetChanged()
    }

    override fun getItemCount(): Int = rows.size

    override fun getItemViewType(position: Int): Int {
        return when (rows[position]) {
            is CloneDisplayRow.GroupHeader -> VIEW_TYPE_HEADER
            is CloneDisplayRow.CloneCard -> if (layoutMode == CloneLayoutMode.LIST) VIEW_TYPE_LIST else VIEW_TYPE_GRID
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = inflaterProvider(parent.context)
        return when (viewType) {
            VIEW_TYPE_HEADER -> GroupHeaderVH(
                inflater.inflate(R.layout.item_clone_group_header, parent, false)
            )
            VIEW_TYPE_LIST -> ListVH(
                inflater.inflate(R.layout.item_app, parent, false)
            )
            else -> GridVH(
                inflater.inflate(R.layout.item_clone_grid, parent, false)
            )
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val row = rows[position]) {
            is CloneDisplayRow.GroupHeader -> (holder as GroupHeaderVH).bind(row)
            is CloneDisplayRow.CloneCard -> {
                if (holder is ListVH) holder.bind(row)
                else if (holder is GridVH) holder.bind(row)
            }
        }
    }

    inner class GroupHeaderVH(view: View) : RecyclerView.ViewHolder(view) {
        private val ivIcon: ImageView = view.findViewById(R.id.ivGroupIcon)
        private val tvTitle: TextView = view.findViewById(R.id.tvGroupTitle)
        private val tvCount: TextView = view.findViewById(R.id.tvGroupCount)
        private val btnQuickClone: ImageButton = view.findViewById(R.id.btnGroupQuickClone)

        fun bind(header: CloneDisplayRow.GroupHeader) {
            val ctx = itemView.context
            if (header.icon != null) {
                ivIcon.visibility = View.VISIBLE
                ivIcon.setImageDrawable(header.icon)
            } else {
                ivIcon.visibility = View.GONE
            }
            tvTitle.text = header.title
            tvCount.text = ctx.getString(R.string.group_header_count, header.count)

            val showQuickAdd = onGroupQuickCloneClick != null &&
                header.packageName != CloneDisplayHelper.SINGLETON_GROUP_PKG
            btnQuickClone.visibility = if (showQuickAdd) View.VISIBLE else View.GONE
            btnQuickClone.setOnClickListener {
                onGroupQuickCloneClick?.invoke(header.packageName)
            }
        }
    }

    inner class ListVH(view: View) : RecyclerView.ViewHolder(view) {
        private val ivIcon: ImageView = view.findViewById(R.id.icon)
        private val cornerLabel: CornerLabelView = view.findViewById(R.id.cornerLabel)
        private val tvName: TextView = view.findViewById(R.id.name)
        private val tvMeta: TextView = view.findViewById(R.id.tvCloneBadge)
        private val btnQuickClone: View = view.findViewById(R.id.btnQuickClone)
        private val btnMore: View = view.findViewById(R.id.ivMore)

        fun bind(card: CloneDisplayRow.CloneCard) {
            val item = card.app
            val ctx = itemView.context

            ivIcon.setImageDrawable(
                item.icon ?: ContextCompat.getDrawable(ctx, R.drawable.ic_brand_logo)
            )
            cornerLabel.visibility = if (item.isXpModule) View.VISIBLE else View.INVISIBLE
            tvName.text = item.name.ifBlank { item.packageName }

            val parts = mutableListOf<String>()
            if (item.isFavorite) {
                parts.add("★")
            }
            if (item.name != item.originalName && item.originalName.isNotBlank()) {
                parts.add(item.originalName)
            }
            if (showSpaceAlways) {
                parts.add(AppManager.getSpaceDisplayName(item.userId))
            } else {
                parts.add(ctx.getString(R.string.clone_badge_label, item.cloneIndex))
            }
            if (card.isActive) {
                parts.add(ctx.getString(R.string.floating_active_badge))
            }
            if (!compactMode && ShortcutUtil.isShortcutPinned(ctx, item.userId, item.packageName)) {
                parts.add(ctx.getString(R.string.shortcut_already_on_home))
            }
            if (!item.notificationsEnabled) {
                parts.add(ctx.getString(R.string.clone_notifications_muted))
            }
            if (item.hasCustomProxy) {
                parts.add(ctx.getString(R.string.badge_proxy))
            } else if (item.requireVpn) {
                parts.add(ctx.getString(R.string.badge_vpn_guard))
            }
            tvMeta.visibility = View.VISIBLE
            tvMeta.text = parts.joinToString(" · ")

            btnQuickClone.visibility = if (onQuickCloneClick != null) View.VISIBLE else View.GONE
            btnQuickClone.setOnClickListener { onQuickCloneClick?.invoke(item) }

            btnMore.visibility = if (onMoreClick != null) View.VISIBLE else View.GONE
            btnMore.setOnClickListener { onMoreClick?.invoke(item) }

            itemView.setOnClickListener { onOpenClick(item) }
            itemView.setOnLongClickListener {
                onMoreClick?.invoke(item)
                onMoreClick != null
            }
        }
    }

    inner class GridVH(view: View) : RecyclerView.ViewHolder(view) {
        private val iconContainer: View = view.findViewById(R.id.gridIconContainer)
        private val ivIcon: ImageView = view.findViewById(R.id.ivGridIcon)
        private val tvName: TextView = view.findViewById(R.id.tvGridName)
        private val tvMeta: TextView = view.findViewById(R.id.tvGridMeta)
        private val btnMore: View = view.findViewById(R.id.btnGridMore)

        fun bind(card: CloneDisplayRow.CloneCard) {
            val item = card.app
            val ctx = itemView.context
            val density = ctx.resources.displayMetrics.density

            val iconBoxDp = if (layoutMode == CloneLayoutMode.GRID_4) 38 else 44
            val lp = iconContainer.layoutParams
            val iconPx = (iconBoxDp * density).toInt()
            if (lp.width != iconPx) {
                lp.width = iconPx
                lp.height = iconPx
                iconContainer.layoutParams = lp
            }

            ivIcon.setImageDrawable(
                item.icon ?: ContextCompat.getDrawable(ctx, R.drawable.ic_brand_logo)
            )
            val prefixStar = if (item.isFavorite) "★ " else ""
            tvName.text = prefixStar + item.name.ifBlank { item.packageName }

            val spaceText = if (showSpaceAlways) {
                AppManager.getSpaceDisplayName(item.userId)
            } else {
                ctx.getString(R.string.clone_index_tag, item.cloneIndex)
            }
            tvMeta.text = if (card.isActive) {
                "$spaceText · ${ctx.getString(R.string.floating_active_badge)}"
            } else {
                spaceText
            }

            btnMore.visibility = if (onMoreClick != null && layoutMode == CloneLayoutMode.GRID_2) {
                View.VISIBLE
            } else {
                View.GONE
            }
            btnMore.setOnClickListener { onMoreClick?.invoke(item) }

            itemView.setOnClickListener { onOpenClick(item) }
            itemView.setOnLongClickListener {
                onMoreClick?.invoke(item)
                onMoreClick != null
            }
        }
    }

    companion object {
        const val VIEW_TYPE_HEADER = 0
        const val VIEW_TYPE_LIST = 1
        const val VIEW_TYPE_GRID = 2

        fun createLayoutManager(
            context: Context,
            mode: CloneLayoutMode,
            adapter: CloneDisplayAdapter
        ): GridLayoutManager {
            return GridLayoutManager(context, mode.spanCount).apply {
                isItemPrefetchEnabled = true
                initialPrefetchItemCount = 9
                spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                    override fun getSpanSize(position: Int): Int {
                        return if (position in 0 until adapter.itemCount &&
                            adapter.getItemViewType(position) == VIEW_TYPE_HEADER
                        ) {
                            mode.spanCount
                        } else {
                            1
                        }
                    }
                }
            }
        }
    }
}
