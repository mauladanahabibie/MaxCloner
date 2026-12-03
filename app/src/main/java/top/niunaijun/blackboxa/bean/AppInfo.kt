package top.niunaijun.blackboxa.bean

import android.graphics.drawable.Drawable

data class AppInfo(
    val name: String,
    val icon: Drawable?,
    val packageName: String,
    val sourceDir: String,
    val isXpModule: Boolean,
    val userId: Int = 0,
    val cloneIndex: Int = 1,
    val totalClones: Int = 1,
    val originalName: String = name,
    val categoryId: String = "other",
    val isFavorite: Boolean = false,
    val notificationsEnabled: Boolean = true,
    val requireVpn: Boolean = false,
    val hasCustomProxy: Boolean = false
)
