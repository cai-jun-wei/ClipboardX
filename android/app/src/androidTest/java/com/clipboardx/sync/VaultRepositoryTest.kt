package com.clipboardx.sync

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.clipboardx.core.VaultUnlockPolicy
import com.clipboardx.sync.data.ClipDatabase
import com.clipboardx.sync.vault.VaultItem
import com.clipboardx.sync.vault.VaultRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Vault fields are sealed with the real Android Keystore key and never stored in plaintext. */
@RunWith(AndroidJUnit4::class)
class VaultRepositoryTest {
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun encryptsWithKeystoreAndDecryptsBack() = runBlocking {
        App.init(ctx)
        val db = ClipDatabase.inMemory(ctx)
        val vault = VaultRepository(db.vault(), App.prefs)
        val id = vault.save(VaultItem(0, "GitHub", "octo@example.com", "S3cret!Pass", "github.com", "note", false, 0))
        val raw = db.vault().get(id)!!
        for (field in listOf(raw.titleEnc, raw.usernameEnc, raw.passwordEnc, raw.urlEnc, raw.noteEnc)) {
            assertTrue(field.startsWith("v1:"))
        }
        assertFalse(raw.passwordEnc.contains("S3cret"))
        val back = vault.get(id)!!
        assertEquals("S3cret!Pass", back.password)
        assertEquals("octo@example.com", back.username)
        assertEquals(listOf(id), vault.filter(vault.all(), "git").map { it.id })
        db.close()
    }

    @Test
    fun unlockPolicies() {
        App.init(ctx)
        val prefs = App.prefs
        val old = prefs.vaultUnlockPolicy
        val db = ClipDatabase.inMemory(ctx)
        val vault = VaultRepository(db.vault(), prefs)
        prefs.vaultUnlockPolicy = VaultUnlockPolicy.PromptWithTimeout
        assertFalse(vault.isUnlocked())
        vault.markUnlocked()
        assertTrue(vault.isUnlocked())
        vault.lock()
        assertFalse(vault.isUnlocked())
        prefs.vaultUnlockPolicy = VaultUnlockPolicy.TrustedDeviceNoPrompt
        assertTrue(vault.isUnlocked())
        prefs.vaultUnlockPolicy = old
        db.close()
    }
}
