package com.clipboardx.sync.vault

import android.os.SystemClock
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.clipboardx.core.CbxVaultEntry
import com.clipboardx.core.FieldCrypto
import com.clipboardx.core.PinyinIndex
import com.clipboardx.core.VaultUnlockPolicy
import com.clipboardx.sync.Prefs
import com.clipboardx.sync.data.VaultDao
import com.clipboardx.sync.data.VaultEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/** Decrypted vault entry (desktop `VaultEntry`, plus a URL / package used for autofill matching). */
data class VaultItem(
    val id: Long,
    val title: String,
    val username: String,
    val password: String,
    val url: String,
    val note: String,
    val autoSubmit: Boolean,
    val updatedAt: Long,
) {
    val pinyinIndex: String get() = PinyinIndex.build(title)
}

/**
 * Account vault. Each field is sealed with AES-256-GCM under a non-exportable Android Keystore
 * key; the key needs no user authentication so the autofill service can decrypt in the
 * background, and the app gates access with [isUnlocked] + BiometricPrompt per the desktop
 * unlock policies (trusted device / prompt with timeout / once per session).
 */
class VaultRepository(private val dao: VaultDao, private val prefs: Prefs, keyProvider: (() -> SecretKey)? = null) {
    private val crypto = FieldCrypto(keyProvider ?: ::keystoreKey)

    /** elapsedRealtime of the last successful unlock; null when locked. */
    @Volatile
    private var unlockedAt: Long? = null

    private val _unlocked = MutableStateFlow(false)
    val unlockedState: StateFlow<Boolean> = _unlocked

    fun isUnlocked(): Boolean {
        val ok = when (prefs.vaultUnlockPolicy) {
            VaultUnlockPolicy.TrustedDeviceNoPrompt -> true
            VaultUnlockPolicy.OncePerSession -> unlockedAt != null
            VaultUnlockPolicy.PromptWithTimeout -> unlockedAt?.let {
                SystemClock.elapsedRealtime() - it < prefs.vaultTimeoutMinutes * 60_000L
            } ?: false
        }
        if (_unlocked.value != ok) _unlocked.value = ok
        return ok
    }

    fun markUnlocked() {
        unlockedAt = SystemClock.elapsedRealtime()
        _unlocked.value = true
    }

    fun lock() {
        unlockedAt = null
        _unlocked.value = prefs.vaultUnlockPolicy == VaultUnlockPolicy.TrustedDeviceNoPrompt
    }

    val entries: Flow<List<VaultItem>> = dao.observeAll().map { list -> list.mapNotNull { decrypt(it) } }

    suspend fun all(): List<VaultItem> = dao.all().mapNotNull { decrypt(it) }
    suspend fun get(id: Long): VaultItem? = dao.get(id)?.let { decrypt(it) }

    private fun decrypt(e: VaultEntity): VaultItem? = runCatching {
        VaultItem(
            id = e.id,
            title = crypto.decrypt(e.titleEnc, "title"),
            username = crypto.decrypt(e.usernameEnc, "username"),
            password = crypto.decrypt(e.passwordEnc, "password"),
            url = crypto.decrypt(e.urlEnc, "url"),
            note = crypto.decrypt(e.noteEnc, "note"),
            autoSubmit = e.autoSubmit,
            updatedAt = e.updatedAt,
        )
    }.getOrNull()

    private fun encrypt(item: VaultItem, now: Long) = VaultEntity(
        id = item.id,
        titleEnc = crypto.encrypt(item.title.trim(), "title"),
        usernameEnc = crypto.encrypt(item.username, "username"),
        passwordEnc = crypto.encrypt(item.password, "password"),
        urlEnc = crypto.encrypt(item.url.trim(), "url"),
        noteEnc = crypto.encrypt(item.note, "note"),
        autoSubmit = item.autoSubmit,
        updatedAt = now,
    )

    suspend fun save(item: VaultItem): Long {
        val now = System.currentTimeMillis()
        return if (item.id == 0L) dao.insert(encrypt(item, now)) else {
            dao.update(encrypt(item, now)); item.id
        }
    }

    suspend fun delete(id: Long) = dao.delete(id)

    /** Search by title / username / URL / pinyin of the title (desktop `list_entries(query)`). */
    fun filter(items: List<VaultItem>, query: String): List<VaultItem> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return items
        return items.filter {
            it.title.lowercase().contains(q) || it.username.lowercase().contains(q) ||
                it.url.lowercase().contains(q) || it.pinyinIndex.contains(q)
        }
    }

    fun toCbx(items: List<VaultItem>) = items.map {
        CbxVaultEntry(it.id, it.title, it.username, it.password, it.note, it.autoSubmit, it.pinyinIndex, it.updatedAt, it.url)
    }

    /** Imports archive entries, skipping exact (title, username) duplicates like the desktop. */
    suspend fun importEntries(entries: List<CbxVaultEntry>): Int {
        val existing = all()
        var n = 0
        for (e in entries) {
            if (existing.any { it.title == e.title && it.username == e.username }) continue
            save(VaultItem(0, e.title, e.username, e.password, e.url, e.note, e.autoSubmit, e.updatedAtMs))
            n++
        }
        return n
    }

    companion object {
        private const val KEY_ALIAS = "clipboardx_vault_v1"

        fun keystoreKey(): SecretKey {
            val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            (ks.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
            val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            gen.init(
                KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build(),
            )
            return gen.generateKey()
        }
    }
}
