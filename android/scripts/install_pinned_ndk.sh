#!/usr/bin/env bash
# Linux CI only. Never change a healthy installation or substitute another NDK.
set -Eeuo pipefail
root="$(realpath "${ANDROID_SDK_ROOT:-${ANDROID_HOME:?Android SDK root required}}")"
here="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
version="$(sed -nE 's/^[[:space:]]*ndkVersion[[:space:]]*=[[:space:]]*"([0-9.]+)"[[:space:]]*$/\1/p' "$here/../app/build.gradle.kts")"
[[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ && "$root" != / && -d "$root" ]]
ndk="$root/ndk/$version"
healthy() {
    [[ -s "$ndk/source.properties" && -x "$ndk/ndk-build" &&
       -x "$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin/clang" ]] &&
       grep -Eq "^Pkg\.Revision[[:space:]]*=[[:space:]]*${version//./\\.}[[:space:]]*$" "$ndk/source.properties" &&
       "$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin/clang" --version >/dev/null 2>&1
}
if healthy; then
    echo "Verified existing NDK $version"
    exit 0
fi
for attempt in 1 2 3 4; do
    # This exact directory is known to be invalid. Keep all other versions.
    rm -rf -- "$ndk"
    if sdkmanager --sdk_root="$root" --install "ndk;$version" && healthy; then
        echo "Verified NDK $version"
        exit 0
    fi
    echo "::warning::NDK $version install attempt $attempt failed validation"
    if [[ "${CI:-}" == true && -d "$root/.temp" ]]; then
        # Dedicated CI runner; sdkmanager is no longer running. Discard only its
        # failed package-operation scratch archives, not installed SDK packages.
        find "$root/.temp" -mindepth 1 -maxdepth 1 -type d -name 'PackageOperation*' -exec rm -rf -- {} +
    fi
    if (( attempt < 4 )); then sleep "$((attempt * 10))"; fi
done
echo "::error::Pinned NDK $version could not be installed and verified"
exit 1
