package io.github.krunalsanghavi.myvan.core.sync

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** The optional sync passphrase, encrypted with a key that never leaves the Android Keystore (section B, STORAGE). */
class Passphrase(context: Context) {
    private val prefs = context.getSharedPreferences("myvan-sync", Context.MODE_PRIVATE)
    private val alias = "myvan-sync-passphrase"

    fun get(): String? = prefs.getString("pass", null)?.let { stored ->
        runCatching {
            val raw = Base64.getDecoder().decode(stored)
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, raw.copyOfRange(0, 12)))
            c.doFinal(raw, 12, raw.size - 12).decodeToString()
        }.getOrNull()
    }

    fun set(pass: String?) {
        if (pass.isNullOrEmpty()) { prefs.edit().remove("pass").apply(); return }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key())
        prefs.edit().putString("pass", Base64.getEncoder().encodeToString(c.iv + c.doFinal(pass.encodeToByteArray()))).apply()
    }

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(alias, null) as? SecretKey)?.let { return it }
        val g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        g.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return g.generateKey()
    }
}
