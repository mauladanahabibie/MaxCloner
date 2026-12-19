package top.niunaijun.blackboxa.util

import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.webkit.WebView
import org.json.JSONObject

data class DetectedApproval(
    val id: String,
    val title: String,
    val body: String,
    val type: ApprovalType,
    val nx: Float = -1f,
    val ny: Float = -1f
)

/**
 * DOM-side detection & trusted native-touch + JS click dispatch for Muse permission/approval cards
 * inside a WebView.
 */
object ApprovalDetector {

    private const val TAG = "MCApproval"

    private val ALLOW_WORDS = listOf(
        "allow", "approve", "allow once", "allow always", "always allow", "yes, allow", "approve once",
        "izinkan", "izinkan sekali", "selalu izinkan", "izinkan selalu", "setujui"
    )
    private val DENY_WORDS = listOf(
        "deny", "decline", "reject", "don't allow", "do not allow", "tolak", "jangan izinkan", "not now", "cancel", "batal"
    )

    fun detectScript(): String {
        // JSONArray escapes quotes ("don't allow") so the injected script stays valid JS.
        val allow = org.json.JSONArray(ALLOW_WORDS).toString().removeSurrounding("[", "]")
        val deny = org.json.JSONArray(DENY_WORDS).toString().removeSurrounding("[", "]")
        return """
            (function() {
              try {
                var ALLOW = [$allow], DENY = [$deny];
                function norm(s) { return (s || '').replace(/\s+/g, ' ').trim().toLowerCase(); }
                function visible(el) {
                  if (!el || !el.getBoundingClientRect) return false;
                  var r = el.getBoundingClientRect();
                  if (r.width < 12 || r.height < 12) return false;
                  var st = window.getComputedStyle(el);
                  return st.visibility !== 'hidden' && st.display !== 'none' && parseFloat(st.opacity || '1') > 0.05;
                }
                var ALLOW_RE = /^(allow|approve|izinkan|setujui)( (once|always|sekali|selalu)| for this (task|space|artefact|artifact|scheduled task)| all web access for this task| web access for this task)?$/;
                var DENY_RE = /^(deny|decline|reject|tolak)( for this (task|space|artefact|artifact|scheduled task))?$/;
                function exactMatch(el, words) {
                  var label = norm(el.getAttribute && el.getAttribute('aria-label'));
                  var t = norm(el.innerText || el.textContent) || label;
                  var re = words === ALLOW ? ALLOW_RE : DENY_RE;
                  if (label === 'allow pending approval' && words === ALLOW) return true;
                  if (label === 'deny pending approval' && words === DENY) return true;
                  if (!t || t.length > 48) return false;
                  if (re.test(t)) return true;
                  for (var i = 0; i < words.length; i++) {
                    if (t === words[i]) return true;
                  }
                  return false;
                }
                function isInteractive(el) {
                  if (!el) return false;
                  var tag = (el.tagName || '').toLowerCase();
                  if (tag === 'button' || tag === 'a') return true;
                  if (el.getAttribute('role') === 'button' || el.hasAttribute('tabindex')) return true;
                  try { return window.getComputedStyle(el).cursor === 'pointer'; } catch (_) { return false; }
                }
                function clickableTarget(el) {
                  var cur = el;
                  for (var d = 0; d < 5 && cur; d++) {
                    if (isInteractive(cur)) return cur;
                    cur = cur.parentElement;
                  }
                  return null;
                }
                function collectAll(root, out) {
                  if (!root || !root.querySelectorAll) return;
                  var nodes = root.querySelectorAll('button, [role="button"], a, [tabindex], div, span');
                  for (var i = 0; i < nodes.length; i++) {
                    var el = nodes[i];
                    var tag = (el.tagName || '').toLowerCase();
                    if ((tag === 'div' || tag === 'span') && el.children && el.children.length > 2) continue;
                    out.push(el);
                  }
                  var all = root.querySelectorAll('*');
                  for (var k = 0; k < all.length; k++) {
                    if (all[k].shadowRoot) collectAll(all[k].shadowRoot, out);
                  }
                }
                var candidates = [];
                collectAll(document, candidates);
                var allowBtn = null, denyBtn = null, card = null;
                for (var i = 0; i < candidates.length && !allowBtn; i++) {
                  var raw = candidates[i];
                  if (!exactMatch(raw, ALLOW) || !visible(raw)) continue;
                  var b = clickableTarget(raw);
                  if (!b || !visible(b)) continue;
                  var node = b;
                  for (var depth = 0; depth < 8 && node; depth++) {
                    node = node.parentElement;
                    if (!node || node === document.body || node === document.documentElement) break;
                    var inner = node.querySelectorAll('button, [role="button"], a, [tabindex], div, span');
                    for (var j = 0; j < inner.length; j++) {
                      var cand = inner[j];
                      if (cand === b || cand === raw || b.contains(cand) || cand.contains(b)) continue;
                      if ((cand.tagName === 'DIV' || cand.tagName === 'SPAN') && cand.children && cand.children.length > 2) continue;
                      if (exactMatch(cand, DENY) && visible(cand)) {
                        var dBtn = clickableTarget(cand);
                        if (dBtn && visible(dBtn)) {
                          allowBtn = b;
                          denyBtn = dBtn;
                          card = node;
                          break;
                        }
                      }
                    }
                    if (allowBtn) break;
                  }
                }
                if (!allowBtn || !card) return '';
                // Expand card container 1-2 levels up if we only grabbed the button row ("allow deny")
                var expand = card;
                for (var up = 0; up < 3 && expand && expand.parentElement; up++) {
                  var txt = norm(expand.innerText || expand.textContent);
                  if (txt.length >= 28) break;
                  if (expand.parentElement === document.body) break;
                  expand = expand.parentElement;
                }
                var text = norm((expand || card).innerText || (expand || card).textContent).slice(0, 600);
                var id = allowBtn.getAttribute('data-mc-approval');
                if (!id) {
                  id = 'mc' + Math.abs(text.split('').reduce(function(a, c) {
                    return ((a << 5) - a + c.charCodeAt(0)) | 0;
                  }, 0)).toString(36);
                  allowBtn.setAttribute('data-mc-approval', id);
                  if (denyBtn) denyBtn.setAttribute('data-mc-approval-deny', id);
                }
                var rect = allowBtn.getBoundingClientRect();
                var vw = window.innerWidth || document.documentElement.clientWidth || 1;
                var vh = window.innerHeight || document.documentElement.clientHeight || 1;
                var nx = (rect.left + rect.width / 2) / vw;
                var ny = (rect.top + rect.height / 2) / vh;
                var title = text.split(/[.!?\n]/)[0].slice(0, 120);
                return JSON.stringify({ id: id, title: title, body: text, nx: nx, ny: ny });
              } catch (e) { return ''; }
            })();
        """.trimIndent()
    }

    /**
     * Dispatches a REAL trusted Android MotionEvent (ACTION_DOWN + ACTION_UP) directly onto the
     * WebView at the button's normalized viewport coordinates (produces event.isTrusted === true
     * inside Chromium / React / Meta Comet), plus JS fallback for off-screen background tabs.
     */
    fun triggerApproveClick(
        webView: WebView,
        detected: DetectedApproval,
        approve: Boolean = true,
        onResult: ((stillPending: Boolean) -> Unit)? = null
    ) {
        val canNativeTap = approve &&
            webView.isShown &&
            webView.width > 0 &&
            webView.height > 0 &&
            detected.nx in 0.02f..0.98f &&
            detected.ny in 0.02f..0.98f

        if (canNativeTap) {
            nativeTap(webView, detected.nx * webView.width, detected.ny * webView.height)
        }
        // Native tap can be swallowed (overlay, stale coords, background tab):
        // always follow with a DOM click on the tagged button if it is still there.
        webView.postDelayed({
            runCatching {
                webView.evaluateJavascript(clickScript(detected.id, approve)) { res ->
                    Log.i(TAG, "approve id=${detected.id} native=$canNativeTap js=$res")
                }
            }
        }, if (canNativeTap) 700L else 0L)
        if (onResult != null) {
            webView.postDelayed({
                runCatching {
                    webView.evaluateJavascript(detectScript()) { raw ->
                        val again = parse(raw)
                        onResult(again != null && again.id == detected.id)
                    }
                }
            }, 2_600L)
        }
    }

    private fun nativeTap(view: View, x: Float, y: Float) {
        val props = arrayOf(MotionEvent.PointerProperties().apply {
            id = 0
            toolType = MotionEvent.TOOL_TYPE_FINGER
        })
        val coords = arrayOf(MotionEvent.PointerCoords().apply {
            this.x = x
            this.y = y
            pressure = 1f
            size = 1f
        })
        val downTime = SystemClock.uptimeMillis()
        fun event(action: Int, time: Long) = MotionEvent.obtain(
            downTime, time, action, 1, props, coords, 0, 0, 1f, 1f, 0, 0,
            InputDevice.SOURCE_TOUCHSCREEN, 0
        )
        val down = event(MotionEvent.ACTION_DOWN, downTime)
        runCatching { view.dispatchTouchEvent(down) }
        down.recycle()
        view.postDelayed({
            val up = event(MotionEvent.ACTION_UP, SystemClock.uptimeMillis())
            runCatching { view.dispatchTouchEvent(up) }
            up.recycle()
        }, 60L)
    }

    fun clickScript(id: String, approve: Boolean): String {
        val attr = if (approve) "data-mc-approval" else "data-mc-approval-deny"
        val safeId = id.replace(Regex("[^A-Za-z0-9_-]"), "")
        return """
            (function() {
              try {
                function findByAttr(root) {
                  var el = root.querySelector('[$attr="$safeId"]');
                  if (el) return el;
                  var all = root.querySelectorAll('*');
                  for (var i = 0; i < all.length; i++) {
                    if (all[i].shadowRoot) {
                      var found = findByAttr(all[i].shadowRoot);
                      if (found) return found;
                    }
                  }
                  return null;
                }
                var el = findByAttr(document);
                if (!el && '$attr' === 'data-mc-approval') {
                  var re = /^(allow|approve|izinkan|setujui)( (once|always|sekali|selalu)| for this (task|space|artefact|artifact|scheduled task))?$/;
                  var bs = document.querySelectorAll('button, [role="button"]');
                  for (var b = 0; b < bs.length && !el; b++) {
                    var lbl = (bs[b].getAttribute('aria-label') || '').toLowerCase();
                    var tx = (bs[b].innerText || '').replace(/\s+/g, ' ').trim().toLowerCase();
                    if (lbl === 'allow pending approval' || re.test(tx)) el = bs[b];
                  }
                }
                if (!el) return 'missing';
                el.scrollIntoView({ block: 'center' });
                var r = el.getBoundingClientRect();
                var cx = r.left + r.width / 2;
                var cy = r.top + r.height / 2;
                var opts = { bubbles: true, cancelable: true, view: window, clientX: cx, clientY: cy, button: 0, buttons: 1 };
                var hit = document.elementFromPoint(cx, cy);
                if (hit && el.contains(hit)) el = hit;
                try { el.focus(); } catch (_) {}
                if (typeof PointerEvent === 'function') {
                  el.dispatchEvent(new PointerEvent('pointerdown', Object.assign({ pointerId: 1, pointerType: 'touch', isPrimary: true }, opts)));
                }
                el.dispatchEvent(new MouseEvent('mousedown', opts));
                if (typeof PointerEvent === 'function') {
                  el.dispatchEvent(new PointerEvent('pointerup', Object.assign({ pointerId: 1, pointerType: 'touch', isPrimary: true }, opts)));
                }
                el.dispatchEvent(new MouseEvent('mouseup', opts));
                if (typeof el.click === 'function') el.click();
                else el.dispatchEvent(new MouseEvent('click', opts));
                return 'clicked';
              } catch (e) { return 'error'; }
            })();
        """.trimIndent()
    }

    /**
     * Lightweight DOM snapshot of the latest assistant message / unread count on Muse Web
     * so MaxCloner can post a native Android notification when a new reply arrives in background.
     */
    fun messageDigestScript(): String {
        return """
            (function() {
              try {
                var host = (location.hostname || '').toLowerCase();
                if (host.indexOf('muse.ai') === -1 && host.indexOf('meta.ai') === -1) return '';
                var msgs = document.querySelectorAll('[data-message-author-role="assistant"], [data-role="assistant"], article, [role="listitem"]');
                var last = '';
                for (var i = msgs.length - 1; i >= 0; i--) {
                  var t = (msgs[i].innerText || '').replace(/\s+/g, ' ').trim();
                  if (t.length >= 4) { last = t.slice(0, 180); break; }
                }
                if (!last) return '';
                var sig = Math.abs(last.split('').reduce(function(a, c) {
                  return ((a << 5) - a + c.charCodeAt(0)) | 0;
                }, 0)).toString(36);
                return JSON.stringify({ sig: sig, text: last });
              } catch (e) { return ''; }
            })();
        """.trimIndent()
    }

    fun parseMessageDigest(raw: String?): Pair<String, String>? {
        if (raw.isNullOrBlank() || raw == "null") return null
        return runCatching {
            val inner = JSONObject("{\"v\":$raw}").optString("v")
            if (inner.isBlank()) return null
            val obj = JSONObject(inner)
            val sig = obj.optString("sig")
            val text = obj.optString("text")
            if (sig.isBlank() || text.isBlank()) null else (sig to text)
        }.getOrNull()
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
            val nx = obj.optDouble("nx", -1.0).toFloat()
            val ny = obj.optDouble("ny", -1.0).toFloat()
            DetectedApproval(
                id = id,
                title = obj.optString("title").ifBlank { body.take(120) },
                body = body,
                type = ApprovalStore.classify(body),
                nx = nx,
                ny = ny
            )
        }.getOrNull()
    }
}
