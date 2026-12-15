package com.camhub

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import org.json.JSONObject

data class CameraCredentials(
    val username: String,
    val password: String
)

class CameraCredentialStore(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences(
        PREFERENCES_NAME,
        Context.MODE_PRIVATE
    )

    fun load(deviceEndpoint: String): CameraCredentials? {
        val encoded = preferences.getString(storageKey(deviceEndpoint), null) ?: return null
        val encrypted = Base64.decode(encoded, Base64.NO_WRAP)
        require(encrypted.size > IV_LENGTH) { "Saved camera login data is damaged." }

        val iv = encrypted.copyOfRange(0, IV_LENGTH)
        val ciphertext = encrypted.copyOfRange(IV_LENGTH, encrypted.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(TAG_LENGTH_BITS, iv))
        val json = JSONObject(String(cipher.doFinal(ciphertext), Charsets.UTF_8))
        return CameraCredentials(
            username = json.getString("username"),
            password = json.getString("password")
        )
    }

    fun save(deviceEndpoint: String, username: String, password: String) {
        require(username.isNotBlank()) { "A username is required to save this camera login." }
        val plaintext = JSONObject()
            .put("username", username)
            .put("password", password)
            .toString()
            .toByteArray(Charsets.UTF_8)

        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val encrypted = cipher.iv + cipher.doFinal(plaintext)
        val saved = preferences.edit()
            .putString(storageKey(deviceEndpoint), Base64.encodeToString(encrypted, Base64.NO_WRAP))
            .commit()
        check(saved) { "Could not save the encrypted camera login." }
    }

    fun forget(deviceEndpoint: String) {
        val removed = preferences.edit().remove(storageKey(deviceEndpoint)).commit()
        check(removed) { "Could not remove the saved camera login." }
    }

    fun hasSavedLogin(deviceEndpoint: String): Boolean =
        preferences.contains(storageKey(deviceEndpoint))

    private fun storageKey(deviceEndpoint: String): String {
        val hash = MessageDigest.getInstance("SHA-256")
            .digest(deviceEndpoint.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        return "camera_$hash"
    }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEY_STORE).apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEY_STORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build()
        )
        return generator.generateKey()
    }

    private companion object {
        const val PREFERENCES_NAME = "cam_hub_camera_credentials"
        const val ANDROID_KEY_STORE = "AndroidKeyStore"
        const val KEY_ALIAS = "cam_hub_camera_credentials_v1"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_LENGTH = 12
        const val TAG_LENGTH_BITS = 128
    }
}
