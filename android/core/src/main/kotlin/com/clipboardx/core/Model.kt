package com.clipboardx.core

/** Primary clipboard payload category (mirrors `clipboardx_model::ClipKind`). */
enum class ClipKind(val key: String) {
    Text("text"),
    RichText("rich_text"),
    Image("image"),
    Files("files");

    companion object {
        fun parse(raw: String?): ClipKind? = entries.firstOrNull { it.key == raw }
    }
}

/** Smart-detected content subtype (mirrors `clipboardx_model::SmartSubtype`). */
enum class SmartSubtype(val key: String) {
    Plain("plain"),
    Color("color"),
    Url("url"),
    Json("json"),
    Code("code"),
    Timestamp("timestamp"),
    Base64("base64"),
    Jwt("jwt");

    /** Short badge label shown in the list row icon tile, same as the desktop. */
    fun badge(kind: ClipKind): String = when (kind) {
        ClipKind.Image -> "IMG"
        ClipKind.Files -> "DIR"
        ClipKind.RichText -> "RTF"
        ClipKind.Text -> when (this) {
            Plain -> "TXT"
            Color -> "CLR"
            Url -> "URL"
            Json -> "{}"
            Code -> "</>"
            Timestamp -> "TS"
            Base64 -> "B64"
            Jwt -> "JWT"
        }
    }

    companion object {
        fun parse(raw: String?): SmartSubtype = entries.firstOrNull { it.key == raw } ?: Plain
    }
}

/** Top filter strip tabs (mirrors `clipboardx_model::FilterTab`). */
enum class FilterTab(val key: String, val i18nKey: String) {
    All("all", "filter.all"),
    Accounts("accounts", "filter.accounts"),
    Text("text", "filter.text"),
    Image("image", "filter.image"),
    Code("code", "filter.code"),
    Color("color", "filter.color"),
    Files("files", "filter.files"),
    Favorites("favorites", "filter.favorites");

    /** Storage key of the tab a pin belongs to (desktop `pin_scope_key`). */
    val pinScope: String get() = key

    companion object {
        /** Same order as the desktop dual-pane strip. */
        val ALL_FULL = listOf(All, Favorites, Accounts, Text, Image, Code, Color, Files)
    }
}

/** Reordering step inside the pin-to-top list. */
enum class PinMove { Up, Down, Top }

/**
 * Lightweight history row used by search, ranking and retention.
 * Field names follow the desktop `ClipSummary`.
 */
data class ClipSummary(
    val id: Long,
    val contentHash: String,
    val kind: ClipKind,
    val subtype: SmartSubtype,
    val detectedLang: String? = null,
    val previewText: String,
    val alias: String = "",
    val ocrText: String = "",
    val thumbRef: String? = null,
    val sourceAppName: String? = null,
    val isFavorite: Boolean = false,
    /** Pin position within [pinScope]; null when not pinned. */
    val pinOrder: Long? = null,
    val pinScope: String? = null,
    val groupId: Long? = null,
    val useCount: Int = 1,
    val byteSize: Long = 0,
    val metaJson: String = "{}",
    val createdAtMs: Long = 0,
    val updatedAtMs: Long = 0,
    val matchSnippet: String? = null,
) {
    val isPinned: Boolean get() = pinOrder != null

    /** Pin order when the item is pinned inside [tab]'s scope, else null. */
    fun pinOrderIn(tab: FilterTab): Long? = if (pinOrder != null && pinScope == tab.pinScope) pinOrder else null
}

/** Candidate row for full-text, pinyin, regex and fuzzy ranking (desktop `SearchCandidate`). */
data class SearchCandidate(
    val summary: ClipSummary,
    val searchText: String,
    val pinyinIndex: String,
)

/** Whether [item] belongs in [tab] (desktop `matches_filter_tab`). */
fun matchesFilterTab(item: ClipSummary, tab: FilterTab): Boolean = when (tab) {
    FilterTab.All, FilterTab.Accounts -> true
    FilterTab.Text -> item.kind == ClipKind.Text || item.kind == ClipKind.RichText
    FilterTab.Image -> item.kind == ClipKind.Image
    FilterTab.Code -> item.subtype == SmartSubtype.Code || item.subtype == SmartSubtype.Json || item.subtype == SmartSubtype.Jwt
    FilterTab.Color -> item.subtype == SmartSubtype.Color
    FilterTab.Files -> item.kind == ClipKind.Files
    FilterTab.Favorites -> item.isFavorite
}

/** Retention and size bounds (desktop `RetentionPolicy`). */
data class RetentionPolicy(
    val maxDays: Int = 30,
    val maxItems: Int = 2000,
    val maxItemBytes: Long = 20L * 1024 * 1024,
)

/** Vault unlock policy (desktop `VaultUnlockPolicy`). */
enum class VaultUnlockPolicy(val key: String) {
    TrustedDeviceNoPrompt("trusted_device_no_prompt"),
    PromptWithTimeout("prompt_with_timeout"),
    OncePerSession("once_per_session");

    companion object {
        fun parse(raw: String?): VaultUnlockPolicy = entries.firstOrNull { it.key == raw } ?: PromptWithTimeout
    }
}
