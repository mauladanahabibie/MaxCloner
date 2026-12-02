package top.niunaijun.blackboxa.view.apps

import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import androidx.core.content.ContextCompat
import cbfg.rvadapter.RVHolder
import cbfg.rvadapter.RVHolderFactory
import top.niunaijun.blackboxa.R
import top.niunaijun.blackboxa.app.AppManager
import top.niunaijun.blackboxa.bean.AppInfo
import top.niunaijun.blackboxa.databinding.ItemAppBinding
import top.niunaijun.blackboxa.util.ShortcutUtil

class AppsAdapter(
    private val showCloneBadgeAlways: Boolean,
    private val onMoreClick: (AppInfo) -> Unit,
    private val onQuickCloneClick: (AppInfo) -> Unit
) : RVHolderFactory() {

    companion object {
        private const val TAG = "AppsAdapter"
        private const val MAX_ICON_SIZE = 144
    }

    override fun createViewHolder(parent: ViewGroup?, viewType: Int, item: Any): RVHolder<out Any> {
        return AppsVH(
            inflate(R.layout.item_app, parent),
            showCloneBadgeAlways,
            onMoreClick,
            onQuickCloneClick
        )
    }

    class AppsVH(
        itemView: View,
        private val showCloneBadgeAlways: Boolean,
        private val onMoreClick: (AppInfo) -> Unit,
        private val onQuickCloneClick: (AppInfo) -> Unit
    ) : RVHolder<AppInfo>(itemView) {
        val binding = ItemAppBinding.bind(itemView)
        private var currentItem: AppInfo? = null

        init {
            binding.icon.scaleType = ImageView.ScaleType.FIT_CENTER
            binding.ivMore.setOnClickListener {
                currentItem?.let(onMoreClick)
            }
            binding.btnQuickClone.setOnClickListener {
                currentItem?.let(onQuickCloneClick)
            }
        }

        override fun setContent(item: AppInfo, isSelected: Boolean, payload: Any?) {
            currentItem = item
            try {
                val ctx = itemView.context
                setIconSafely(item.icon, item.packageName)
                binding.name.text = item.name.ifBlank { item.packageName }
                binding.cornerLabel.visibility = if (item.isXpModule) View.VISIBLE else View.INVISIBLE

                val isPinned = ShortcutUtil.isShortcutPinned(ctx, item.userId, item.packageName)
                val metaParts = mutableListOf<String>()
                if (showCloneBadgeAlways) {
                    metaParts.add(AppManager.getSpaceDisplayName(item.userId))
                    if (item.totalClones > 1) {
                        metaParts.add(ctx.getString(R.string.clone_index_tag, item.cloneIndex))
                    }
                } else {
                    metaParts.add(ctx.getString(R.string.clone_badge_label, item.cloneIndex))
                }
                if (isPinned) {
                    metaParts.add(ctx.getString(R.string.shortcut_already_on_home))
                }
                binding.tvCloneBadge.visibility = View.VISIBLE
                binding.tvCloneBadge.text = metaParts.joinToString(" · ")
                binding.ivPinnedBadge.visibility = View.GONE
            } catch (e: Exception) {
                Log.e(TAG, "Error setting content for ${item.packageName}: ${e.message}")
                setSafeDefaults()
            }
        }

        private fun setIconSafely(icon: Drawable?, packageName: String) {
            try {
                if (icon != null) {
                    binding.icon.setImageDrawable(optimizeIcon(icon))
                } else {
                    binding.icon.setImageResource(R.drawable.ic_brand_logo)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed to set icon for $packageName: ${e.message}")
                binding.icon.setImageResource(R.drawable.ic_brand_logo)
            }
        }

        private fun optimizeIcon(icon: Drawable): Drawable {
            return try {
                if (icon is BitmapDrawable) {
                    val bitmap = icon.bitmap
                    if (bitmap != null && (bitmap.width > MAX_ICON_SIZE || bitmap.height > MAX_ICON_SIZE)) {
                        val scaledBitmap = Bitmap.createScaledBitmap(
                            bitmap,
                            MAX_ICON_SIZE,
                            MAX_ICON_SIZE,
                            true
                        )
                        BitmapDrawable(itemView.resources, scaledBitmap)
                    } else {
                        icon
                    }
                } else {
                    icon
                }
            } catch (e: Exception) {
                Log.w(TAG, "Error optimizing icon: ${e.message}")
                icon
            }
        }

        private fun setSafeDefaults() {
            binding.icon.setImageDrawable(
                ContextCompat.getDrawable(itemView.context, R.drawable.ic_brand_logo)
            )
            binding.name.text = itemView.context.getString(R.string.app_name)
            binding.cornerLabel.visibility = View.INVISIBLE
            binding.tvCloneBadge.visibility = View.GONE
            binding.ivPinnedBadge.visibility = View.GONE
        }
    }
}
