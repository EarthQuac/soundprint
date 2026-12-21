#!/usr/bin/env bash
set -euo pipefail
[[ "${GITHUB_EVENT_NAME:-}" = workflow_dispatch && "${GITHUB_REF:-}" = refs/heads/main ]] || exit 1
: "${UPLOAD_KEYSTORE_BASE64:?}" "${UPLOAD_STORE_PASSWORD:?}" "${UPLOAD_KEY_PASSWORD:?}" "${UPLOAD_ALIAS:?}"
: "${APP_CERT_BASE64:?}" "${APP_SHA256:?}" "${UPLOAD_SHA256:?}" "${RUNNER_TEMP:?}"
umask 077
tmp="$(mktemp -d "$RUNNER_TEMP/bundle.XXXXXXXX")"
trap 'rm -rf -- "$tmp"' EXIT
printf '%s' "$UPLOAD_KEYSTORE_BASE64" | base64 --decode > "$tmp/upload.jks"
printf '%s' "$APP_CERT_BASE64" | base64 --decode > "$tmp/play.der"
unset UPLOAD_KEYSTORE_BASE64 APP_CERT_BASE64
bundle=app/build/outputs/bundle/release/app-release.aab
jarsigner -keystore "$tmp/upload.jks" -storepass:env UPLOAD_STORE_PASSWORD -keypass:env UPLOAD_KEY_PASSWORD \
    -signedjar "$tmp/release.aab" "$bundle" "$UPLOAD_ALIAS"
java scripts/ci/verify_bundle.java "$tmp/release.aab" "$tmp/play.der" "$APP_SHA256" "$UPLOAD_SHA256"
mv "$tmp/release.aab" "$bundle"
