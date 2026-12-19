#!/usr/bin/env bash
# Installs what the Android build needs into $ANDROID_HOME (docs/NATIVE-APPS-SPEC.md 1.1, 1.2): the command-line
# tools if they are missing, platform 37.2 and build-tools 37.0.0. Idempotent. Needs a JDK (17 or newer) and curl.
#
#   ANDROID_HOME=$HOME/android-sdk scripts/native/android-sdk.sh
#
# By running this you accept the Android SDK licences that sdkmanager prints (the script says so before it does).

set -euo pipefail

PLATFORM="platforms;android-37.2"
BUILD_TOOLS="build-tools;37.0.0"
REPO_XML="https://dl.google.com/android/repository/repository2-3.xml"

: "${ANDROID_HOME:=${ANDROID_SDK_ROOT:-}}"
if [ -z "${ANDROID_HOME}" ]; then
  echo "android-sdk.sh: set ANDROID_HOME (for example ANDROID_HOME=\$HOME/android-sdk)" >&2
  exit 2
fi
export ANDROID_HOME
mkdir -p "${ANDROID_HOME}"

SDKMANAGER="${ANDROID_HOME}/cmdline-tools/latest/bin/sdkmanager"
if [ ! -x "${SDKMANAGER}" ]; then
  echo "android-sdk.sh: installing the command-line tools into ${ANDROID_HOME}"
  tmp="$(mktemp -d)"
  trap 'rm -rf "${tmp}"' EXIT
  curl -fsSL "${REPO_XML}" -o "${tmp}/repository.xml"
  # The newest stable linux archive of the "cmdline-tools;latest" package.
  archive="$(python3 - "${tmp}/repository.xml" <<'PY'
import sys, xml.etree.ElementTree as ET
root = ET.parse(sys.argv[1]).getroot()
best = None
for rp in root.iter("remotePackage"):
    if rp.get("path") != "cmdline-tools;latest":
        continue
    for a in rp.iter("archive"):
        host = a.findtext("host-os")
        url = a.findtext("complete/url")
        if host == "linux" and url:
            best = url
print(best or "")
PY
)"
  if [ -z "${archive}" ]; then
    echo "android-sdk.sh: could not find the command-line tools in ${REPO_XML}" >&2
    exit 1
  fi
  curl -fsSL "https://dl.google.com/android/repository/${archive}" -o "${tmp}/cmdline-tools.zip"
  unzip -q "${tmp}/cmdline-tools.zip" -d "${tmp}/unz"
  mkdir -p "${ANDROID_HOME}/cmdline-tools"
  rm -rf "${ANDROID_HOME}/cmdline-tools/latest"
  mv "${tmp}/unz/cmdline-tools" "${ANDROID_HOME}/cmdline-tools/latest"
fi

echo "android-sdk.sh: accepting the Android SDK licences (you accept them by running this script)"
yes | "${SDKMANAGER}" --sdk_root="${ANDROID_HOME}" --licenses >/dev/null || true
"${SDKMANAGER}" --sdk_root="${ANDROID_HOME}" "platform-tools" "${PLATFORM}" "${BUILD_TOOLS}"

echo "sdk.dir=${ANDROID_HOME}" > "$(dirname "$0")/../../android/local.properties"
echo "android-sdk.sh: done. ${PLATFORM}, ${BUILD_TOOLS} in ${ANDROID_HOME}; wrote android/local.properties"
