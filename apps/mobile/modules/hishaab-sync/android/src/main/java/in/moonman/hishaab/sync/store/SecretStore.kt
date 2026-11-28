package `in`.moonman.hishaab.sync.store

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Secrets for the sync worker (H-5): an AES-256-GCM key that never leaves the Android Keystore, and the
 * ciphertext in private SharedPreferences (decision 2026-11-26: no androidx security-crypto). Backups are
 * off for the app (`allowBackup = false`); even a copied prefs file is useless without this phone's Keystore.
 */
class SecretStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    @Synchronized
    fun put(name: String, value: String) {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val ct = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        val stored = "${b64(cipher.iv)}:${b64(ct)}"
        check(prefs.edit().putString(name, stored).commit()) { "could not save secret" }
    }

    /** Null when missing or unreadable (e.g. the Keystore key was wiped): the phone then needs setup again. */
    @Synchronized
    fun get(name: String): String? {
        val stored = prefs.getString(name, null) ?: return null
        val parts = stored.split(':')
        if (parts.size != 2) return null
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(TAG_BITS, unb64(parts[0])))
            String(cipher.doFinal(unb64(parts[1])), Charsets.UTF_8)
        } catch (e: GeneralSecurityException) {
            null
        } catch (e: IllegalArgumentException) {
            null
        }
    }

    @Synchronized
    fun remove(vararg names: String) {
        val edit = prefs.edit()
        names.forEach { edit.remove(it) }
        edit.commit()
    }

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return gen.generateKey()
    }

    private fun b64(bytes: ByteArray) = Base64.encodeToString(bytes, Base64.NO_WRAP)
    private fun unb64(text: String) = Base64.decode(text, Base64.NO_WRAP)

    companion object {
        private const val PREFS = "hishaab_secrets"
        private const val KEYSTORE = "AndroidKeyStore"
        private const val ALIAS = "hishaab_sync_secret_v1"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val TAG_BITS = 128
    }
}

/** The device registration the worker needs. Set only by `configure()` (R-M023-1). */
class DeviceSecrets(private val store: SecretStore) {
    val deviceToken: String? get() = store.get(DEVICE_TOKEN)
    val deviceId: String? get() = store.get(DEVICE_ID)
    val apiBase: String? get() = store.get(API_BASE)

    fun isConfigured(): Boolean = deviceToken != null && apiBase != null

    fun configure(apiBase: String, deviceToken: String, deviceId: String) {
        // Saved before anything uses them (H-11 spirit): a crash mid-way leaves the old or the new values.
        store.put(API_BASE, apiBase)
        store.put(DEVICE_ID, deviceId)
        store.put(DEVICE_TOKEN, deviceToken)
    }

    /** After "Remove this phone" or a 401 (SPEC §4.7 `clearDevice`). */
    fun clearDevice() = store.remove(DEVICE_TOKEN, DEVICE_ID)

    companion object {
        private const val DEVICE_TOKEN = "device_token"
        private const val DEVICE_ID = "device_id"
        private const val API_BASE = "api_base"
    }
}
