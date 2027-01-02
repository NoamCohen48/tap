package io.github.noamcohen48.tap.companion.model.chatgpt

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal class AccountVault(context: Context) {
    private val file = AtomicFile(File(context.noBackupFilesDir, "chatgpt-session"))
    private val keystore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    fun read(): JSONObject? {
        if (!file.baseFile.exists() && !File(file.baseFile.path + ".bak").exists()) return null
        val encrypted = file.readFully()
        require(encrypted.size in 29..131_072) { "The saved sign-in is invalid." }
        val key = keystore.getKey(KEY_ALIAS, null) as? SecretKey ?: error("The saved sign-in is unavailable.")
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, encrypted, 0, 12))
        return JSONObject(cipher.doFinal(encrypted, 12, encrypted.size - 12).decodeToString())
    }

    fun write(value: JSONObject) {
        val key = (keystore.getKey(KEY_ALIAS, null) as? SecretKey) ?: KeyGenerator
            .getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
                init(KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build())
            }.generateKey()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key) }
        check(cipher.iv.size == 12)
        val stream = file.startWrite()
        try {
            stream.write(cipher.iv)
            stream.write(cipher.doFinal(value.toString().encodeToByteArray()))
            file.finishWrite(stream)
        } catch (failure: Exception) {
            file.failWrite(stream)
            throw failure
        }
    }

    private companion object {
        const val KEY_ALIAS = "tap-chatgpt-vault-v1"
    }
}

internal fun ByteArray.base64Url(): String = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(this)
