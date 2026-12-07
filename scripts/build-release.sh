#!/usr/bin/env bash
set -euo pipefail
umask 077

repo_dir="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
config_file="${CSU_RELEASE_CONFIG:-$HOME/.config/csu-zhxg-checkin/release.env}"
if [[ ! -f "$config_file" ]]; then
  echo "Missing release signing config: $config_file" >&2
  exit 1
fi
# shellcheck source=/dev/null
source "$config_file"

: "${ANDROID_HOME:?Set ANDROID_HOME to your Android SDK directory}"
: "${CSU_RELEASE_KEYSTORE:?Set CSU_RELEASE_KEYSTORE}"
: "${CSU_RELEASE_KEY_ALIAS:?Set CSU_RELEASE_KEY_ALIAS}"
: "${CSU_RELEASE_STORE_PASSWORD:?Set CSU_RELEASE_STORE_PASSWORD}"
: "${CSU_RELEASE_LINEAGE:?Set CSU_RELEASE_LINEAGE}"
: "${CSU_DEBUG_KEYSTORE:?Set CSU_DEBUG_KEYSTORE}"
: "${CSU_DEBUG_STORE_PASSWORD:?Set CSU_DEBUG_STORE_PASSWORD}"
: "${CSU_DEBUG_KEY_PASSWORD:?Set CSU_DEBUG_KEY_PASSWORD}"

signer="$ANDROID_HOME/build-tools/37.0.0/apksigner"
unsigned_apk="$repo_dir/app/build/outputs/apk/release/app-release-unsigned.apk"
output_apk="$repo_dir/dist/csu-zhxg-checkin-v1.0.0.apk"

if [[ ! -f "$CSU_RELEASE_LINEAGE" ]]; then
  "$signer" rotate --out "$CSU_RELEASE_LINEAGE" \
    --old-signer --ks "$CSU_DEBUG_KEYSTORE" --ks-key-alias androiddebugkey \
    --ks-pass env:CSU_DEBUG_STORE_PASSWORD --key-pass env:CSU_DEBUG_KEY_PASSWORD \
    --new-signer --ks "$CSU_RELEASE_KEYSTORE" --ks-key-alias "$CSU_RELEASE_KEY_ALIAS" \
    --ks-pass env:CSU_RELEASE_STORE_PASSWORD
fi

cd "$repo_dir"
./gradlew testDebugUnitTest assembleRelease
mkdir -p dist
"$signer" sign --ks "$CSU_DEBUG_KEYSTORE" --ks-key-alias androiddebugkey \
  --ks-pass env:CSU_DEBUG_STORE_PASSWORD --key-pass env:CSU_DEBUG_KEY_PASSWORD \
  --next-signer --ks "$CSU_RELEASE_KEYSTORE" --ks-key-alias "$CSU_RELEASE_KEY_ALIAS" \
  --ks-pass env:CSU_RELEASE_STORE_PASSWORD \
  --lineage "$CSU_RELEASE_LINEAGE" --rotation-min-sdk-version 28 \
  --debuggable-apk-permitted false \
  --out "$output_apk" "$unsigned_apk"
"$signer" verify --verbose "$output_apk"
echo "Release APK: $output_apk"
