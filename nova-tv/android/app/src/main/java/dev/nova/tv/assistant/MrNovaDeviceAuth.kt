package dev.nova.tv.assistant

import android.content.SharedPreferences

/**
 * Stores the auto-generated per-device key returned by Supabase `/register-device`.
 *
 * Solves the 1,000+ user key problem:
 *  - Every install registers itself automatically once and gets its own unique `mnv_dev_...` token.
 *  - Only the SHA-256 hash lives in Supabase Postgres (`nova_devices.token_hash`).
 *  - Zero manual key generation by the owner, zero login friction for users, isolated per-device quota.
 */
class MrNovaDeviceAuth(private val prefs: SharedPreferences) {

    fun load(): MrNovaDeviceCredentials? {
        val id = prefs.getString(KEY_DEVICE_ID, null)?.takeIf { it.isNotBlank() } ?: return null
        val token = prefs.getString(KEY_DEVICE_TOKEN, null)?.takeIf { it.startsWith("mnv_dev_") } ?: return null
        val limit = prefs.getInt(KEY_DAILY_LIMIT, MrNovaConfig.DAILY_QUOTA_FALLBACK)
        return MrNovaDeviceCredentials(deviceId = id, deviceToken = token, dailyLimit = limit)
    }

    fun save(creds: MrNovaDeviceCredentials) {
        prefs.edit()
            .putString(KEY_DEVICE_ID, creds.deviceId)
            .putString(KEY_DEVICE_TOKEN, creds.deviceToken)
            .putInt(KEY_DAILY_LIMIT, creds.dailyLimit)
            .apply()
    }

    fun clear() {
        prefs.edit()
            .remove(KEY_DEVICE_ID)
            .remove(KEY_DEVICE_TOKEN)
            .remove(KEY_DAILY_LIMIT)
            .apply()
    }

    fun shortId(): String = load()?.deviceId?.take(8).orEmpty()

    companion object {
        private const val KEY_DEVICE_ID = "mr_nova_device_id"
        private const val KEY_DEVICE_TOKEN = "mr_nova_device_token"
        private const val KEY_DAILY_LIMIT = "mr_nova_daily_limit"
    }
}
