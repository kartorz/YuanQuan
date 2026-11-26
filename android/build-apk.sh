#!/usr/bin/env bash
# Bootstrap a pinned Gradle distribution; Android SDK and JDK 17 must already exist.
set -euo pipefail
project_dir="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
gradle_version=8.9
tools_dir="$project_dir/.tools"
gradle_home="$tools_dir/gradle-$gradle_version"
command -v java >/dev/null || { echo '请先安装 JDK 17，并配置 JAVA_HOME。' >&2; exit 1; }
if [[ ! -x "$gradle_home/bin/gradle" ]]; then
    for dependency in curl unzip sha256sum; do
        command -v "$dependency" >/dev/null || { echo "缺少命令：$dependency" >&2; exit 1; }
    done
    mkdir -p "$tools_dir"
    archive="gradle-$gradle_version-bin.zip"
    base_url="https://services.gradle.org/distributions/$archive"
    curl --fail --location --retry 2 "$base_url" --output "$tools_dir/$archive"
    curl --fail --location --retry 2 "$base_url.sha256" --output "$tools_dir/$archive.sha256"
    expected="$(tr -d '[:space:]' < "$tools_dir/$archive.sha256")"
    [[ "$expected" =~ ^[0-9a-fA-F]{64}$ ]] || { echo '无效的 Gradle 校验码' >&2; exit 1; }
    (cd "$tools_dir" && printf '%s  %s\n' "$expected" "$archive" | sha256sum --check -)
    unzip -q -o "$tools_dir/$archive" -d "$tools_dir"
    rm "$tools_dir/$archive" "$tools_dir/$archive.sha256"
fi
exec "$gradle_home/bin/gradle" --project-dir "$project_dir" :app:assembleDebug "$@"
