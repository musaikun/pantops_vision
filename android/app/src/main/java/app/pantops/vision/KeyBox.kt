package app.pantops.vision

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import androidx.core.content.edit
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** AI の鍵の置き場所。端末の外へ持ち出せない鍵で暗号にして、アプリの中にだけ残す */
class KeyBox(context: Context) {
    private val prefs = context.getSharedPreferences("ai", Context.MODE_PRIVATE)

    fun load(): String? = try {
        prefs.getString("key", null)?.split(":")?.map { Base64.decode(it, Base64.NO_WRAP) }?.let { (iv, body) ->
            String(cipher(Cipher.DECRYPT_MODE, GCMParameterSpec(128, iv)).doFinal(body))
        }
    } catch (e: Exception) {
        Log.w("Vision", "鍵を読めない: ${e.javaClass.simpleName}")
        null
    }

    fun save(key: String?) {
        val text = key?.let { k -> cipher(Cipher.ENCRYPT_MODE, null).let { c -> listOf(c.iv, c.doFinal(k.toByteArray())) } }
            ?.joinToString(":") { Base64.encodeToString(it, Base64.NO_WRAP) }
        prefs.edit { if (text == null) remove("key") else putString("key", text) }
    }

    private fun cipher(mode: Int, spec: GCMParameterSpec?) = Cipher.getInstance("AES/GCM/NoPadding").apply { init(mode, secret(), spec) }

    private fun secret(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(NAME, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(NAME, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }

    private companion object { const val NAME = "ai" }
}
