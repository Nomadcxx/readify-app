package io.github.nomadcxx.readify.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.nomadcxx.readify.model.ProviderId
import java.io.File
import java.security.KeyStore
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Uses its own folder and Keystore key, so the app's saved keys are left alone. */
@RunWith(AndroidJUnit4::class)
class SecretStoreTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val store: SecretStore = KeystoreSecretStore(context, NAME)
    private val directory = File(context.noBackupFilesDir, NAME)
    private val keystore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private val speechify = ProviderId.SPEECHIFY
    private val openAi = ProviderId.OPENAI_COMPAT
    private val secret = "not-a-real-key-0123456789"

    @Before
    @After
    fun removeEverything() {
        directory.deleteRecursively()
        keystore.deleteEntry("readify.$NAME")
    }

    private fun file(id: ProviderId) = File(directory, id.name)

    @Test
    fun aKeyIsReadBackUntilItIsRemoved() = runBlocking {
        assertNull(store.get(speechify))
        store.put(speechify, secret)
        store.put(openAi, "other")

        assertEquals(secret, KeystoreSecretStore(context, NAME).get(speechify))
        assertEquals("other", store.get(openAi))

        store.remove(speechify)
        assertNull(store.get(speechify))
        assertEquals("other", store.get(openAi))
    }

    @Test
    fun theStoredFileDoesNotContainTheKey() = runBlocking {
        store.put(speechify, secret)
        val first = file(speechify).readBytes()
        store.put(speechify, secret)

        assertFalse(String(first, Charsets.ISO_8859_1).contains(secret))
        assertNotEquals("new IV each time", first.toList(), file(speechify).readBytes().toList())
        assertEquals(listOf(speechify.name), directory.list()!!.toList())
    }

    @Test
    fun theEncryptionKeyCannotBeExported() = runBlocking {
        store.put(speechify, secret)

        assertNull(keystore.getKey("readify.$NAME", null).encoded)
    }

    @Test
    fun aLostKeystoreKeyMeansEnteringTheKeyAgain() = runBlocking {
        store.put(speechify, secret)
        keystore.deleteEntry("readify.$NAME")

        assertNull(store.get(speechify))

        store.put(speechify, secret)
        assertEquals(secret, store.get(speechify))
    }

    @Test
    fun aChangedOrMovedFileGivesNothing() = runBlocking {
        store.put(speechify, secret)
        val saved = file(speechify).readBytes()

        file(openAi).writeBytes(saved)
        assertNull("another provider's file", store.get(openAi))

        file(speechify).writeBytes(saved.copyOf().also { it[it.lastIndex] = (it.last() + 1).toByte() })
        assertNull("tampered", store.get(speechify))

        file(speechify).writeBytes(saved.copyOf(5))
        assertNull("truncated", store.get(speechify))
    }

    @Test
    fun keysSavedAtTheSameTimeAreBothReadable() = runBlocking {
        listOf(async { store.put(speechify, "one") }, async { store.put(openAi, "two") }).awaitAll()

        assertEquals("one", store.get(speechify))
        assertEquals("two", store.get(openAi))
    }

    private companion object {
        const val NAME = "secrets-test"
    }
}
