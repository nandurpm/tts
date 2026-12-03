package studio.tamil.voice.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import dagger.hilt.android.qualifiers.ApplicationContext
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class VoiceKeys @Inject constructor(@ApplicationContext context: Context) {
    private val prefs = context.getSharedPreferences("voice_credentials", Context.MODE_PRIVATE)
    private val alias = "tamil_voice_credentials"

    fun revision(provider: String) = prefs.getString("$provider.revision", "").orEmpty()

    @Synchronized
    fun save(provider: String, value: String) {
        val edit = prefs.edit()
        if (value.isBlank()) {
            edit.remove(provider).remove("$provider.revision")
        } else {
            require(value.length <= 2048 && value.all { it in '!'..'~' })
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key(create = true))
            cipher.updateAAD(provider.toByteArray())
            val encoded = cipher.iv + cipher.doFinal(value.toByteArray())
            edit.putString(provider, Base64.encodeToString(encoded, Base64.NO_WRAP))
            edit.putString("$provider.revision", UUID.randomUUID().toString())
        }
        check(edit.commit())
    }

    @Synchronized
    fun read(provider: String, expectedRevision: String): String {
        check(expectedRevision.isNotEmpty() && expectedRevision == revision(provider)) { "provider_key" }
        try {
            val encoded = Base64.decode(prefs.getString(provider, "").orEmpty(), Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(create = false), GCMParameterSpec(128, encoded, 0, 12))
            cipher.updateAAD(provider.toByteArray())
            return cipher.doFinal(encoded, 12, encoded.size - 12).toString(Charsets.UTF_8)
        } catch (_: Exception) {
            error("provider_key")
        }
    }

    private fun key(create: Boolean): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        check(create) { "provider_key" }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder(
                    alias,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                ).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build()
            )
            generateKey()
        }
    }
}
