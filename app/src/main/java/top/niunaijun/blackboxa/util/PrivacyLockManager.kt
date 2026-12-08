package top.niunaijun.blackboxa.util

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Properties
import top.niunaijun.blackboxa.R
import top.niunaijun.blackboxa.databinding.DialogPrivacyPinBinding

/**
 * Manages MaxCloner App Lock (custom PIN + system Biometric/Device Credential) and
 * FLAG_SECURE privacy screen (hides content in Recents & blocks screenshots across all processes).
 */
object PrivacyLockManager {

    private const val PREF_NAME = "MaxClonerPrivacy"
    private const val KEY_LOCK_ENABLED = "app_lock_enabled"
    private const val KEY_PIN_HASH = "pin_hash_sha256"
    private const val MIRROR_FILE = "privacy_mirror.properties"
    private const val UNLOCK_GRACE_MS = 90_000L

    @Volatile
    private var lastUnlockedAtMs: Long = 0L

    fun isValidPin(pin: String): Boolean {
        val clean = pin.trim()
        return clean.length in 4..8 && clean.all { it.isDigit() }
    }

    fun hashPin(pin: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("mc_salt_v1:${pin.trim()}".toByteArray(StandardCharsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun verifyPinHash(inputPin: String, storedHash: String?): Boolean {
        if (storedHash.isNullOrBlank() || inputPin.isBlank()) return false
        return hashPin(inputPin) == storedHash
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    fun isAppLockEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_LOCK_ENABLED, false)

    fun setAppLockEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_LOCK_ENABLED, enabled).commit()
        if (enabled) markUnlocked()
    }

    fun hasPin(context: Context): Boolean =
        !prefs(context).getString(KEY_PIN_HASH, null).isNullOrBlank()

    fun savePin(context: Context, pin: String) {
        prefs(context).edit().putString(KEY_PIN_HASH, hashPin(pin)).commit()
    }

    fun verifyPin(context: Context, inputPin: String): Boolean =
        verifyPinHash(inputPin, prefs(context).getString(KEY_PIN_HASH, null))

    fun isPrivacyScreenEnabled(context: Context): Boolean {
        val file = File(context.applicationContext.filesDir, MIRROR_FILE)
        if (!file.isFile) return false
        return runCatching {
            val props = Properties()
            FileInputStream(file).use { props.load(it) }
            props.getProperty("flag_secure") == "true"
        }.getOrDefault(false)
    }

    fun setPrivacyScreenEnabled(context: Context, enabled: Boolean) {
        runCatching {
            val props = Properties()
            props.setProperty("flag_secure", enabled.toString())
            val file = File(context.applicationContext.filesDir, MIRROR_FILE)
            val tmp = File(file.parentFile, "$MIRROR_FILE.tmp")
            FileOutputStream(tmp).use { props.store(it, "MaxCloner Privacy Mirror") }
            if (!tmp.renameTo(file)) {
                FileOutputStream(file).use { props.store(it, "MaxCloner Privacy Mirror") }
                tmp.delete()
            }
        }
    }

    fun applyPrivacyFlag(activity: Activity) {
        if (isPrivacyScreenEnabled(activity)) {
            activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    fun markUnlocked() {
        lastUnlockedAtMs = System.currentTimeMillis()
    }

    fun needsUnlock(context: Context): Boolean {
        if (!isAppLockEnabled(context)) return false
        if (!hasPin(context) && !isDeviceCredentialAvailable(context)) return false
        return (System.currentTimeMillis() - lastUnlockedAtMs) > UNLOCK_GRACE_MS
    }

    fun isDeviceCredentialAvailable(context: Context): Boolean {
        val km = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager ?: return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            km.isDeviceSecure
        } else {
            km.isKeyguardSecure
        }
    }

    @Suppress("DEPRECATION")
    fun createDeviceCredentialIntent(context: Context): Intent? {
        val km = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager ?: return null
        return runCatching {
            km.createConfirmDeviceCredentialIntent(
                context.getString(R.string.privacy_unlock_title),
                context.getString(R.string.privacy_unlock_message)
            )
        }.getOrNull()
    }

    fun showSetPinDialog(context: Context, onSaved: () -> Unit) {
        val binding = DialogPrivacyPinBinding.inflate(LayoutInflater.from(context))
        binding.tvPinMessage.setText(R.string.privacy_set_pin_message)

        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle(R.string.privacy_set_pin_title)
            .setView(binding.root)
            .setPositiveButton(R.string.done, null)
            .setNegativeButton(R.string.cancel, null)
            .create()

        dialog.setOnShowListener {
            dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val pin = binding.etPrivacyPin.text?.toString().orEmpty()
                if (!isValidPin(pin)) {
                    binding.tvPinError.setText(R.string.privacy_pin_invalid)
                    binding.tvPinError.visibility = View.VISIBLE
                    return@setOnClickListener
                }
                savePin(context, pin)
                setAppLockEnabled(context, true)
                dialog.dismiss()
                onSaved()
            }
        }
        dialog.show()
    }

    fun showUnlockDialog(
        activity: Activity,
        onRequestDeviceBiometric: (() -> Unit)? = null,
        onUnlocked: () -> Unit,
        onCancel: () -> Unit
    ) {
        val binding = DialogPrivacyPinBinding.inflate(LayoutInflater.from(activity))
        binding.tvPinMessage.setText(R.string.privacy_unlock_message)

        val builder = MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.privacy_unlock_title)
            .setView(binding.root)
            .setCancelable(false)
            .setPositiveButton(R.string.privacy_unlock_button, null)
            .setNegativeButton(R.string.cancel) { _, _ -> onCancel() }

        if (onRequestDeviceBiometric != null && isDeviceCredentialAvailable(activity)) {
            builder.setNeutralButton(R.string.privacy_use_biometric) { _, _ ->
                onRequestDeviceBiometric()
            }
        }

        val dialog = builder.create()
        dialog.setOnShowListener {
            dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val pin = binding.etPrivacyPin.text?.toString().orEmpty()
                if (verifyPin(activity, pin)) {
                    markUnlocked()
                    dialog.dismiss()
                    onUnlocked()
                } else {
                    binding.tvPinError.setText(R.string.privacy_pin_wrong)
                    binding.tvPinError.visibility = View.VISIBLE
                    binding.etPrivacyPin.setText("")
                }
            }
        }
        dialog.show()
    }
}
