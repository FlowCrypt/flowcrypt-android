#!/usr/bin/env bash

#
# © 2016-present FlowCrypt a.s. Limitations apply. Contact human@flowcrypt.com
# Contributors: denbond7
#

set -euo pipefail

# -----------------------------
# Android SDK location defaults
# -----------------------------
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Android/Sdk}"
export ANDROID_SDK_ROOT="${ANDROID_SDK_ROOT:-$ANDROID_HOME}"
INSTALL_EMULATOR="${INSTALL_EMULATOR:-1}"
INSTALL_KVM_DEPS="${INSTALL_KVM_DEPS:-1}"
RUN_KVM_CHECK="${RUN_KVM_CHECK:-1}"
ANDROID_PLATFORM="${ANDROID_PLATFORM:-android-36}"
ANDROID_SYSTEM_IMAGE="${ANDROID_SYSTEM_IMAGE:-system-images;android-36;google_apis;x86_64}"
ANDROID_BUILD_TOOLS="${ANDROID_BUILD_TOOLS:-}"

SLIM_MARKER="$ANDROID_HOME/.ci-sdk-slim-ready"
FULL_MARKER="$ANDROID_HOME/.ci-sdk-full-ready"
SDKMANAGER="$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager"
PLATFORM_DIR="$ANDROID_HOME/platforms/$ANDROID_PLATFORM"
BUILD_TOOLS_DIR="$ANDROID_HOME/build-tools/$ANDROID_BUILD_TOOLS"
SYSTEM_IMAGE_DIR="$ANDROID_HOME/${ANDROID_SYSTEM_IMAGE//;//}"

sdk_files_present() {
  local file
  for file in "$@"; do
    [[ -f "$file" && -s "$file" ]] || return 1
  done
}

sdk_executables_present() {
  sdk_files_present "$@" || return 1
  local file
  for file in "$@"; do
    [[ -x "$file" ]] || return 1
  done
}

platform_ready() {
  sdk_files_present "$PLATFORM_DIR"/{android.jar,build.prop,framework.aidl,source.properties}
}

build_tools_ready() {
  sdk_executables_present "$BUILD_TOOLS_DIR"/{aapt,aapt2,aidl,apksigner,dexdump,split-select,zipalign} &&
    sdk_files_present "$BUILD_TOOLS_DIR"/{core-lambda-stubs.jar,lib/apksigner.jar,source.properties}
}

system_image_ready() {
  sdk_files_present "$SYSTEM_IMAGE_DIR"/{source.properties,system.img,ramdisk.img}
}

verify_sdk_components() {
  sdk_executables_present "$SDKMANAGER" || { echo "ERROR: Missing sdkmanager at $SDKMANAGER" >&2; return 1; }
  platform_ready || { echo "ERROR: Incomplete Android platform $ANDROID_PLATFORM" >&2; return 1; }
  sdk_executables_present "$ANDROID_HOME/platform-tools/adb" || { echo "ERROR: Missing platform-tools (adb)" >&2; return 1; }
  if [[ -n "$ANDROID_BUILD_TOOLS" ]] && ! build_tools_ready; then
    echo "ERROR: Incomplete build-tools $ANDROID_BUILD_TOOLS" >&2
    return 1
  fi
  if [[ "$INSTALL_EMULATOR" != "0" ]]; then
    sdk_executables_present "$ANDROID_HOME/emulator/emulator" ||
      { echo "ERROR: Missing Android emulator binary" >&2; return 1; }
    system_image_ready || { echo "ERROR: Incomplete system image $ANDROID_SYSTEM_IMAGE" >&2; return 1; }
  fi
}

if [[ "${1:-}" == "--verify-for-cache" ]]; then
  if [[ "$INSTALL_EMULATOR" == "0" ]]; then
    [[ -f "$SLIM_MARKER" ]]
  else
    [[ -f "$FULL_MARKER" ]]
  fi
  verify_sdk_components
  exit
fi

set -x
# Restored markers describe a previous run. Only publish after this run completes.
rm -f "$SLIM_MARKER" "$FULL_MARKER"

ANDROID_USER_DIR="${ANDROID_USER_HOME:-$HOME/.android}"
if [[ ! -d "$ANDROID_USER_DIR" ]]; then
  mkdir -p "$ANDROID_USER_DIR"
  touch "$ANDROID_USER_DIR/repositories.cfg"
fi

if [[ "$INSTALL_EMULATOR" == "0" ]]; then
  INSTALL_KVM_DEPS=0
  RUN_KVM_CHECK=0
fi

# -----------------------------
# Pin cmdline-tools archive here
# -----------------------------
SDK_ARCHIVE="${SDK_ARCHIVE:-commandlinetools-linux-17093898_latest.zip}"

# ------------------------------------------------------------
# Check that SDK_ARCHIVE is the latest Android cmdline-tools
# Logic:
#  1) If check fails (network / parsing) -> skip with a warning
#  2) If check succeeds and version is outdated -> error + exit
# The version comes from the SDK repository metadata, which sdkmanager also uses.
# The Android Studio download page no longer shows version numbers in its links.
# ------------------------------------------------------------
check_cmdline_tools_latest_or_fail() {
  local REPOSITORY_URL="https://dl.google.com/android/repository/repository2-3.xml"

  [[ -n "${SDK_ARCHIVE:-}" ]] || return 0
  [[ "$SDK_ARCHIVE" =~ ^commandlinetools-linux-([0-9]+)_latest\.zip$ ]] || return 0
  local CURRENT_VER="${BASH_REMATCH[1]}"

  # If required tools are missing -> skip (do NOT fail CI)
  command -v curl >/dev/null 2>&1 || return 0
  command -v grep >/dev/null 2>&1 || return 0
  command -v sed  >/dev/null 2>&1 || return 0
  command -v sort >/dev/null 2>&1 || return 0
  command -v tail >/dev/null 2>&1 || return 0

  # Disable xtrace only for the fetch/parse section (avoid dumping XML)
  local xtrace_was_on=0
  case "$-" in *x*) xtrace_was_on=1; set +x ;; esac

  local XML
  if ! XML="$(curl -fsSL --connect-timeout 3 --max-time 15 "$REPOSITORY_URL" 2>/dev/null)"; then
    [[ "$xtrace_was_on" -eq 1 ]] && set -x
    echo "WARNING: Can't download $REPOSITORY_URL, skipping the cmdline-tools version check."
    return 0
  fi

  # "|| true": no match must skip the check, not stop the script (set -e, pipefail)
  local LATEST_VER
  LATEST_VER="$(
    printf '%s' "$XML" \
      | sed -n '/<remotePackage path="cmdline-tools;latest">/,/<\/remotePackage>/p' \
      | { grep -oE 'commandlinetools-linux-[0-9]+_latest\.zip' || true; } \
      | sed -E 's/.*-([0-9]+)_latest\.zip/\1/' \
      | sort -n \
      | tail -n 1
  )"

  [[ "$xtrace_was_on" -eq 1 ]] && set -x
  if [[ -z "$LATEST_VER" ]]; then
    echo "WARNING: Can't find the latest cmdline-tools version in $REPOSITORY_URL, skipping the check."
    return 0
  fi

  if (( CURRENT_VER < LATEST_VER )); then
    echo "ERROR: Outdated Android SDK Command-line Tools detected."
    echo "ERROR: Current pinned version: $CURRENT_VER ($SDK_ARCHIVE)"
    echo "ERROR: Latest available version: $LATEST_VER (commandlinetools-linux-${LATEST_VER}_latest.zip)"
    echo "ERROR: Reason: The official Android SDK repository metadata was updated; older pinned cmdline-tools may break or warn."
    echo "ERROR: Fix: Update SDK_ARCHIVE to the latest version and re-run CI."
    exit 1
  fi
}

# Run the check early
check_cmdline_tools_latest_or_fail

# -----------------------------
# KVM deps (as in your script)
# -----------------------------
if [[ "$INSTALL_KVM_DEPS" == "1" ]]; then
  if ! dpkg -s qemu-kvm >/dev/null 2>&1; then
    sudo apt-get update -qq
    sudo apt-get -qq install qemu-kvm libvirt-daemon-system libvirt-clients bridge-utils > /dev/null
  fi
fi
if [[ "$RUN_KVM_CHECK" == "1" ]]; then
  sudo kvm-ok
fi

# -----------------------------
# Install or repair Android SDK components
# -----------------------------
run_sdkmanager() {
  local max_attempts=3
  local attempt=1
  local input="${SDKMANAGER_INPUT:-$(printf 'y\n%.0s' {1..20})}"
  local quiet="${SDKMANAGER_QUIET:-0}"

  while (( attempt <= max_attempts )); do
    local status=0
    if [[ "$quiet" == "1" ]]; then
      "$SDKMANAGER" "$@" <<< "$input" > /dev/null || status=$?
    else
      # sed exits 0 even when all lines are filtered out, preserving sdkmanager's exit status under pipefail.
      "$SDKMANAGER" "$@" <<< "$input" | sed '/=/d' || status=$?
    fi
    if (( status == 0 )); then
      return 0
    fi
    if (( attempt == max_attempts )); then
      echo "ERROR: sdkmanager failed after $max_attempts attempts (exit $status): $*" >&2
      return "$status"
    fi
    echo "WARNING: sdkmanager attempt $attempt/$max_attempts failed (exit $status) for: $*. Retrying in 5s..." >&2
    sleep 5
    (( attempt++ ))
  done
}

install_cmdline_tools() {
  mkdir -p "$ANDROID_HOME"

  # download, unpack and remove sdk archive
  wget "https://dl.google.com/android/repository/$SDK_ARCHIVE"
  unzip -qq "$SDK_ARCHIVE" -d "$ANDROID_HOME"

  # Ensure cmdline-tools are under: $ANDROID_HOME/cmdline-tools/latest
  mkdir -p "$ANDROID_HOME/cmdline-tools/latest"

  # The zip typically extracts into "$ANDROID_HOME/cmdline-tools/"
  # Move extracted content into "latest" in a safe way
  if [[ -d "$ANDROID_HOME/cmdline-tools" ]]; then
    # Move everything except "latest" into latest/
    shopt -s dotglob nullglob
    for p in "$ANDROID_HOME/cmdline-tools"/*; do
      [[ "$(basename "$p")" == "latest" ]] && continue
      mv "$p" "$ANDROID_HOME/cmdline-tools/latest/"
    done
    shopt -u dotglob nullglob
  fi

  cd "${SEMAPHORE_GIT_DIR:-$PWD}"
  rm -f "$SDK_ARCHIVE"
}

licenses_accepted=0
accept_licenses_once() {
  if (( licenses_accepted == 0 )); then
    SDKMANAGER_INPUT="$(printf 'y\n%.0s' {1..100})" SDKMANAGER_QUIET=1 run_sdkmanager --licenses
    licenses_accepted=1
  fi
}

repair_sdk_package() {
  local package="$1"
  local sdk_root package_dir
  sdk_root="$(realpath -m -- "$ANDROID_HOME")"
  package_dir="$(realpath -m -- "$2")"
  if [[ "$package_dir" != "$sdk_root/"* ]]; then
    echo "ERROR: SDK package directory is outside the SDK: $package_dir" >&2
    return 1
  fi
  accept_licenses_once
  # sdkmanager treats surviving package metadata as an installed package.
  rm -f -- "$package_dir/package.xml" "$package_dir/source.properties"
  run_sdkmanager "$package"
}

if ! sdk_executables_present "$SDKMANAGER"; then
  echo "$ANDROID_HOME does not exist or lacks cmdline-tools, installing"
  install_cmdline_tools
fi

if ! platform_ready; then
  SDKMANAGER_QUIET=1 repair_sdk_package "platforms;$ANDROID_PLATFORM" "$PLATFORM_DIR"
fi

if ! sdk_executables_present "$ANDROID_HOME/platform-tools/adb"; then
  repair_sdk_package "platform-tools" "$ANDROID_HOME/platform-tools"
fi

if [[ -n "$ANDROID_BUILD_TOOLS" ]] && ! build_tools_ready; then
  repair_sdk_package "build-tools;$ANDROID_BUILD_TOOLS" "$BUILD_TOOLS_DIR"
fi

if [[ "$INSTALL_EMULATOR" != "0" ]]; then
  if ! sdk_executables_present "$ANDROID_HOME/emulator/emulator"; then
    repair_sdk_package "emulator" "$ANDROID_HOME/emulator"
  fi
  if ! system_image_ready; then
    SDKMANAGER_QUIET=1 repair_sdk_package "$ANDROID_SYSTEM_IMAGE" "$SYSTEM_IMAGE_DIR"
  fi
fi

verify_sdk_components
touch "$SLIM_MARKER"
if [[ "$INSTALL_EMULATOR" != "0" ]]; then
  touch "$FULL_MARKER"
fi

# Uncomment this for debug
# "$SDKMANAGER" --list
