package top.niunaijun.blackboxa.view.apps

import android.content.Context
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.othershe.cornerlabelview.CornerLabelView
import top.niunaijun.blackboxa.R
import top.niunaijun.blackboxa.app.AppManager
import top.niunaijun.blackboxa.bean.AppInfo
import top.niunaijun.blackboxa.util.CloneLayoutMode
import top.niunaijun.blackboxa.util.ShortcutUtil
import top.niunaijun.blackboxa.util.WebCloneStore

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
        val modeChanged = (layoutMode != mode)
        val oldRows = rows
        layoutMode = mode
        rows = newRows

        if (modeChanged || oldRows.isEmpty() || newRows.isEmpty()) {
            notifyDataSetChanged()
            return
        }

        val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize(): Int = oldRows.size
            override fun getNewListSize(): Int = newRows.size

            override fun areItemsTheSame(oldPos: Int, newPos: Int): Boolean {
                val o = oldRows[oldPos]
                val n = newRows[newPos]
                return when {
                    o is CloneDisplayRow.GroupHeader && n is CloneDisplayRow.GroupHeader ->
                        o.packageName == n.packageName
                    o is CloneDisplayRow.CloneCard && n is CloneDisplayRow.CloneCard ->
                        o.app.userId == n.app.userId && o.app.packageName == n.app.packageName
                    else -> false
                }
            }

            override fun areContentsTheSame(oldPos: Int, newPos: Int): Boolean {
                val o = oldRows[oldPos]
                val n = newRows[newPos]
                return when {
                    o is CloneDisplayRow.GroupHeader && n is CloneDisplayRow.GroupHeader ->
                        o.title == n.title && o.count == n.count
                    o is CloneDisplayRow.CloneCard && n is CloneDisplayRow.CloneCard ->
                        o.isActive == n.isActive &&
                            o.app.name == n.app.name &&
                            o.app.totalClones == n.app.totalClones &&
                            o.app.cloneIndex == n.app.cloneIndex &&
                            o.app.isFavorite == n.app.isFavorite &&
                            o.app.notificationsEnabled == n.app.notificationsEnabled &&
                            o.app.hasCustomProxy == n.app.hasCustomProxy &&
                            o.app.requireVpn == n.app.requireVpn &&
                            o.app.isXpModule == n.app.isXpModule
                    else -> false
                }
            }
        })
        diff.dispatchUpdatesTo(this)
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
        private var boundPackageName: String? = null

        init {
            btnQuickClone.setOnClickListener {
                boundPackageName?.let { onGroupQuickCloneClick?.invoke(it) }
            }
        }

        fun bind(header: CloneDisplayRow.GroupHeader) {
            boundPackageName = header.packageName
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
        }
    }

    inner class ListVH(view: View) : RecyclerView.ViewHolder(view) {
        private val vActiveBar: View? = view.findViewById(R.id.vActiveBar)
        private val vStatusDot: View? = view.findViewById(R.id.vStatusDot)
        private val ivIcon: ImageView = view.findViewById(R.id.icon)
        private val cornerLabel: CornerLabelView = view.findViewById(R.id.cornerLabel)
        private val tvName: TextView = view.findViewById(R.id.name)
        private val tvMeta: TextView = view.findViewById(R.id.tvCloneBadge)
        private val llSpacePills: LinearLayout? = view.findViewById(R.id.llSpacePills)
        private val btnPlayLaunch: View? = view.findViewById(R.id.btnPlayLaunch)
        private val btnMore: View = view.findViewById(R.id.ivMore)
        private val pillPool = mutableListOf<TextView>()
        private var boundApp: AppInfo? = null

        init {
            btnPlayLaunch?.setOnClickListener { boundApp?.let(onOpenClick) }
            btnMore.visibility = if (onMoreClick != null) View.VISIBLE else View.GONE
            btnMore.setOnClickListener { boundApp?.let { onMoreClick?.invoke(it) } }
            itemView.setOnClickListener { boundApp?.let(onOpenClick) }
            itemView.setOnLongClickListener {
                val app = boundApp ?: return@setOnLongClickListener false
                onMoreClick?.invoke(app)
                onMoreClick != null
            }

            // Pre-allocate up to 3 reusable mini pill TextViews to avoid per-bind inflation
            llSpacePills?.let { container ->
                val ctx = itemView.context
                val density = ctx.resources.displayMetrics.density
                val padH = (9 * density).toInt()
                val padV = (3 * density).toInt()
                val gap = (6 * density).toInt()
                val pillTextColor = ContextCompat.getColor(ctx, R.color.mc_text_secondary)
                repeat(3) { idx ->
                    val chip = TextView(ctx).apply {
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
                        setTextColor(pillTextColor)
                        setBackgroundResource(R.drawable.bg_space_mini_pill)
                        setPadding(padH, padV, padH, padV)
                        maxLines = 1
                        visibility = View.GONE
                    }
                    val lp = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply {
                        if (idx > 0) marginStart = gap
                    }
                    container.addView(chip, lp)
                    pillPool.add(chip)
                }
            }
        }

        fun bind(card: CloneDisplayRow.CloneCard) {
            val item = card.app
            boundApp = item
            val ctx = itemView.context

            vActiveBar?.visibility = if (card.isActive) View.VISIBLE else View.INVISIBLE
            vStatusDot?.visibility = if (item.notificationsEnabled) View.VISIBLE else View.GONE

            ivIcon.setImageDrawable(
                item.icon ?: ContextCompat.getDrawable(ctx, R.drawable.ic_brand_logo)
            )
            cornerLabel.visibility = if (item.isXpModule) View.VISIBLE else View.INVISIBLE
            val prefix = if (item.isFavorite) "★ " else ""
            tvName.text = prefix + item.name.ifBlank { item.packageName }

            val spaceLabel = if (showSpaceAlways) {
                AppManager.getSpaceDisplayName(item.userId)
            } else {
                ctx.getString(R.string.clone_badge_label, item.cloneIndex)
            }
            val statusPart = ctx.getString(R.string.floating_active_badge)
            tvMeta.text = "$spaceLabel · $statusPart"

            llSpacePills?.let { container ->
                if (compactMode) {
                    container.visibility = View.GONE
                } else {
                    var pillIdx = 0
                    fun putPill(label: String) {
                        if (pillIdx < pillPool.size) {
                            pillPool[pillIdx].text = label
                            pillPool[pillIdx].visibility = View.VISIBLE
                            pillIdx++
                        }
                    }

                    if (WebCloneStore.isWebClonePackage(item.packageName)) {
                        putPill("Web · ${item.originalName}")
                    } else if (item.totalClones > 1) {
                        putPill("${item.totalClones} clones")
                    }
                    if (item.hasCustomProxy) {
                        putPill(ctx.getString(R.string.badge_proxy))
                    } else if (item.requireVpn) {
                        putPill(ctx.getString(R.string.badge_vpn_guard))
                    }
                    if (ShortcutUtil.isShortcutPinned(ctx, item.userId, item.packageName)) {
                        putPill(ctx.getString(R.string.shortcut_already_on_home))
                    }

                    for (i in pillIdx until pillPool.size) {
                        pillPool[i].visibility = View.GONE
                    }
                    container.visibility = if (pillIdx > 0) View.VISIBLE else View.GONE
                }
            }
        }
    }

    inner class GridVH(view: View) : RecyclerView.ViewHolder(view) {
        private val iconContainer: View = view.findViewById(R.id.gridIconContainer)
        private val ivIcon: ImageView = view.findViewById(R.id.ivGridIcon)
        private val tvName: TextView = view.findViewById(R.id.tvGridName)
        private val tvMeta: TextView = view.findViewById(R.id.tvGridMeta)
        private val btnMore: View = view.findViewById(R.id.btnGridMore)
        private var boundApp: AppInfo? = null

        init {
            btnMore.setOnClickListener { boundApp?.let { onMoreClick?.invoke(it) } }
            itemView.setOnClickListener { boundApp?.let(onOpenClick) }
            itemView.setOnLongClickListener {
                val app = boundApp ?: return@setOnLongClickListener false
                onMoreClick?.invoke(app)
                onMoreClick != null
            }
        }

        fun bind(card: CloneDisplayRow.CloneCard) {
            val item = card.app
            boundApp = item
            val ctx = itemView.context
            val density = ctx.resources.displayMetrics.density

            val iconBoxDp = if (layoutMode == CloneLayoutMode.GRID_4) 40 else 48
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
                "S${item.userId + 1}"
            }
            tvMeta.text = spaceText

            btnMore.visibility = if (onMoreClick != null && layoutMode == CloneLayoutMode.GRID_2) {
                View.VISIBLE
            } else {
                View.GONE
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
