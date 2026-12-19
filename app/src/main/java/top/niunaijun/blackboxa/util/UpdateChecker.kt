package top.niunaijun.blackboxa.util

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import top.niunaijun.blackboxa.R
import java.net.HttpURLConnection
import java.net.URL

/**
 * Daily update check against GitHub releases of mauladanahabibie/MaxCloner.
 * Dismissible card; "skip this version" is remembered.
 */
object UpdateChecker {
    private const val PREFS = "update_checker"
    private const val API_URL =
        "https://api.github.com/repos/mauladanahabibie/MaxCloner/releases/latest"
    const val RELEASES_URL = "https://github.com/mauladanahabibie/MaxCloner/releases"
    private const val DAY_MS = 24L * 60 * 60 * 1000

    fun maybeCheck(activity: Activity) {
        val prefs = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (now - prefs.getLong("last_check", 0L) < DAY_MS) return
        prefs.edit().putLong("last_check", now).apply()
        Thread {
            val result = runCatching { fetchLatest() }.getOrNull() ?: return@Thread
            val (tag, url) = result
            val current = runCatching {
                activity.packageManager.getPackageInfo(activity.packageName, 0).versionName
            }.getOrNull() ?: return@Thread
            if (!isNewer(tag, current)) return@Thread
            if (prefs.getString("skipped", null) == tag) return@Thread
            activity.runOnUiThread {
                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                MaterialAlertDialogBuilder(activity)
                    .setTitle(activity.getString(R.string.update_available_title, tag))
                    .setMessage(activity.getString(R.string.update_available_message, current))
                    .setPositiveButton(R.string.update_download) { _, _ ->
                        runCatching {
                            activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                        }
                    }
                    .setNegativeButton(R.string.update_later, null)
                    .setNeutralButton(R.string.update_skip) { _, _ ->
                        prefs.edit().putString("skipped", tag).apply()
                    }
                    .show()
            }
        }.start()
    }

    private fun fetchLatest(): Pair<String, String>? {
        val conn = URL(API_URL).openConnection() as HttpURLConnection
        conn.connectTimeout = 7000
        conn.readTimeout = 7000
        conn.setRequestProperty("Accept", "application/vnd.github+json")
        conn.setRequestProperty("User-Agent", "MaxCloner")
        return try {
            if (conn.responseCode !in 200..299) return null
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val tag = Regex(""""tag_name"\s*:\s*"([^"]+)"""").find(body)?.groupValues?.get(1)
                ?: return null
            val url = Regex(""""html_url"\s*:\s*"([^"]+)"""").find(body)?.groupValues?.get(1)
                ?: RELEASES_URL
            tag to url
        } finally {
            conn.disconnect()
        }
    }

    fun isNewer(tag: String, current: String): Boolean {
        fun parts(v: String) = v.trim().removePrefix("v").removePrefix("V")
            .split(".", "-", "_").mapNotNull { it.toIntOrNull() }
        val a = parts(tag)
        val b = parts(current)
        if (a.isEmpty() || b.isEmpty()) return false
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }
}
