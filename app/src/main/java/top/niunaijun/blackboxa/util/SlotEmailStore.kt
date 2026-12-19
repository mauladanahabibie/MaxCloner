package top.niunaijun.blackboxa.util

import android.content.Context
import org.json.JSONObject

/**
 * Per-slot login email. Fill-only autofill on the Muse login screen;
 * passwords are never stored or submitted by MaxCloner.
 */
object SlotEmailStore {
    private const val PREFS = "slot_emails"

    fun emailFor(context: Context, profileId: String): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(profileId, "") ?: ""

    fun setEmail(context: Context, profileId: String, email: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(profileId, email.trim()).apply()
    }

    /** JS that fills the email field only, if empty, and fires input events. */
    fun autofillScript(email: String): String {
        val quoted = JSONObject.quote(email)
        return """
            (function(){
              try {
                var email = $quoted;
                if (!email) return 'no-email';
                var inputs = document.querySelectorAll(
                  'input[type="email"], input[name*="email" i], input[autocomplete="email"], input[placeholder*="email" i]'
                );
                for (var i = 0; i < inputs.length; i++) {
                  var el = inputs[i];
                  if (el.offsetParent === null) continue;
                  if (el.value && el.value.trim()) return 'already-filled';
                  var setter = Object.getOwnPropertyDescriptor(
                    window.HTMLInputElement.prototype, 'value').set;
                  setter.call(el, email);
                  el.dispatchEvent(new Event('input', {bubbles:true}));
                  el.dispatchEvent(new Event('change', {bubbles:true}));
                  return 'filled';
                }
                return 'not-found';
              } catch (e) { return 'error'; }
            })();
        """.trimIndent()
    }
}
