package com.clipboardx.core

/**
 * The bridge between the ClipboardX app and ClipboardX 输入法 (cai-jun-wei/ClipboardX-IME), pure logic.
 *
 * The keyboard never talks to the network for sync: it hands local copies to this app over a
 * ContentProvider protected by a signature permission, and reads recent history back. Keep the
 * names here in step with `ClipboardXContract.kt` in the keyboard repository.
 */
object ImeBridgeContract {
    const val IME_PACKAGE = "com.cai.clipboardx.ime"
    const val PERMISSION = "com.clipboardx.permission.IME_BRIDGE"
    const val PROTOCOL = 1
    const val PATH_RECENT = "recent"
    const val PARAM_LIMIT = "limit"
    const val DEFAULT_LIMIT = 100
    const val MAX_LIMIT = 200
    const val MAX_TEXT_BYTES = 64 * 1024

    const val METHOD_HELLO = "hello"
    const val METHOD_PUSH_LOCAL = "push_local"

    const val EXTRA_PROTOCOL = "protocol"
    const val EXTRA_TIMESTAMP = "timestamp"
    const val EXTRA_RESULT = "result"
    const val EXTRA_PAIRED = "paired"
    const val EXTRA_DEVICE_NAME = "device_name"
    const val EXTRA_APP_VERSION = "app_version"
    const val EXTRA_CLIENT_VERSION = "client_version"

    const val RESULT_OK = "ok"
    const val RESULT_SENT = "sent"
    const val RESULT_SAVED = "saved"
    const val RESULT_DUPLICATE = "duplicate"
    const val RESULT_SKIPPED = "skipped"
    const val RESULT_NOT_DEFAULT_IME = "not_default_ime"
    const val RESULT_ERROR = "error"

    const val COL_ID = "_id"
    const val COL_TEXT = "text"
    const val COL_HASH = "content_hash"
    const val COL_SOURCE = "source_device"
    const val COL_TIMESTAMP = "timestamp"
    const val COL_REMOTE = "is_remote"
    val COLUMNS = arrayOf(COL_ID, COL_TEXT, COL_HASH, COL_SOURCE, COL_TIMESTAMP, COL_REMOTE)

    /** Stored in `source_app_id` of history rows received from another device (Room has no remote flag). */
    const val REMOTE_SOURCE_PREFIX = "clipboardx:remote:"
    /** Stored in `source_app_id` of rows the keyboard handed over. */
    const val IME_SOURCE_ID = "clipboardx:ime"

    fun clampLimit(raw: String?): Int = (raw?.toIntOrNull() ?: DEFAULT_LIMIT).coerceIn(1, MAX_LIMIT)

    fun bridgeable(text: String?): Boolean =
        !text.isNullOrBlank() && text.toByteArray(Charsets.UTF_8).size <= MAX_TEXT_BYTES

    /**
     * Whether [callingPackage] is the user's current input method. [defaultImeSetting] is
     * `Settings.Secure.DEFAULT_INPUT_METHOD`, a component like `pkg/.Service` or `pkg/com.x.Service`.
     */
    fun isDefaultIme(defaultImeSetting: String?, callingPackage: String?): Boolean {
        if (defaultImeSetting.isNullOrBlank() || callingPackage.isNullOrBlank()) return false
        return defaultImeSetting.substringBefore('/') == callingPackage
    }

    fun isRemoteSource(sourceAppId: String?): Boolean = sourceAppId?.startsWith(REMOTE_SOURCE_PREFIX) == true
}

enum class ImePushDecision { SEND, SAVE_ONLY, DUPLICATE }

/**
 * What to do with a clip the keyboard reports as copied on this phone.
 *  - [ImePushDecision.DUPLICATE]: it is what this app last wrote or captured ([lastFingerprint]), or it
 *    arrived from another device within [windowMs] (an echo: the item was committed or copied back).
 *  - [ImePushDecision.SAVE_ONLY]: a real new copy, but not paired or auto-send is off.
 *  - [ImePushDecision.SEND]: save it and upload it like any other local copy.
 */
fun decideImePush(
    fingerprint: String,
    lastFingerprint: String,
    remoteReceivedAt: Long?,
    now: Long,
    paired: Boolean,
    autoSend: Boolean,
    windowMs: Long = 10 * 60_000L,
): ImePushDecision = when {
    fingerprint == lastFingerprint -> ImePushDecision.DUPLICATE
    remoteReceivedAt != null && now - remoteReceivedAt in 0 until windowMs -> ImePushDecision.DUPLICATE
    !paired || !autoSend -> ImePushDecision.SAVE_ONLY
    else -> ImePushDecision.SEND
}

/** Bounded map of fingerprint → when it arrived from another device. */
class RecentRemote(private val capacity: Int = 256) {
    private val map = object : LinkedHashMap<String, Long>(64, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?) = size > capacity
    }
    @Synchronized fun note(fingerprint: String, at: Long) { map[fingerprint] = at }
    @Synchronized fun receivedAt(fingerprint: String): Long? = map[fingerprint]
}

/** Whether the keyboard counts as connected: it said hello within [freshMs]. */
fun imeBridgeConnected(lastSeen: Long, now: Long, freshMs: Long = 24 * 60 * 60_000L): Boolean =
    lastSeen > 0 && now - lastSeen in 0 until freshMs
