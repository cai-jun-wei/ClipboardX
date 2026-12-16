use serde::{Deserialize, Serialize};

use crate::{ClipKind, ThemeId, ThemeMode};

/// Supported UI locales.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
pub enum Locale {
    #[default]
    #[serde(rename = "zh-CN")]
    ZhCn,
    #[serde(rename = "en-US")]
    EnUs,
}

impl Locale {
    pub const fn code(self) -> &'static str {
        match self {
            Self::ZhCn => "zh-CN",
            Self::EnUs => "en-US",
        }
    }
}

/// Global hotkey activation mode (Toggle / Hold-to-Peek / Smart Hybrid).
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "snake_case")]
pub enum HotkeyTriggerMode {
    /// Press < 260ms toggles persistent visibility; hold >= 260ms hides on key release.
    #[default]
    SmartHybrid,
    /// Stays visible only while holding the hotkey modifier, hides immediately on release.
    HoldToPeek,
    /// Press once to show, press again (or Esc) to hide.
    Toggle,
}

/// Default action when pressing Enter on a selected item.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "snake_case")]
pub enum PasteActionMode {
    #[default]
    AutoPaste,
    CopyOnly,
}

/// Behavior when the floating panel loses focus to another desktop window.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "snake_case")]
pub enum WindowBlurBehavior {
    /// Collapse into the compact right-edge floating mini capsule (38x58) on blur.
    #[default]
    DockRightCapsule,
    /// Hide completely to the system tray whenever focus is lost.
    AutoHide,
}

/// Gesture that expands the docked `38x58` mini-capsule into the full floating panel.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "snake_case")]
pub enum CapsuleExpandTrigger {
    /// Automatically expands when hovering the pointer over the mini-capsule (`default`).
    #[default]
    Hover,
    /// Plays a subtle liquid-glass spring highlight on hover and expands only on left-click.
    Click,
}

/// Unlock policy for the separate encrypted account vault.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "snake_case")]
pub enum VaultUnlockPolicy {
    /// Store the vault DEK in the OS keyring for passwordless local access.
    TrustedDeviceNoPrompt,
    /// Require master password or OS biometrics, cached for `vault_timeout_minutes`.
    #[default]
    PromptWithTimeout,
    /// Prompt once per application session.
    OncePerSession,
}

/// Release channel for background auto-update checks.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "snake_case")]
pub enum UpdateChannel {
    #[default]
    Stable,
    Beta,
}

/// Borderless settings window navigation sections (SSOT).
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Default)]
pub enum SettingsTab {
    #[default]
    General,
    Appearance,
    VaultPrivacy,
    StorageBackup,
    OcrPlugins,
    Sync,
    AboutUpdates,
}

impl SettingsTab {
    pub const ALL: &'static [Self] = &[
        Self::General,
        Self::Appearance,
        Self::VaultPrivacy,
        Self::StorageBackup,
        Self::OcrPlugins,
        Self::Sync,
        Self::AboutUpdates,
    ];

    pub const fn i18n_key(self) -> &'static str {
        match self {
            Self::General => "settings.nav.general",
            Self::Appearance => "settings.nav.appearance",
            Self::VaultPrivacy => "settings.nav.vault_privacy",
            Self::StorageBackup => "settings.nav.storage_backup",
            Self::OcrPlugins => "settings.nav.ocr_plugins",
            Self::Sync => "settings.nav.sync",
            Self::AboutUpdates => "settings.nav.about_updates",
        }
    }
}

/// Global UI text scale applied to every font size and line height.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "snake_case")]
pub enum UiFontScale {
    #[default]
    Standard,
    Large,
    ExtraLarge,
    Huge,
}

impl UiFontScale {
    pub const ALL: &'static [Self] = &[Self::Standard, Self::Large, Self::ExtraLarge, Self::Huge];

    /// Multiplier applied to the base pixel sizes defined in the UI code.
    pub const fn factor(self) -> f32 {
        match self {
            Self::Standard => 1.0,
            Self::Large => 1.15,
            Self::ExtraLarge => 1.3,
            Self::Huge => 1.45,
        }
    }

    pub const fn i18n_key(self) -> &'static str {
        match self {
            Self::Standard => "settings.appearance.font_scale_standard",
            Self::Large => "settings.appearance.font_scale_large",
            Self::ExtraLarge => "settings.appearance.font_scale_extra_large",
            Self::Huge => "settings.appearance.font_scale_huge",
        }
    }
}

/// Where the floating panel appears when it is summoned by the hotkey or tray.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "snake_case")]
pub enum PopupPosition {
    /// Keeps the original behaviour: centered, or expanded from the docked capsule.
    #[default]
    Default,
    /// Opens next to the mouse pointer.
    FollowMouse,
    /// Opens next to the text caret of the focused app, falling back to the mouse pointer.
    FollowCaret,
}

impl PopupPosition {
    pub const ALL: &'static [Self] = &[Self::Default, Self::FollowMouse, Self::FollowCaret];

    pub const fn i18n_key(self) -> &'static str {
        match self {
            Self::Default => "settings.general.popup_position_default",
            Self::FollowMouse => "settings.general.popup_position_mouse",
            Self::FollowCaret => "settings.general.popup_position_caret",
        }
    }

    pub const fn follows_pointer(self) -> bool {
        !matches!(self, Self::Default)
    }
}

/// Current on-disk config schema revision. Bump when a stored value needs a one-time rewrite.
pub const CONFIG_REVISION: u32 = 2;

/// Retention and size bounds for clipboard history pruning.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(default)]
pub struct RetentionPolicy {
    pub max_days: u32,
    pub max_items: u32,
    pub max_item_bytes: u64,
}

impl Default for RetentionPolicy {
    fn default() -> Self {
        Self {
            max_days: 30,
            max_items: 2000,
            max_item_bytes: 20 * 1024 * 1024, // 20 MB
        }
    }
}

fn default_true() -> bool {
    true
}

/// Persistent application configuration schema (SSOT).
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(default)]
pub struct AppConfig {
    pub locale: Locale,
    pub toggle_hotkey: String,
    pub compact_hotkey: String,
    pub pause_hotkey: String,
    pub hotkey_trigger_mode: HotkeyTriggerMode,
    pub hold_threshold_ms: u64,
    pub paste_mode: PasteActionMode,
    #[serde(default)]
    pub blur_behavior: WindowBlurBehavior,
    #[serde(default)]
    pub capsule_expand_trigger: CapsuleExpandTrigger,
    #[serde(default = "default_true")]
    pub auto_edge_snap: bool,
    pub launch_at_startup: bool,
    pub remember_compact_mode: bool,
    pub is_compact_mode: bool,
    pub smooth_collapse_animation: bool,
    pub theme_mode: ThemeMode,
    pub dark_theme: ThemeId,
    pub light_theme: ThemeId,
    pub window_vibrancy: bool,
    #[serde(default)]
    pub font_scale: UiFontScale,
    #[serde(default)]
    pub popup_position: PopupPosition,
    /// Panel height the user last resized to, in logical pixels; `None` uses the default.
    #[serde(default)]
    pub panel_height: Option<u32>,
    /// Two-column panel width the user last resized to, in logical pixels.
    #[serde(default)]
    pub panel_dual_width: Option<u32>,
    /// Compact (single-column) panel width the user last resized to, in logical pixels.
    #[serde(default)]
    pub panel_slim_width: Option<u32>,
    /// OCR text box height under an image preview the user dragged to, in logical pixels;
    /// `None` uses `LayoutSpec::OCR_PANE_DEFAULT_HEIGHT`.
    #[serde(default)]
    pub ocr_pane_height: Option<u32>,
    pub vault_unlock_policy: VaultUnlockPolicy,
    pub vault_timeout_minutes: u32,
    pub ignore_confidential_clipboard: bool,
    pub restore_clipboard_after_autofill: bool,
    pub app_blacklist: Vec<String>,
    pub retention: RetentionPolicy,
    pub auto_ocr_native: bool,
    pub active_ocr_plugin: Option<String>,
    pub background_auto_update: bool,
    pub update_channel: UpdateChannel,
    #[serde(default)]
    pub ignored_update_version: Option<String>,
    /// Opt-in multi-device sync through a self-hosted relay; disabled by default.
    #[serde(default)]
    pub sync: SyncSettings,
    /// Schema revision of the stored file; `0` for files written before revisions existed.
    #[serde(default)]
    pub config_revision: u32,
}

/// Multi-device clipboard sync linked by a shared pairing code (no account, no login).
///
/// Sync is the only feature that sends clipboard content off the machine, so it stays off
/// until the user enables it and points it at their own relay.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(default)]
pub struct SyncSettings {
    pub enabled: bool,
    /// Relay base URL, e.g. `https://clipboardx-sync.<name>.workers.dev`.
    pub server_url: String,
    /// Shared pairing code; every device using the same code shares one history.
    pub pair_code: String,
    /// Random per-install id used to skip echoes of this device's own uploads.
    pub device_id: String,
    pub device_name: String,
    /// Write text received from other devices straight into the system clipboard.
    pub auto_write_clipboard: bool,
    /// Write images received from other devices (phone screenshots) straight into the
    /// system clipboard. Images follow this switch instead of `auto_write_clipboard`.
    pub auto_copy_remote_images: bool,
    /// Upload copied images as well as text.
    pub send_images: bool,
}

impl Default for SyncSettings {
    fn default() -> Self {
        Self {
            enabled: false,
            server_url: String::new(),
            pair_code: String::new(),
            device_id: String::new(),
            device_name: String::new(),
            auto_write_clipboard: true,
            auto_copy_remote_images: true,
            send_images: true,
        }
    }
}

impl SyncSettings {
    /// Whether enough is configured to open a connection.
    pub fn is_ready(&self) -> bool {
        self.enabled
            && !self.server_url.trim().is_empty()
            && is_valid_pair_code(&normalize_pair_code(&self.pair_code))
    }

    /// Whether an item received from another device goes straight into the system clipboard.
    pub fn writes_remote_to_clipboard(&self, kind: ClipKind) -> bool {
        match kind {
            ClipKind::Image => self.auto_copy_remote_images,
            ClipKind::Text | ClipKind::RichText | ClipKind::Files => self.auto_write_clipboard,
        }
    }
}

/// Uppercases a user-typed pairing code and strips spaces and dashes.
pub fn normalize_pair_code(raw: &str) -> String {
    raw.chars()
        .filter(|c| !c.is_whitespace() && *c != '-')
        .flat_map(char::to_uppercase)
        .collect()
}

/// Pairing codes are 6 to 16 characters from `A-Z` and `2-9`, matching the relay's check.
pub fn is_valid_pair_code(code: &str) -> bool {
    (6..=16).contains(&code.len())
        && code
            .chars()
            .all(|c| c.is_ascii_uppercase() || ('2'..='9').contains(&c))
}

impl AppConfig {
    /// Applies one-time value rewrites for configs saved by older builds.
    /// Returns `true` when anything changed and the file should be saved again.
    pub fn migrate(&mut self) -> bool {
        if self.config_revision >= CONFIG_REVISION {
            return false;
        }
        if self.config_revision < 2 {
            // Revision 2: background update checks became opt-in.
            self.background_auto_update = false;
        }
        self.config_revision = CONFIG_REVISION;
        true
    }
}

impl Default for AppConfig {
    fn default() -> Self {
        let toggle_hotkey = if cfg!(target_os = "macos") {
            "Cmd+Shift+V".to_owned()
        } else {
            "Alt+V".to_owned()
        };

        Self {
            locale: Locale::ZhCn,
            toggle_hotkey,
            compact_hotkey: "Ctrl+\\".to_owned(),
            pause_hotkey: "Ctrl+Alt+P".to_owned(),
            hotkey_trigger_mode: HotkeyTriggerMode::SmartHybrid,
            hold_threshold_ms: 260,
            paste_mode: PasteActionMode::AutoPaste,
            blur_behavior: WindowBlurBehavior::DockRightCapsule,
            capsule_expand_trigger: CapsuleExpandTrigger::Hover,
            auto_edge_snap: true,
            launch_at_startup: false,
            remember_compact_mode: true,
            is_compact_mode: false,
            smooth_collapse_animation: true,
            theme_mode: ThemeMode::System,
            dark_theme: ThemeId::ZedOneDark,
            light_theme: ThemeId::MinimalLight,
            window_vibrancy: false,
            font_scale: UiFontScale::Standard,
            popup_position: PopupPosition::Default,
            panel_height: None,
            panel_dual_width: None,
            panel_slim_width: None,
            ocr_pane_height: None,
            vault_unlock_policy: VaultUnlockPolicy::PromptWithTimeout,
            vault_timeout_minutes: 10,
            ignore_confidential_clipboard: true,
            restore_clipboard_after_autofill: true,
            app_blacklist: vec![
                "1Password".to_owned(),
                "Bitwarden".to_owned(),
                "KeePassXC".to_owned(),
                "Enpass".to_owned(),
                "Keychain Access".to_owned(),
            ],
            retention: RetentionPolicy::default(),
            auto_ocr_native: true,
            active_ocr_plugin: None,
            background_auto_update: false,
            update_channel: UpdateChannel::Stable,
            ignored_update_version: None,
            sync: SyncSettings::default(),
            config_revision: CONFIG_REVISION,
        }
    }
}

#[cfg(test)]
mod tests {

    #[test]
    fn pair_code_normalizes_and_validates() {
        assert_eq!(normalize_pair_code(" ab cd-23 45 "), "ABCD2345");
        assert!(is_valid_pair_code("ABCD2345"));
        assert!(!is_valid_pair_code("ABC"));
        assert!(!is_valid_pair_code("ABCD0001"));
        assert!(!is_valid_pair_code("abcd2345"));
    }

    #[test]
    fn sync_is_off_by_default_and_old_configs_parse() {
        let cfg = AppConfig::default();
        assert!(!cfg.sync.enabled);
        assert!(!cfg.sync.is_ready());
        let mut ready = SyncSettings {
            enabled: true,
            server_url: "https://relay.example".to_owned(),
            pair_code: "abcd-2345".to_owned(),
            ..SyncSettings::default()
        };
        assert!(ready.is_ready());
        ready.pair_code = "x".to_owned();
        assert!(!ready.is_ready());
        let defaults = SyncSettings::default();
        assert!(defaults.send_images && defaults.auto_write_clipboard);
        assert!(defaults.auto_copy_remote_images);
    }

    #[test]
    fn remote_images_follow_their_own_switch() {
        let mut s = SyncSettings {
            auto_write_clipboard: false,
            ..SyncSettings::default()
        };
        assert!(s.writes_remote_to_clipboard(ClipKind::Image));
        assert!(!s.writes_remote_to_clipboard(ClipKind::Text));
        s.auto_write_clipboard = true;
        s.auto_copy_remote_images = false;
        assert!(!s.writes_remote_to_clipboard(ClipKind::Image));
        assert!(s.writes_remote_to_clipboard(ClipKind::Text));
        assert!(s.writes_remote_to_clipboard(ClipKind::RichText));
    }
    use super::*;

    #[test]
    fn default_config_is_valid_and_safe() {
        let cfg = AppConfig::default();
        assert_eq!(cfg.retention.max_days, 30);
        assert_eq!(cfg.retention.max_items, 2000);
        assert!(cfg.ignore_confidential_clipboard);
        assert!(cfg.restore_clipboard_after_autofill);
        assert!(!cfg.window_vibrancy);
        assert_eq!(cfg.font_scale, UiFontScale::Standard);
        assert_eq!(cfg.popup_position, PopupPosition::Default);
        assert!(!cfg.background_auto_update);
        assert_eq!(cfg.config_revision, CONFIG_REVISION);
    }

    #[test]
    fn migrate_turns_off_auto_update_once_for_legacy_configs() {
        let mut legacy = AppConfig {
            background_auto_update: true,
            config_revision: 0,
            ..AppConfig::default()
        };
        assert!(legacy.migrate());
        assert!(!legacy.background_auto_update);
        assert_eq!(legacy.config_revision, CONFIG_REVISION);

        // A user who re-enables updates afterwards keeps that choice.
        legacy.background_auto_update = true;
        assert!(!legacy.migrate());
        assert!(legacy.background_auto_update);
    }

    #[test]
    fn popup_position_follows_pointer_only_when_not_default() {
        assert!(!PopupPosition::Default.follows_pointer());
        assert!(PopupPosition::FollowMouse.follows_pointer());
        assert!(PopupPosition::FollowCaret.follows_pointer());
    }

    #[test]
    fn font_scale_factors_are_monotonic() {
        let factors: Vec<f32> = UiFontScale::ALL.iter().map(|s| s.factor()).collect();
        assert!(factors.windows(2).all(|w| w[0] < w[1]));
        assert!((UiFontScale::Standard.factor() - 1.0).abs() < f32::EPSILON);
    }
}
