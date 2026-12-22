package com.example.data.storage

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.example.data.model.RouterCredentials

@Suppress("DEPRECATION")
class CredentialStorage(context: Context) {

    private val appContext = context.applicationContext
    private val prefs: SharedPreferences = createEncryptedPrefs(appContext)

    private fun createEncryptedPrefs(context: Context): SharedPreferences {
        return try {
            buildEncryptedPrefs(context)
        } catch (_: Exception) {
            // If Android Keystore keys were invalidated (e.g. reinstall/reset), recreate safely.
            context.deleteSharedPreferences(PREFS_FILE_NAME)
            buildEncryptedPrefs(context)
        }
    }

    private fun buildEncryptedPrefs(context: Context): SharedPreferences {
        val masterKey = MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()

        return EncryptedSharedPreferences.create(
            context,
            PREFS_FILE_NAME,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }

    fun save(credentials: RouterCredentials) {
        prefs.edit()
            .putString(KEY_HOST, credentials.host.trim())
            .putString(KEY_USERNAME, credentials.username.trim())
            .putString(KEY_PASSWORD, credentials.password.trim())
            .apply()
    }

    fun load(): RouterCredentials? {
        val host = prefs.getString(KEY_HOST, null)?.trim().orEmpty()
        val username = prefs.getString(KEY_USERNAME, null)?.trim().orEmpty()
        val password = prefs.getString(KEY_PASSWORD, null).orEmpty()
        if (host.isEmpty() || username.isEmpty() || password.isEmpty()) {
            return null
        }
        return RouterCredentials(
            host = host,
            username = username,
            password = password
        )
    }

    fun hasSavedCredentials(): Boolean = load() != null

    fun clear() {
        prefs.edit().clear().apply()
    }

    companion object {
        private const val PREFS_FILE_NAME = "flybox_encrypted_prefs"
        private const val KEY_HOST = "router_host"
        private const val KEY_USERNAME = "router_username"
        private const val KEY_PASSWORD = "router_password"
        const val DEFAULT_HOST = "192.168.1.1"
    }
}
