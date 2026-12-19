package top.niunaijun.blackboxa.util

import org.json.JSONObject

data class DetectedApproval(
    val id: String,
    val title: String,
    val body: String,
    val type: ApprovalType
)

/**
 * DOM-side detection of Muse permission/approval cards inside a slot WebView.
 *
 * The script looks for a visible Allow/Approve-style button that has a
 * Deny-style sibling nearby (the shape of a permission card), tags both
 * buttons with a stable id, and returns the card text as JSON. Clicking is
 * done by id so the native panel approves the exact card it showed.
 */
object ApprovalDetector {

    private val ALLOW_WORDS = listOf(
        "allow", "approve", "izinkan", "setujui", "yes, allow", "allow once",
        "allow always", "approve once"
    )
    private val DENY_WORDS = listOf(
        "deny", "decline", "reject", "tolak", "not now", "cancel", "batal"
    )

    fun detectScript(): String {
        val allow = ALLOW_WORDS.joinToString(",") { "'$it'" }
        val deny = DENY_WORDS.joinToString(",") { "'$it'" }
        return """
            (function() {
              try {
                var ALLOW = [$allow], DENY = [$deny];
                function norm(s) { return (s || '').replace(/\s+/g, ' ').trim().toLowerCase(); }
                function visible(el) {
                  var r = el.getBoundingClientRect();
                  if (r.width < 8 || r.height < 8) return false;
                  var st = window.getComputedStyle(el);
                  return st.visibility !== 'hidden' && st.display !== 'none' && st.opacity !== '0';
                }
                function matches(el, words) {
                  var t = norm(el.innerText || el.textContent || el.getAttribute('aria-label'));
                  if (!t || t.length > 40) return false;
                  for (var i = 0; i < words.length; i++) {
                    if (t === words[i] || t.indexOf(words[i]) === 0) return true;
                  }
                  return false;
                }
                var buttons = Array.prototype.slice.call(
                  document.querySelectorAll('button, [role="button"], a'));
                var allowBtn = null, denyBtn = null, card = null;
                for (var i = 0; i < buttons.length && !allowBtn; i++) {
                  var b = buttons[i];
                  if (!visible(b) || !matches(b, ALLOW)) continue;
                  // Walk up looking for a container that also holds a Deny button.
                  var node = b;
                  for (var depth = 0; depth < 6 && node; depth++) {
                    node = node.parentElement;
                    if (!node) break;
                    var inner = node.querySelectorAll('button, [role="button"], a');
                    for (var j = 0; j < inner.length; j++) {
                      if (inner[j] !== b && visible(inner[j]) && matches(inner[j], DENY)) {
                        allowBtn = b; denyBtn = inner[j]; card = node; break;
                      }
                    }
                    if (allowBtn) break;
                  }
                }
                if (!allowBtn) return '';
                var text = norm(card.innerText || card.textContent).slice(0, 600);
                // Require permission-ish context so ordinary Allow buttons are ignored.
                if (!/(permission|approve|approval|allow|izin|setuju|access|akses)/.test(text)) return '';
                var id = allowBtn.getAttribute('data-mc-approval');
                if (!id) {
                  id = 'mc' + Math.abs(text.split('').reduce(function(a, c) {
                    return ((a << 5) - a + c.charCodeAt(0)) | 0;
                  }, 0)).toString(36);
                  allowBtn.setAttribute('data-mc-approval', id);
                  if (denyBtn) denyBtn.setAttribute('data-mc-approval-deny', id);
                }
                var title = text.split(/[.!?\n]/)[0].slice(0, 120);
                return JSON.stringify({ id: id, title: title, body: text });
              } catch (e) { return ''; }
            })();
        """.trimIndent()
    }

    fun clickScript(id: String, approve: Boolean): String {
        val attr = if (approve) "data-mc-approval" else "data-mc-approval-deny"
        val safeId = id.replace(Regex("[^A-Za-z0-9_-]"), "")
        return """
            (function() {
              try {
                var el = document.querySelector('[$attr="$safeId"]');
                if (!el) return 'missing';
                el.scrollIntoView({ block: 'center' });
                el.click();
                return 'clicked';
              } catch (e) { return 'error'; }
            })();
        """.trimIndent()
    }

    /** evaluateJavascript returns a JSON-encoded string (or "null"). */
    fun parse(raw: String?): DetectedApproval? {
        if (raw.isNullOrBlank() || raw == "null") return null
        return runCatching {
            val inner = JSONObject("{\"v\":$raw}").optString("v")
            if (inner.isBlank()) return null
            val obj = JSONObject(inner)
            val id = obj.optString("id")
            if (id.isBlank()) return null
            val body = obj.optString("body")
            DetectedApproval(
                id = id,
                title = obj.optString("title").ifBlank { body.take(120) },
                body = body,
                type = ApprovalStore.classify(body)
            )
        }.getOrNull()
    }
}
