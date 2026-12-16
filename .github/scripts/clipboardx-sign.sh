#!/usr/bin/env bash
# Shared signing for the ClipboardX app (com.clipboardx.sync) and ClipboardX-IME (com.cai.clipboardx.ime).
# The two apps talk over a signature-level permission, so both must carry the same signing key.
#
# Usage: clipboardx-sign.sh <in.apk> <out.apk>
#
# Every APK is first signed with the shared key that ClipboardX has always used
# (android/keystore/clipboardx-debug.jks in cai-jun-wei/ClipboardX), so existing installs keep upgrading.
# When the repository secrets CX_SIGNING_KEY (base64 .jks), CX_KEY_STORE_PASSWORD, CX_ALIAS and
# CX_KEY_PASSWORD are set, the APK is additionally rotated (APK Signature Scheme v3 lineage) to that
# private key: Android 9+ then sees the private key as the current signer and still installs it over
# an old-key install without uninstalling. The old (public) key loses the "permission" and "rollback"
# capabilities, so an app signed only with it can no longer obtain the bridge permission.
# No key material is ever printed.
set -euo pipefail
IN="$1"; OUT="$2"
: "${OLD_KS:?OLD_KS must point to clipboardx-debug.jks}"
BT=$(ls -d "$ANDROID_HOME"/build-tools/* | sort -V | tail -1)
APKSIGNER="$BT/apksigner"
WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT

if [ -z "${CX_SIGNING_KEY:-}" ]; then
  echo "clipboardx-sign: no CX_SIGNING_KEY secret; signing with the shared ClipboardX key only."
  "$APKSIGNER" sign --ks "$OLD_KS" --ks-pass pass:android --ks-key-alias androiddebugkey --key-pass pass:android \
    --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true --v4-signing-enabled false \
    --out "$OUT" "$IN"
else
  echo "clipboardx-sign: rotating to the private signing key (v3 lineage)."
  printf '%s' "$CX_SIGNING_KEY" | base64 -d > "$WORK/new.jks"
  "$APKSIGNER" rotate --out "$WORK/lineage" \
    --old-signer --ks "$OLD_KS" --ks-pass pass:android --ks-key-alias androiddebugkey --key-pass pass:android \
      --set-permission false --set-rollback false \
    --new-signer --ks "$WORK/new.jks" --ks-pass env:CX_KEY_STORE_PASSWORD --ks-key-alias "$CX_ALIAS" --key-pass env:CX_KEY_PASSWORD
  "$APKSIGNER" sign --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true --v4-signing-enabled false \
    --rotation-min-sdk-version 28 \
    --ks "$OLD_KS" --ks-pass pass:android --ks-key-alias androiddebugkey --key-pass pass:android \
    --next-signer --ks "$WORK/new.jks" --ks-pass env:CX_KEY_STORE_PASSWORD --ks-key-alias "$CX_ALIAS" --key-pass env:CX_KEY_PASSWORD \
    --lineage "$WORK/lineage" --out "$OUT" "$IN"
fi
# Certificates are public; print their digests so both repos' releases can be compared.
"$APKSIGNER" verify --min-sdk-version 26 -v --print-certs "$OUT" | grep -E "Verified using|certificate SHA-256 digest|Number of signers" || true
