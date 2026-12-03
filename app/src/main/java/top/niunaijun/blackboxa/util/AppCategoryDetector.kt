package top.niunaijun.blackboxa.util

import android.content.pm.ApplicationInfo
import android.os.Build
import androidx.annotation.StringRes
import java.util.Locale
import top.niunaijun.blackboxa.R

object AppCategoryDetector {

    enum class AppCategory(val id: String, @StringRes val labelRes: Int) {
        ALL("all", R.string.cat_all),
        SOCIAL("social", R.string.cat_social),
        GAMES("games", R.string.cat_games),
        MEDIA("media", R.string.cat_media),
        FINANCE("finance", R.string.cat_finance),
        PRODUCTIVITY("productivity", R.string.cat_productivity),
        OTHER("other", R.string.cat_other);

        companion object {
            fun fromId(id: String?): AppCategory? = entries.firstOrNull { it.id == id }
        }
    }

    fun selectableCategories(): List<AppCategory> =
        AppCategory.entries.filter { it != AppCategory.ALL }

    private val SOCIAL_KEYWORDS = listOf(
        "whatsapp", "telegram", "instagram", "facebook", "tiktok", "musically", "zhiliaoapp",
        "twitter", "x.android", "discord", "line.", "messenger", "snapchat", "threads",
        "wechat", "tencent.mm", "michat", "viber", "signal", "pinterest", "reddit"
    )

    private val GAME_KEYWORDS = listOf(
        "game", "mobile.legends", "com.mobile.legends", "freefire", "pubg", "genshin",
        "roblox", "supercell", "mihoyo", "hoyoverse", "unity3d", "garena", "moonton",
        "minecraft", "clash", "brawlstars", "ea.gp", "gameloft", "konami"
    )

    private val MEDIA_KEYWORDS = listOf(
        "youtube", "spotify", "netflix", "capcut", "vidio", "muse", "music", "video",
        "player", "camera", "photo", "gallery", "twitch", "soundcloud", "joox", "resso",
        "viu", "wetv", "disney", "hbo", "vlc", "mxtech", "lightroom", "snapseed", "canva"
    )

    private val FINANCE_KEYWORDS = listOf(
        "shopee", "tokopedia", "lazada", "blibli", "bukalapak", "dana", "ovo", "gojek",
        "grab", "bank", "bca", "bri", "mandiri", "livin", "seabank", "jago", "bni",
        "wallet", "pay", "crypto", "binance", "bybit", "okx", "indodax", "pintu",
        "bibit", "ajaib", "paypal", "wise", "revolut", "traveloka", "tiket"
    )

    private val PRODUCTIVITY_KEYWORDS = listOf(
        "chrome", "browser", "firefox", "opera", "edge", "brave", "drive", "docs",
        "sheets", "gmail", "mail", "notion", "office", "wps", "translate", "notes",
        "calendar", "vpn", "slack", "teams", "zoom", "meet", "authenticator", "bitwarden",
        "1password", "keepass", "dropbox", "onedrive", "terabox", "adobe", "acrobat"
    )

    fun detect(
        appInfo: ApplicationInfo?,
        packageName: String,
        overrideId: String? = null
    ): AppCategory {
        val override = AppCategory.fromId(overrideId)
        if (override != null && override != AppCategory.ALL) {
            return override
        }

        if (appInfo != null) {
            @Suppress("DEPRECATION")
            if ((appInfo.flags and ApplicationInfo.FLAG_IS_GAME) != 0) {
                return AppCategory.GAMES
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                when (appInfo.category) {
                    ApplicationInfo.CATEGORY_GAME -> return AppCategory.GAMES
                    ApplicationInfo.CATEGORY_SOCIAL -> return AppCategory.SOCIAL
                    ApplicationInfo.CATEGORY_AUDIO,
                    ApplicationInfo.CATEGORY_VIDEO,
                    ApplicationInfo.CATEGORY_IMAGE -> return AppCategory.MEDIA
                    ApplicationInfo.CATEGORY_PRODUCTIVITY,
                    ApplicationInfo.CATEGORY_MAPS,
                    ApplicationInfo.CATEGORY_NEWS -> return AppCategory.PRODUCTIVITY
                }
            }
        }

        val lower = packageName.lowercase(Locale.ROOT)
        return when {
            SOCIAL_KEYWORDS.any { lower.contains(it) } -> AppCategory.SOCIAL
            GAME_KEYWORDS.any { lower.contains(it) } -> AppCategory.GAMES
            MEDIA_KEYWORDS.any { lower.contains(it) } -> AppCategory.MEDIA
            FINANCE_KEYWORDS.any { lower.contains(it) } -> AppCategory.FINANCE
            PRODUCTIVITY_KEYWORDS.any { lower.contains(it) } -> AppCategory.PRODUCTIVITY
            else -> AppCategory.OTHER
        }
    }
}
