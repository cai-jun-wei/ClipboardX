# ClipboardX for Android

Since v0.4.0 the Android app is a full clipboard manager that follows the desktop app's feature set. Before that it only did sync. Download `clipboardx-android.apk` from [Releases](https://github.com/cai-jun-wei/ClipboardX/releases/latest). It needs Android 8.0 (API 26) or later.

The code lives in `android/`:

| Module | What it holds |
| :--- | :--- |
| `android/core` | Plain Kotlin/JVM library ported from `crates/clipboardx-core` and `clipboardx-model`. It holds the content inspector, pinyin index, search and fuzzy ranking, the retention rule, the `.cbx` archive format (Argon2id + XChaCha20-Poly1305), and the vault field crypto. It has no Android dependencies, so its unit tests run on the JVM. |
| `android/app` | The Android app: Room history database, vault (Android Keystore), Compose UI, capture entry points, floating bubble, Autofill service, sync client and updater. |

## Feature parity: desktop vs Android

| Desktop feature | Android | Notes |
| :--- | :--- | :--- |
| Clipboard history in a local DB | ✅ Implemented | Room (`clipboardx.db`), same columns as the desktop `clip_items`, SHA-256 dedup that bumps the existing row. Large text and images go to a content-addressed blob store (`files/blobs/`). |
| Clip kinds: Text, RichText, Image, Files | ✅ Implemented | Rich text stores `{"plain","html","rtf"}` like the desktop. Files are recorded by display name + content URI. Desktop file paths show as text (they cannot open on the phone). |
| Smart subtypes (Plain, Color, Url, Json, Code, Timestamp, Base64, Jwt) | ✅ Implemented | `Inspector.kt` is a line-by-line port of `inspector.rs`: same rule order, thresholds, CSS colour parsing (hex/rgb/hsl/oklch), language detection and Base64 heuristics. Tests compare it with the desktop's results on the shared fixtures. |
| Filter tabs: All, Favorites, Accounts, Text, Image, Code, Color, Files | ✅ Implemented | Same tabs and order as the desktop. |
| Favorites, per-tab pins + reorder, groups, aliases, delete | ✅ Implemented | Pins are scoped to the tab they were made in (desktop `pin_scope`). Move up / down / to top is in the long-press menu. Groups can be created, assigned, filtered and deleted. |
| Multi-select delete | ✅ Implemented | Long-press → Select, then tap to add rows. |
| Search: substring, pinyin full + initials, fuzzy, regex, `type:` / `app:` prefixes | ✅ Implemented | `Search.kt` ports `search.rs` and the SQL candidate pass: an all-tokens-hit rule over alias / text / pinyin / OCR / source app, the same score bonuses, a fuzzy-only threshold of `max(18 × chars, 32)`, a fuzzy fallback only when nothing matches directly, deep-match snippets, and highlight ranges. Pinyin comes from pinyin4j (toneless, `ü` → `v`). The fuzzy scorer reuses nucleo's constants but is a reimplementation, so the exact ranking of fuzzy-only hits can differ a little. |
| Smart previews | ✅ Implemented | Colour swatch with hex/rgb, URL open + clean copy + query parameters, pretty JSON, monospace code with its language, timestamp → local/UTC, JWT header/payload with expiry, Base64 decode, zoomable image viewer, HTML source for rich text. |
| Copy / copy plain | ✅ Implemented | Tap copies by default (set “tap opens details” to change it). Rich text copies as HTML + plain text. |
| Edit content | ✅ Implemented (save as new) | Text clips can be edited and saved as a new clip. |
| Account vault (title, username, password, notes) | ✅ Implemented | Adds a URL / package field for autofill matching. Every field is AES-256-GCM encrypted with a non-exportable Android Keystore key. |
| Vault unlock policy + timeout | ✅ Implemented | Trusted device (no prompt), prompt with N-minute timeout, or once per app session. BiometricPrompt accepts biometrics or the device PIN/pattern/password. A device with no screen lock opens directly and shows a warning. |
| Copy username / password | ✅ Implemented | Copied secrets carry `IS_SENSITIVE`, so keyboards hide them and ClipboardX does not record them. The clipboard clears after 45 s (configurable). |
| Autofill “User → Tab → Pass → Enter” | 🔁 Substituted | Android Autofill service (`VaultAutofillService`). It fills username + password into other apps and browsers, asks to unlock first when the vault is locked, and offers to save new logins. Android cannot inject key presses into other apps. |
| Restore clipboard after autofill | 🔁 Substituted | Autofill never touches the clipboard. For manual copies, the clipboard clears 45 s after a password copy. |
| Ignore confidential clips | ✅ Implemented | Skips clips flagged `android.content.extra.IS_SENSITIVE` (what password managers set). |
| App blacklist | ✅ Implemented | Package names; applies to the share target (referrer) and to accessibility background capture, which knows the app the copy happened in (`event.packageName`) and skips the clipboard read entirely for listed apps. Captures on open / tile / notification / bubble cannot know the source app. Defaults: Bitwarden, 1Password, KeePass2Android, KeePassDX, Enpass. |
| Retention (max days / max items / max item size; favorites, pins, groups exempt) | ✅ Implemented | Same selection rule as `prune_retention`. Runs after each capture and on start. “Prune now” and “Clear all but favorites/pins” are in Storage. |
| `.cbx` backup export / import | ✅ Implemented, byte-compatible | Same ZIP layout, manifest, serde JSON bundle, Argon2id (64 MiB, t=3, p=1) and XChaCha20-Poly1305 with the same AAD. Import merges by content hash, maps groups by name, keeps pins in order, and imports vault entries without (title, username) duplicates. Verified both ways by tests (see below). |
| Theme mode (system/light/dark) and theme ids | ✅ Implemented | One Dark, Catppuccin Mocha, Minimal Light, Catppuccin Latte. Tokens copied from `theme.rs` and mapped to Material 3 colour schemes. |
| Font scale | ✅ Implemented | Standard / Large / Larger / Huge (1.0 / 1.15 / 1.3 / 1.45). |
| Locale zh-CN / en-US | ✅ Implemented | Follows the system by default. Strings are ported from `locales/*.yml`. |
| Clipboard monitoring | ✅ Implemented (opt-in, accessibility) | Android 10+ blocks background clipboard reads. With the opt-in **background capture** accessibility service on, copies made in other apps are recorded automatically (see below). Without it, ClipboardX captures when the app gets focus, from the Quick Settings tile, the notification's “Capture clipboard” button, the share sheet, and when the floating bubble panel opens. On Android 8–9 the persistent service also records in the background. |
| Capsule / hotkey panel | 🔁 Substituted | Opt-in floating bubble (`SYSTEM_ALERT_WINDOW`). It is draggable, snaps to the screen edge, and opens a compact history panel over other apps; tapping a clip copies it. |
| Pause monitoring hotkey | 🔁 Substituted | Turn off “Capture clipboard on open”. |
| Multi-device sync | ✅ Implemented | Same relay protocol as v0.3.6 (text + images, pair code, WebSocket + ping). Received clips land in history with the sender's device name as the source. Clips sent while the phone was offline are caught up on reconnect. Not proxy-aware. |
| Updater | ✅ Implemented | Settings → About checks `cai-jun-wei/ClipboardX` latest release, downloads `clipboardx-android.apk`, verifies it against `SHA256SUMS.txt` and opens the system installer. |
| Settings tabs | ✅ Implemented | General, Appearance, Vault & Privacy, Storage & Backup, Sync, About & Updates. |
| OCR | ❌ Omitted | Excluded by request. |
| Input method / keyboard | ❌ Omitted | Excluded by request. |
| Global hotkeys, direct paste into the previous window, tray icon, window vibrancy, launch at startup, popup position | ❌ Not possible on Android | No equivalent OS capability. The tile, the notification and the bubble cover quick access. |

## Background capture (accessibility, v0.4.1)

`ClipCaptureAccessibilityService` is an opt-in accessibility service. It exists only to notice that the user copied something in another app, so the copy reaches history (and the relay when paired with auto-send on) without opening ClipboardX.

* **Events** (`res/xml/accessibility_capture.xml`): view clicked / long-clicked, text selection changed, notification state changed (toasts), announcements, and window state changed (to know the foreground app). `canRetrieveWindowContent="false"`: the service never reads the view tree or screen content.
* **Triggers** (`CopyEventMatcher` in `android/core`): a click on a view whose text or content description is a copy label (“复制”, “拷贝”, “复制链接”, “Copy”, “Copy link”, …, short “复制xx” / “copy xx” actions) or a short “已复制 / 复制成功 / Copied” toast, announcement or popup is a strong trigger. A text selection collapsing after being non-empty outside an editable field is a weak trigger. Password fields are ignored. Event text is only compared in memory and never stored or logged.
* **Debounce** (`CaptureDebouncer`): a burst (the click and its toast) collapses into one read 250 ms later, at most one read per 0.8 s for strong triggers and per 4 s for weak ones.
* **Reading** on Android 10+: (1) `ClipboardManager` directly (works on some ROMs and on Android 9 and older); (2) a 1×1 transparent focusable `TYPE_ACCESSIBILITY_OVERLAY` window (no `SYSTEM_ALERT_WINDOW` needed; `FLAG_NOT_TOUCHABLE | FLAG_ALT_FOCUSABLE_IM`, so it never takes touches or the keyboard), read in `onWindowFocusChanged` (or after a 400 ms timeout) and removed immediately; (3) strong triggers only: the invisible, animation-less, excluded-from-recents `ClipReadActivity`, which reads on focus and finishes.
* **Filtering** (`BackgroundCapture`): the source app is `event.packageName` (SystemUI / IME events fall back to the last foreground app); blacklisted apps are skipped before any read; reads equal to the last background capture or to the app's own last write (synced clips, copies from history; echo suppression via `last_fp`) are dropped (`CaptureDedup`); `IS_SENSITIVE` clips follow “Ignore sensitive clips”. Accepted reads go through `Capture.saveRead`, the same path as foreground capture: history (with the source app name and package), retention, and sending to paired devices when “auto-send” is on.
* **Known costs**: on Android 12+ the system may show its “ClipboardX pasted from your clipboard” notice on each read. Copy buttons without text or content description (some Compose / game UIs) are not recognised unless the app shows a “copied” toast.
* **Settings → General** shows the service state (running / enabled but not running / turned off by the system / off), opens system Accessibility settings, and explains what the permission is used for. MagicOS / EMUI often disable accessibility services when they kill the app; ClipboardX remembers that the service was on and shows a hint (also a toast on app open) when it disappears.
* **Keep running in background**: requests the battery-optimization exemption (`REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`) and opens Honor / Huawei app-launch management (`com.hihonor.systemmanager/…StartupNormalAppListActivity`, the Huawei equivalents, then 手机管家 itself, then the app details page; every attempt is wrapped because some builds guard these screens).

### Honor / Huawei setup

1. Settings → General → Background capture → **Open accessibility settings** → 已下载的服务 / Installed apps → **ClipboardX 后台捕获** → on.
2. Settings → General → Keep running in background → **Request exemption** (allow).
3. **Open app launch management** (手机管家 → 应用启动管理) → ClipboardX → turn off 自动管理, allow 自启动, 关联启动 and 后台活动.
4. Open Recents and swipe the ClipboardX card down to lock it.

## Signing and updating

* The APK is **debug-signed**. From v0.4.0 every build uses the same key, committed at `android/keystore/clipboardx-debug.jks`, so later versions install over v0.4.0.
* v0.3.x builds were signed with each CI runner's random debug key. Android refuses to update across different signatures, so **uninstall v0.3.x once before installing v0.4.0**. Only the sync settings are lost; v0.3.x had no history.
* Because the key is public, anyone can sign an APK that installs over ClipboardX. Only install APKs from this repository's Releases (the in-app updater checks SHA-256 against the release's `SHA256SUMS.txt`).

## ClipboardX keyboard bridge (v0.4.11)

[ClipboardX keyboard](https://github.com/cai-jun-wei/ClipboardX-IME) (`com.cai.clipboardx.ime`, a CyIME fork) is an optional companion. The default input method may read the clipboard in the background on Android 10+, so the keyboard hands every text copy to this app, which saves it and uploads it through the normal sync path. The keyboard never syncs over the network itself.

- IPC: `ImeBridgeProvider` (authority `com.clipboardx.sync.imebridge`), guarded by the signature permission `com.clipboardx.permission.IME_BRIDGE` and by a check that the caller is the current default input method (`Settings.Secure.DEFAULT_INPUT_METHOD`).
- `call("hello")` → protocol, paired, device name, app version. `call("push_local", text)` → `sent` / `saved` / `duplicate` / `skipped` / `not_default_ime`. `query(content://com.clipboardx.sync.imebridge/recent?limit=100)` → `_id, text, content_hash, source_device, timestamp, is_remote`, newest first, text up to 64 KiB. The URI is notified when remote items arrive.
- Echo guard: a text received from another device in the last 10 minutes, or equal to the app's last clipboard fingerprint, is answered `duplicate` and not re-sent. The keyboard applies the same rule on its side.
- Remote rows carry `source_app_id = clipboardx:remote:<device id>`; rows from the keyboard carry `clipboardx:ime`.
- Signing: both APKs are signed by `.github/scripts/clipboardx-sign.sh` (identical in both repositories). Without the `CX_SIGNING_KEY`, `CX_KEY_STORE_PASSWORD`, `CX_ALIAS`, `CX_KEY_PASSWORD` secrets the shared repository key is used; with them, APKs are rotated (v3 lineage, Android 9+) to the private key, so updates still install over existing installs and the public key loses the permission capability.

## Permissions

| Permission | Why | When it is asked |
| :--- | :--- | :--- |
| Notifications | Persistent service notification with the capture button | First launch (Android 13+) |
| Display over other apps | Floating bubble | Only when you turn the bubble on |
| Autofill service | Fill vault credentials into other apps | Only when you pick ClipboardX under Settings → Vault & Privacy → Autofill service (system settings) |
| Biometrics / screen lock | Vault unlock | When the vault is opened under a prompt policy |
| Install unknown apps | In-app updater | Only when you tap “Download & install” |
| Accessibility service (“ClipboardX 后台捕获”) | Background capture of copies made in other apps | Only when you turn it on in system Accessibility settings (Settings → General → Background capture opens it). Off by default. |
| Ignore battery optimizations | Keep the sync service and background capture alive | Only when you tap “Request exemption” under Settings → General → Keep running in background |

## Tests

* `android/core` JVM tests (`./gradlew :core:test`) cover the inspector, search/pinyin/fuzzy/highlight, retention, `.cbx` round-trips, XChaCha20-Poly1305 / HChaCha20 test vectors, Argon2id reference values, AES-GCM field crypto and the password generator.
* Cross-implementation `.cbx` fixtures live in `android/core/src/test/resources/cbx/`:
  * `desktop-*.cbx` are written by the Rust code (`cargo test -p clipboardx-core --test android_cbx_interop -- --ignored`) and imported by the Kotlin tests.
  * `android-*.cbx` are written by the Kotlin code (`./gradlew :core:test -Pcbx.writeFixtures=true`) and imported by the Rust test `imports_archives_written_by_android`, which runs in the Windows CI job.
* `CopyDetectTest` (JVM) covers the copy-event matcher, the debouncer, capture dedup / echo suppression and source-app resolution for background capture.
* Instrumented tests (`connectedDebugAndroidTest`, run on an API 30 emulator in the *Sync E2E* workflow) cover Room history (ingest, dedup, search, pins, retention, images, `.cbx` round-trip and the desktop fixture), the Keystore-backed vault, the background-capture declaration (service, permission, event types, no window content) and the transparent activity's clipboard read, and the phone ↔ relay ↔ desktop sync end-to-end test. Enabling the accessibility service itself is not automated.
