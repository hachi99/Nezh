#!/usr/bin/env bash
# Checks for Nezh's release workflow (.github/workflows/release.yml). Run from the repository root.
# Each subcommand stops the release with a clear message when its check fails.
#
#   check-version TAG     TAG is a stable vMAJOR.MINOR.PATCH, equal to nezh.versionName in
#                         gradle.properties, and nezh.versionCode is a valid Android versionCode.
#   check-previous DIR    Downloads the APK of the latest published release (if there is one) into
#                         DIR, checks its checksum and signature, records its versionCode and signing
#                         certificate there, and requires nezh.versionCode to be greater.
#   check-apk APK DIR     APK is signed with the release certificate (RELEASE_CERTIFICATE_SHA256),
#                         is com.nezhlabs.nezh with the configured versionName and versionCode, is
#                         signed with the same certificate as the latest published release (DIR
#                         from check-previous), and that certificate is not a debug one.
#
# Needs aapt2 and apksigner (Android build-tools under ANDROID_HOME, or the folder in BUILD_TOOLS),
# and for check-previous the GitHub CLI with GH_TOKEN and GITHUB_REPOSITORY.
set -euo pipefail

readonly PACKAGE=com.nezhlabs.nezh
readonly MAX_VERSION_CODE=2100000000 # the largest versionCode Google Play accepts
# SHA-256 of Nezh's release signing certificate (public: it is inside every signed APK). Every
# release must carry exactly this certificate, the first one included.
readonly RELEASE_CERTIFICATE_SHA256=091f57dd6cacf087c4a0e1ca9954c8404611c5c3e0fa91a1c446716552107014

fail() {
  echo "::error::$*" >&2
  exit 1
}

# The value of a key in gradle.properties, which must set it exactly once.
property() {
  local values
  values=$(sed -n "s/^${1//./\\.}=//p" gradle.properties | tr -d '\r')
  [ -n "$values" ] && [ "$(wc -l <<<"$values")" -eq 1 ] || fail "gradle.properties must set $1 exactly once"
  printf '%s' "$values"
}

# A positive integer Android accepts as versionCode (also keeps arbitrary text out of arithmetic).
valid_version_code() {
  [[ $1 =~ ^[1-9][0-9]{0,9}$ ]] && (($1 <= MAX_VERSION_CODE))
}

version_code() {
  local code
  code=$(property nezh.versionCode)
  valid_version_code "$code" || fail "nezh.versionCode=$code is not a positive integer up to $MAX_VERSION_CODE"
  printf '%s' "$code"
}

build_tools() {
  if [ -n "${BUILD_TOOLS:-}" ]; then
    printf '%s' "$BUILD_TOOLS"
    return
  fi
  local sdk=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}} version
  [ -n "$sdk" ] || fail "ANDROID_HOME is not set"
  version=$(ls -1 "$sdk/build-tools" | sort -V | tail -n 1)
  [ -n "$version" ] || fail "No Android build-tools in $sdk"
  printf '%s' "$sdk/build-tools/$version"
}

# APK_PACKAGE, APK_VERSION_CODE and APK_VERSION_NAME from the APK's manifest.
read_manifest() {
  local line
  line=$("$(build_tools)/aapt2" dump badging "$1" | sed -n '1p') || fail "$1: not a readable APK"
  [[ $line == "package: "* ]] || fail "$1: not a readable APK"
  APK_PACKAGE=$(sed -n "s/.* name='\([^']*\)'.*/\1/p" <<<"$line")
  APK_VERSION_CODE=$(sed -n "s/.* versionCode='\([^']*\)'.*/\1/p" <<<"$line")
  APK_VERSION_NAME=$(sed -n "s/.* versionName='\([^']*\)'.*/\1/p" <<<"$line")
  [ "$APK_PACKAGE" = "$PACKAGE" ] || fail "$1: package $APK_PACKAGE, expected $PACKAGE"
}

# The certificate lines of `apksigner verify --print-certs`, in the formats Nezh knows:
#   Build Tools 36.x:   "Signer #1 certificate SHA-256 digest: <hex>"
#   Build Tools 37.0.0: "V2 Signer: certificate SHA-256 digest: <hex>" (labelled by scheme)
readonly SIGNER_LINE='^(Signer #[0-9]+|V[0-9]+(\.[0-9]+)? Signer:) certificate'

# The distinct values of FIELD ("SHA-256 digest", "DN") in apksigner's OUTPUT, one per line; fails
# if any line with that field is in another format (never guess what an unknown line means).
signer_values() { # signer_values OUTPUT FIELD
  local all known
  all=$(grep -c "certificate $2: " <<<"$1" || true)
  known=$(grep -cE "$SIGNER_LINE $2: " <<<"$1" || true)
  [ "$all" -eq "$known" ] || return 1
  grep -E "$SIGNER_LINE $2: " <<<"$1" | sed "s/^.* certificate $2: //" | sort -u
}

# Verifies the APK signature (every scheme the APK's minSdk needs) and sets SIGNER_DIGEST and
# SIGNER_DN. Requires apksigner to report exactly one signer and, in its certificate lines (which
# may repeat one certificate per scheme), exactly one certificate: one well-formed SHA-256 digest
# and one DN. Anything missing, unknown or ambiguous fails.
verify_signature() {
  local tools out digests dns revision
  tools=$(build_tools)
  # For diagnosis only: never a reason to stop.
  revision=$(sed -n 's/^Pkg.Revision=//p' "$tools/source.properties" 2>/dev/null | tr -d '\r' || true)
  echo "Build Tools ${revision:-unknown}, apksigner $("$tools/apksigner" --version 2>/dev/null | tr -d '\r' || true)"
  out=$("$tools/apksigner" verify --verbose --print-certs "$1" 2>&1) || fail "$1: the APK signature does not verify"
  out=$(tr -d '\r' <<<"$out")
  [ "$(grep -c '^Number of signers: ' <<<"$out" || true)" -eq 1 ] && grep -qx 'Number of signers: 1' <<<"$out" ||
    fail "$1: expected exactly one signer"
  digests=$(signer_values "$out" 'SHA-256 digest') && [[ $digests =~ ^[0-9a-f]{64}$ ]] ||
    fail "$1: expected exactly one signing certificate"
  dns=$(signer_values "$out" 'DN') && [ -n "$dns" ] && [ "$(wc -l <<<"$dns")" -eq 1 ] ||
    fail "$1: expected exactly one certificate DN"
  SIGNER_DIGEST=$digests
  SIGNER_DN=$dns
}

check_version() {
  local tag=$1 name code
  [[ $tag =~ ^v(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)$ ]] ||
    fail "Tag '$tag' is not a stable version tag vMAJOR.MINOR.PATCH (for example v1.0.0)"
  name=$(property nezh.versionName)
  [ "${tag#v}" = "$name" ] || fail "Tag $tag does not match nezh.versionName=$name in gradle.properties"
  code=$(version_code)
  echo "Version $name (versionCode $code)"
}

check_previous() {
  local dir=$1 code tag apks sums
  code=$(version_code)
  mkdir -p "$dir"
  # The latest published release: never a draft or a prerelease. 404 means there is none yet.
  if ! tag=$(gh api "repos/$GITHUB_REPOSITORY/releases/latest" --jq .tag_name 2>"$dir/error"); then
    grep -q 'HTTP 404' "$dir/error" || fail "Could not query the latest release: $(cat "$dir/error")"
    : >"$dir/none"
    echo "No published release yet: this is the first one (versionCode $code)."
    return
  fi
  gh release download "$tag" --repo "$GITHUB_REPOSITORY" --dir "$dir" --pattern '*.apk' --pattern '*.apk.sha256' ||
    fail "The latest published release $tag has no APK to compare with"
  apks=("$dir"/*.apk)
  sums=("$dir"/*.apk.sha256)
  [ ${#apks[@]} -eq 1 ] && [ -f "${apks[0]}" ] && [ ${#sums[@]} -eq 1 ] && [ "${sums[0]}" = "${apks[0]}.sha256" ] ||
    fail "The latest published release $tag must have exactly one APK and its .sha256 file"
  (cd "$dir" && sha256sum --check --strict "$(basename "${sums[0]}")") ||
    fail "The APK of the latest published release $tag does not match its checksum"
  verify_signature "${apks[0]}"
  read_manifest "${apks[0]}"
  valid_version_code "$APK_VERSION_CODE" || fail "Release $tag: unreadable versionCode '$APK_VERSION_CODE'"
  printf '%s\n' "$APK_VERSION_CODE" >"$dir/version-code"
  printf '%s\n' "$SIGNER_DIGEST" >"$dir/signer"
  ((code > APK_VERSION_CODE)) ||
    fail "nezh.versionCode=$code must be greater than $APK_VERSION_CODE, the versionCode of the latest published release $tag"
  echo "versionCode $code is greater than $APK_VERSION_CODE ($tag)."
}

check_apk() {
  local apk=$1 dir=$2 name code
  name=$(property nezh.versionName)
  code=$(version_code)
  verify_signature "$apk"
  read_manifest "$apk"
  [ "$APK_VERSION_NAME" = "$name" ] || fail "$apk: versionName $APK_VERSION_NAME, expected $name"
  [ "$APK_VERSION_CODE" = "$code" ] || fail "$apk: versionCode $APK_VERSION_CODE, expected $code"
  [ "$SIGNER_DIGEST" = "$RELEASE_CERTIFICATE_SHA256" ] ||
    fail "$apk is not signed with Nezh's release certificate (SHA-256 $SIGNER_DIGEST, expected $RELEASE_CERTIFICATE_SHA256)"
  if [ -f "$dir/none" ]; then
    echo "First release: no earlier certificate to compare with."
  else
    [ -f "$dir/signer" ] || fail "No record of the latest release's certificate in $dir"
    [ "$SIGNER_DIGEST" = "$(tr -d '\r' <"$dir/signer")" ] ||
      fail "$apk is signed with a different certificate than the latest published release"
  fi
  [[ $SIGNER_DN != *"CN=Android Debug"* ]] || fail "$apk is signed with a debug certificate"
  echo "Signed $PACKAGE $name (versionCode $code), certificate SHA-256 $SIGNER_DIGEST"
}

case "${1:-}" in
check-version) check_version "${2-}" ;;
check-previous) check_previous "$2" ;;
check-apk) check_apk "$2" "$3" ;;
*) fail "Usage: $0 check-version TAG | check-previous DIR | check-apk APK DIR" ;;
esac
