package top.niunaijun.blackboxa.util

import android.content.Context

/** Permission categories a Muse approval card can fall into. */
enum class ApprovalType(val id: String) {
    BROWSER("browser"),
    FILE("file"),
    SHELL("shell"),
    OTHER("other"),
    UNKNOWN("unknown");

    companion object {
        fun fromId(raw: String?): ApprovalType =
            entries.firstOrNull { it.id == raw } ?: UNKNOWN
    }
}

/**
 * Auto Approve rules, stored in SharedPreferences.
 *
 * Mirrors muse2gate's safety model:
 * - Checkout / purchase / payment cards are NEVER auto-approved, even in YOLO mode.
 * - YOLO mode approves all non-purchase cards.
 * - Trusted rules (comma/newline-separated domains or action keywords) auto-approve
 *   matching non-purchase cards even when category toggles / YOLO are OFF.
 * - Every category defaults OFF.
 */
object ApprovalStore {

    private const val PREF_NAME = "MaxClonerApprovalPrefs"
    private const val KEY_ENABLED = "approval_panel_enabled"
    private const val KEY_AUTO_PREFIX = "auto_approve_"
    private const val KEY_TRUSTED_RULES = "trusted_rules"

    private val PURCHASE_REGEX = Regex(
        "\\b(checkout|purchase|payment|billing|order_total|amount_due|pembelian|pembayaran|" +
            "place (?:an )?order|complete (?:the )?(?:purchase|order|checkout)|" +
            "pay now|buy now|bayar sekarang|beli sekarang|confirm (?:the )?payment|" +
            "konfirmasi pembayaran|approve at checkout|setujui saat checkout|" +
            "virtual card|credit card|kartu kredit|preapproved purchase)\\b",
        RegexOption.IGNORE_CASE
    )
    private val TOTAL_LABEL_REGEX = Regex(
        "\\b(total|amount|harga|bayar|payment|checkout)\\b",
        RegexOption.IGNORE_CASE
    )
    private val MONEY_VALUE_REGEX = Regex(
        "(?:rp|idr|usd|\\$|€|£)\\s?[\\d.,]+|[\\d.,]+\\s?(?:rp|idr|usd)",
        RegexOption.IGNORE_CASE
    )

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    fun isPanelEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ENABLED, true)

    fun setPanelEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_ENABLED, enabled).apply()
    }

    fun isAutoApprove(context: Context, type: ApprovalType): Boolean =
        prefs(context).getBoolean(KEY_AUTO_PREFIX + type.id, false)

    fun setAutoApprove(context: Context, type: ApprovalType, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_AUTO_PREFIX + type.id, enabled).apply()
    }

    fun getTrustedRulesRaw(context: Context): String =
        prefs(context).getString(KEY_TRUSTED_RULES, "").orEmpty()

    fun setTrustedRulesRaw(context: Context, raw: String) {
        prefs(context).edit().putString(KEY_TRUSTED_RULES, raw.trim()).apply()
    }

    fun parseTrustedRules(raw: String): List<String> =
        raw.split(Regex("[,\\n;]"))
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() }

    /** YOLO mode: panel on + every category (including Unknown) auto-approved (except purchases). */
    fun isYolo(context: Context): Boolean =
        isPanelEnabled(context) && ApprovalType.entries.all { isAutoApprove(context, it) }

    fun setYolo(context: Context, enabled: Boolean) {
        if (enabled) setPanelEnabled(context, true)
        ApprovalType.entries.forEach { setAutoApprove(context, it, enabled) }
    }

    /** True when the card spends money; purchase cards always wait for the owner. */
    fun isPurchaseCard(cardText: String): Boolean {
        if (cardText.isBlank()) return false
        if (PURCHASE_REGEX.containsMatchIn(cardText)) return true
        return TOTAL_LABEL_REGEX.containsMatchIn(cardText) && MONEY_VALUE_REGEX.containsMatchIn(cardText)
    }

    fun matchesTrustedRule(cardText: String, rawRules: String): Boolean {
        val rules = parseTrustedRules(rawRules)
        if (rules.isEmpty() || cardText.isBlank()) return false
        val lower = cardText.lowercase()
        return rules.any { lower.contains(it) }
    }

    fun shouldAutoApprove(context: Context, type: ApprovalType, cardText: String = ""): Boolean {
        if (!isPanelEnabled(context)) return false
        if (isPurchaseCard(cardText)) return false
        if (isAutoApprove(context, type)) return true
        return matchesTrustedRule(cardText, getTrustedRulesRaw(context))
    }

    fun hasAnyAutoApproveEnabled(context: Context): Boolean =
        isPanelEnabled(context) && (
            ApprovalType.entries.any { isAutoApprove(context, it) } ||
                parseTrustedRules(getTrustedRulesRaw(context)).isNotEmpty()
            )

    /** Best-effort classification from the card text. Order matters: shell > file > browser. */
    fun classify(text: String): ApprovalType {
        val t = text.lowercase()
        fun has(vararg words: String) = words.any { t.contains(it) }
        return when {
            has(
                "shell", "terminal", "command", "exec", "bash", "powershell",
                "run a script", "jalankan perintah", "perintah", "sandbox"
            ) -> ApprovalType.SHELL
            has(
                "file", "folder", "directory", "read ", "write ", "delete",
                "download", "upload", "berkas", "unduh", "unggah", "hapus"
            ) -> ApprovalType.FILE
            has(
                "browser", "website", "web page", "open ", "visit", "navigate",
                "url", "situs", "halaman web", "buka", "cloud browser"
            ) -> ApprovalType.BROWSER
            has(
                "permission", "approve", "approval", "allow", "izin", "setuju",
                "persetujuan", "connector", "konektor", "tool", "agent"
            ) -> ApprovalType.OTHER
            else -> ApprovalType.UNKNOWN
        }
    }
}
