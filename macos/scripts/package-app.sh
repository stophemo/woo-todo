#!/usr/bin/env bash

set -euo pipefail

usage() {
    cat <<'EOF'
用法：package-app.sh [--dmg]

构建 Release SwiftPM 可执行文件，组装并签名：
  dist/Woo Todo.app

选项：
  --dmg    同时生成可拖拽安装、也供 Sparkle 自动更新使用的 dmg 磁盘映像
  --help   显示本帮助

可选环境变量：
  BUNDLE_ID          Bundle Identifier，默认 io.github.stophemo.woo-todo
  MARKETING_VERSION  显示版本，默认读取 Info.plist
  BUILD_NUMBER       构建号，仅允许数字，默认 61
  CODE_SIGN_IDENTITY 签名身份；默认 -（ad-hoc），正式 Developer ID 可保持 Keychain 授权
  BUILD_ARCH         交叉编译目标架构，仅接受 arm64 或 x86_64；未设置时使用 SwiftPM 默认架构
EOF
}

fail() {
    printf '错误：%s\n' "$1" >&2
    exit 1
}

require_command() {
    command -v "$1" >/dev/null 2>&1 || fail "缺少系统命令：$1"
}

has_framework_rpath() {
    /usr/bin/otool -l "$1" \
        | /usr/bin/awk '
            $1 == "cmd" && $2 == "LC_RPATH" { reading_rpath = 1; next }
            reading_rpath && $1 == "path" { print $2; reading_rpath = 0 }
        ' \
        | /usr/bin/grep -Fxq '@executable_path/../Frameworks'
}

CREATE_DMG=0
while (( $# > 0 )); do
    case "$1" in
        --dmg)
            CREATE_DMG=1
            ;;
        --help|-h)
            usage
            exit 0
            ;;
        *)
            fail "未知参数：$1"
            ;;
    esac
    shift
done

SCRIPT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" >/dev/null 2>&1 && pwd -P)"
MACOS_DIR="$(cd -- "$SCRIPT_DIR/.." >/dev/null 2>&1 && pwd -P)"
TEMPLATE_PLIST="$MACOS_DIR/Resources/Info.plist"
ICON_RESOURCE="$MACOS_DIR/Resources/AppIcon.icns"
ICON_FILE_NAME="AppIcon.icns"
DIST_DIR="$MACOS_DIR/dist"
APP_NAME="Woo Todo"
EXECUTABLE_NAME="woo-todo-mac"
APP_BUNDLE="$DIST_DIR/$APP_NAME.app"

BUNDLE_ID="${BUNDLE_ID:-io.github.stophemo.woo-todo}"
MARKETING_VERSION="${MARKETING_VERSION:-$(/usr/libexec/PlistBuddy -c 'Print :CFBundleShortVersionString' "$TEMPLATE_PLIST")}"
BUILD_NUMBER="${BUILD_NUMBER:-61}"
CODE_SIGN_IDENTITY="${CODE_SIGN_IDENTITY:--}"
BUILD_ARCH="${BUILD_ARCH:-}"

[[ "$BUNDLE_ID" =~ ^[A-Za-z0-9][A-Za-z0-9.-]*$ ]] \
    || fail "BUNDLE_ID 只能包含字母、数字、点和连字符"
[[ "$BUNDLE_ID" != *..* ]] || fail "BUNDLE_ID 不能包含连续的点"
[[ "$MARKETING_VERSION" =~ ^[A-Za-z0-9][A-Za-z0-9.-]*$ ]] \
    || fail "MARKETING_VERSION 格式无效"
[[ "$BUILD_NUMBER" =~ ^[0-9]+$ ]] || fail "BUILD_NUMBER 必须是数字"
[[ -z "$BUILD_ARCH" || "$BUILD_ARCH" == "arm64" || "$BUILD_ARCH" == "x86_64" ]] \
    || fail "BUILD_ARCH 只能是 arm64 或 x86_64"

require_command swift
require_command /usr/bin/codesign
require_command /usr/bin/ditto
require_command /usr/bin/iconutil
require_command /usr/bin/hdiutil
require_command /usr/bin/install_name_tool
require_command /usr/bin/plutil
require_command /usr/bin/otool
require_command /usr/libexec/PlistBuddy
[[ -f "$TEMPLATE_PLIST" ]] || fail "找不到 Info.plist 模板：$TEMPLATE_PLIST"
[[ -s "$ICON_RESOURCE" ]] || fail "找不到 App 图标：$ICON_RESOURCE"

umask 022
mkdir -p -- "$DIST_DIR"
STAGING_DIR="$(mktemp -d "$DIST_DIR/.package-app.XXXXXX")"

cleanup() {
    if [[ -n "${STAGING_DIR:-}" && -d "$STAGING_DIR" ]]; then
        rm -rf -- "$STAGING_DIR"
    fi
}
trap cleanup EXIT

printf '正在构建 Release 可执行文件…\n'
cd -- "$MACOS_DIR"
# 仅这两条 swift build 使用 BUILD_ARCH，确保 --show-bin-path 与实际产物目录一致。
SWIFT_BUILD_ARGS=(build -c release)
if [[ -n "$BUILD_ARCH" ]]; then
    printf '目标架构：%s\n' "$BUILD_ARCH"
    SWIFT_BUILD_ARGS+=(--arch "$BUILD_ARCH")
fi
swift "${SWIFT_BUILD_ARGS[@]}" --product "$EXECUTABLE_NAME"
BIN_DIR="$(swift "${SWIFT_BUILD_ARGS[@]}" --show-bin-path)"
BUILT_EXECUTABLE="$BIN_DIR/$EXECUTABLE_NAME"
[[ -x "$BUILT_EXECUTABLE" ]] || fail "没有找到 Release 产物：$BUILT_EXECUTABLE"

STAGED_APP="$STAGING_DIR/$APP_NAME.app"
CONTENTS_DIR="$STAGED_APP/Contents"
mkdir -p -- "$CONTENTS_DIR/MacOS" "$CONTENTS_DIR/Resources"
/usr/bin/install -m 0755 "$BUILT_EXECUTABLE" "$CONTENTS_DIR/MacOS/$EXECUTABLE_NAME"
APP_EXECUTABLE="$CONTENTS_DIR/MacOS/$EXECUTABLE_NAME"
if ! has_framework_rpath "$APP_EXECUTABLE"; then
    /usr/bin/install_name_tool \
        -add_rpath '@executable_path/../Frameworks' \
        "$APP_EXECUTABLE"
fi
/usr/bin/install -m 0644 "$TEMPLATE_PLIST" "$CONTENTS_DIR/Info.plist"
/usr/bin/install -m 0644 "$ICON_RESOURCE" "$CONTENTS_DIR/Resources/$ICON_FILE_NAME"

SPARKLE_FRAMEWORK="$(find \
    "$MACOS_DIR/.build/artifacts/sparkle/Sparkle/Sparkle.xcframework" \
    -path '*/macos-arm64_x86_64/Sparkle.framework' \
    -type d \
    -print \
    -quit)"
[[ -d "$SPARKLE_FRAMEWORK" ]] || fail "没有找到 Sparkle.framework"
mkdir -p -- "$CONTENTS_DIR/Frameworks"
/usr/bin/ditto "$SPARKLE_FRAMEWORK" "$CONTENTS_DIR/Frameworks/Sparkle.framework"

/usr/libexec/PlistBuddy -c "Set :CFBundleIdentifier $BUNDLE_ID" "$CONTENTS_DIR/Info.plist"
/usr/libexec/PlistBuddy -c "Set :CFBundleShortVersionString $MARKETING_VERSION" "$CONTENTS_DIR/Info.plist"
/usr/libexec/PlistBuddy -c "Set :CFBundleVersion $BUILD_NUMBER" "$CONTENTS_DIR/Info.plist"
/usr/bin/plutil -lint "$CONTENTS_DIR/Info.plist" >/dev/null

PLIST_ICON_FILE="$(/usr/libexec/PlistBuddy -c "Print :CFBundleIconFile" "$CONTENTS_DIR/Info.plist")"
[[ "$PLIST_ICON_FILE" == "$ICON_FILE_NAME" ]] \
    || fail "Info.plist 的 CFBundleIconFile 必须指向 $ICON_FILE_NAME"

ICONSET_CHECK_DIR="$STAGING_DIR/AppIcon.iconset"
if ! /usr/bin/iconutil \
    -c iconset \
    "$CONTENTS_DIR/Resources/$ICON_FILE_NAME" \
    -o "$ICONSET_CHECK_DIR"; then
    fail "$ICON_FILE_NAME 不是有效的 macOS 图标资源"
fi

EXPECTED_ICON_FILES=(
    icon_16x16.png
    icon_16x16@2x.png
    icon_32x32.png
    icon_32x32@2x.png
    icon_128x128.png
    icon_128x128@2x.png
    icon_256x256.png
    icon_256x256@2x.png
    icon_512x512.png
    icon_512x512@2x.png
)
for icon_file in "${EXPECTED_ICON_FILES[@]}"; do
    [[ -s "$ICONSET_CHECK_DIR/$icon_file" ]] \
        || fail "$ICON_FILE_NAME 缺少标准尺寸：$icon_file"
done

if [[ "$CODE_SIGN_IDENTITY" == "-" ]]; then
    printf '正在执行 ad-hoc 签名…\n'
    /usr/bin/codesign \
        --force \
        --sign - \
        --timestamp=none \
        "$STAGED_APP"
else
    printf '正在使用稳定身份签名：%s\n' "$CODE_SIGN_IDENTITY"
    /usr/bin/codesign \
        --force \
        --deep \
        --preserve-metadata=identifier,entitlements,requirements \
        --sign "$CODE_SIGN_IDENTITY" \
        --options runtime \
        --timestamp \
        "$STAGED_APP"
fi
/usr/bin/codesign --verify --deep --strict --verbose=2 "$STAGED_APP"

SPARKLE_AUTOUPDATE="$CONTENTS_DIR/Frameworks/Sparkle.framework/Versions/B/Autoupdate"
/usr/bin/codesign -d --entitlements :- "$SPARKLE_AUTOUPDATE" 2>/dev/null \
    | /usr/bin/grep -Fq "org.sparkle-project.Sparkle.Autoupdate" \
    || fail "Sparkle Autoupdate entitlement 未保留"

SPARKLE_LINK="$(/usr/bin/otool -L "$APP_EXECUTABLE" | awk '/Sparkle.framework/ { print $1; exit }')"
[[ "$SPARKLE_LINK" == "@rpath/Sparkle.framework/Versions/B/Sparkle" ]] \
    || fail "主程序没有通过 @rpath 链接 Sparkle.framework"
has_framework_rpath "$APP_EXECUTABLE" \
    || fail "主程序缺少指向 Contents/Frameworks 的运行时搜索路径"
[[ -f "$CONTENTS_DIR/Frameworks/Sparkle.framework/Versions/B/Sparkle" ]] \
    || fail "Sparkle.framework 主程序不完整"

# 输出路径固定在当前 Package 的 dist 下，避免环境变量造成越界删除。
rm -rf -- "$APP_BUNDLE"
mv -- "$STAGED_APP" "$APP_BUNDLE"

printf 'App 已生成：%s\n' "$APP_BUNDLE"

if (( CREATE_DMG == 1 )); then
    DMG_PATH="$DIST_DIR/$APP_NAME-$MARKETING_VERSION-macos.dmg"
    DMG_STAGING="$STAGING_DIR/dmg"
    mkdir -p -- "$DMG_STAGING"
    /usr/bin/ditto "$APP_BUNDLE" "$DMG_STAGING/$APP_NAME.app"
    ln -s /Applications "$DMG_STAGING/Applications"
    rm -f -- "$DMG_PATH"
    printf '正在生成 dmg…\n'
    /usr/bin/hdiutil create \
        -volname "$APP_NAME" \
        -srcfolder "$DMG_STAGING" \
        -ov \
        -format UDZO \
        "$DMG_PATH"
    /usr/bin/hdiutil verify "$DMG_PATH"
    printf 'dmg 已生成：%s\n' "$DMG_PATH"
fi

printf '完成。首次启动若被系统拦截，请在“系统设置 → 隐私与安全性”中手动允许。\n'
