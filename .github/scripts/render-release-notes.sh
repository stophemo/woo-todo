#!/usr/bin/env bash
# 把统一的安装说明与手写变更内容拼成 GitHub Release 正文。
#
# 用法：render-release-notes.sh <tag> <手写发布说明> <输出文件> [include_windows]
# 示例：render-release-notes.sh v0.2.30 .github/release-notes/v0.2.30.md /tmp/release-notes.md

set -euo pipefail

usage() {
    printf '用法：%s <tag> <手写发布说明> <输出文件> [include_windows]\n' "${0##*/}" >&2
    exit 2
}

if [[ $# -lt 3 || $# -gt 4 ]]; then
    usage
fi

TAG="$1"
NOTES="$2"
OUTPUT="$3"
INCLUDE_WINDOWS="${4:-false}"

if [[ ! "$TAG" =~ ^v[0-9]+\.[0-9]+\.[0-9]+$ ]]; then
    printf '标签格式不合法：%s\n' "$TAG" >&2
    exit 1
fi

if [[ ! -s "$NOTES" ]]; then
    printf '发布说明不存在或为空：%s\n' "$NOTES" >&2
    exit 1
fi

REPOSITORY="${GITHUB_REPOSITORY:-stophemo/woo-todo}"
DOWNLOAD_BASE="https://github.com/${REPOSITORY}/releases/download/${TAG}"

mkdir -p "$(dirname -- "$OUTPUT")"

{
    cat <<EOF
## 安装

| 平台 | 发布文件 | 说明 |
| --- | --- | --- |
| macOS 15+ · Apple Silicon | [Woo-Todo-${TAG}-macos-arm64.dmg](${DOWNLOAD_BASE}/Woo-Todo-${TAG}-macos-arm64.dmg) | 打开 DMG，把 \`Woo Todo.app\` 拖到“应用程序” |
| Android 13+ | [Woo-Todo-${TAG}-android.apk](${DOWNLOAD_BASE}/Woo-Todo-${TAG}-android.apk) | 从系统文件管理器打开并允许本次来源安装；正式包可直接覆盖升级 |
EOF

    if [[ "$INCLUDE_WINDOWS" == "true" ]]; then
        cat <<EOF
| Windows x64 | [Woo-Todo-${TAG}-windows-x64.zip](${DOWNLOAD_BASE}/Woo-Todo-${TAG}-windows-x64.zip) | 免安装 ZIP，解压后直接运行 |
EOF
    fi

    cat <<EOF

> - macOS 应用为 ad-hoc 签名且未经 Apple 公证，首次打开可能提示“已损坏”或“无法验证开发者”。
> - Android 请勿先卸载或清除应用数据，也不要用不同签名的 Debug APK 覆盖正式版。

### macOS 安装说明

如果已拖入“应用程序”目录，执行：

\`\`\`bash
xattr -cr "/Applications/Woo Todo.app"
open "/Applications/Woo Todo.app"
\`\`\`

也可以在 Finder 中右键应用图标，选择“打开”，或在“系统设置 → 隐私与安全性”中点击“仍要打开”。

## 更新内容

EOF

    sed -E 's/^## /### /' "$NOTES"
} > "$OUTPUT"
