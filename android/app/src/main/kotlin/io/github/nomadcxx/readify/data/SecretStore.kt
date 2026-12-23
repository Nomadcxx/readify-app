package io.github.nomadcxx.readify.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import io.github.nomadcxx.readify.model.ProviderId
import java.io.File
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.InvalidKeyException
import java.security.KeyStore
import java.security.ProviderException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

interface SecretStore {
    suspend fun put(id: ProviderId, key: String)

    /** Null if there is no key, or it can no longer be read and must be entered again. */
    suspend fun get(id: ProviderId): String?

    suspend fun remove(id: ProviderId)
}

/** One file per provider: a random IV, then the API key encrypted by a key that cannot leave the phone. */
class KeystoreSecretStore(context: Context, name: String = "secrets") : SecretStore {
    private val directory = File(context.noBackupFilesDir, name)
    private val alias = "readify.$name"
    private val mutex = Mutex()

    override suspend fun put(id: ProviderId, key: String) = exclusively {
        val encrypted = try {
            encrypt(id, key, encryptionKey() ?: createEncryptionKey())
        } catch (_: InvalidKeyException) {
            // Android has disabled the old key for good, so nothing saved with it can be read either.
            keystore().deleteEntry(alias)
            encrypt(id, key, createEncryptionKey())
        }
        directory.mkdirs()
        val file = file(id)
        val out = file.startWrite()
        try {
            out.write(encrypted)
            file.finishWrite(out)
        } catch (e: IOException) {
            file.failWrite(out)
            throw e
        }
    }

    override suspend fun get(id: ProviderId): String? = exclusively {
        try {
            encryptionKey()?.let { decrypt(id, file(id).readFully(), it) }
        } catch (_: IOException) {
            null
        } catch (_: GeneralSecurityException) {
            null
        } catch (_: ProviderException) {
            null
        }
    }

    override suspend fun remove(id: ProviderId) = exclusively { file(id).delete() }

    private suspend fun <T> exclusively(block: () -> T): T =
        withContext(Dispatchers.IO) { mutex.withLock { block() } }

    private fun file(id: ProviderId) = AtomicFile(File(directory, id.name))

    /** The provider is authenticated too, so one provider's key is never sent to another. */
    private fun encrypt(id: ProviderId, text: String, key: SecretKey): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        cipher.updateAAD(id.name.toByteArray())
        return cipher.iv + cipher.doFinal(text.toByteArray())
    }

    private fun decrypt(id: ProviderId, saved: ByteArray, key: SecretKey): String? {
        if (saved.size <= IV_BYTES) return null
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, saved, 0, IV_BYTES))
        cipher.updateAAD(id.name.toByteArray())
        return String(cipher.doFinal(saved, IV_BYTES, saved.size - IV_BYTES))
    }

    private fun keystore() = KeyStore.getInstance(KEYSTORE).apply { load(null) }

    private fun encryptionKey(): SecretKey? = keystore().getKey(alias, null) as SecretKey?

    private fun createEncryptionKey(): SecretKey =
        KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE).run {
            init(
                KeyGenParameterSpec.Builder(
                    alias,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                )
                    .setKeySize(256)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build(),
            )
            generateKey()
        }

    private companion object {
        const val KEYSTORE = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
    }
}
