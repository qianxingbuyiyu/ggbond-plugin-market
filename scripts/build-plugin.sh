#!/usr/bin/env bash
# 从纯 Java 源码构建 GGBond 外部插件 DEX JAR（Android 专用）。
# 用法:
#   bash scripts/build-plugin.sh <源码文件或源码目录> [输出.jar]
# 环境变量:
#   ANDROID_SDK_ROOT 或 ANDROID_HOME 指向 Android SDK（需要 platforms/android-*/android.jar 和 build-tools/*/d8）
# 脚本会自动编译 plugin-api/ 提供接口，不把 plugin-api 打进 JAR。
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
SRC="${1:-}"
OUT="${2:-}"
if [ -z "$SRC" ] || [ ! -e "$SRC" ]; then echo "用法: bash scripts/build-plugin.sh <源码文件或目录> [输出.jar]" >&2; exit 1; fi
SDK="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}"
if [ -z "$SDK" ]; then echo "请设置 ANDROID_SDK_ROOT 或 ANDROID_HOME" >&2; exit 1; fi
ANDROID_JAR="$(find "$SDK/platforms" -maxdepth 2 -name android.jar 2>/dev/null | sort -V | tail -1)"
D8="$(find "$SDK/build-tools" -maxdepth 2 -name d8 -type f 2>/dev/null | sort -V | tail -1)"
if [ -z "$ANDROID_JAR" ] || [ ! -s "$ANDROID_JAR" ]; then echo "找不到 android.jar" >&2; exit 1; fi
if [ -z "$D8" ]; then echo "找不到 d8（Android build-tools）" >&2; exit 1; fi
TMP="$(mktemp -d)"; trap 'rm -rf "$TMP"' EXIT
mkdir -p "$TMP/api-classes" "$TMP/classes" "$TMP/dex" "$TMP/jarroot/META-INF/services"
API_FILES=$(find "$ROOT/plugin-api/src/main/java" -name '*.java')
javac -source 8 -target 8 -encoding UTF-8 -cp "$ANDROID_JAR" -d "$TMP/api-classes" $API_FILES
if [ -f "$SRC" ]; then SOURCE_FILES="$SRC"; else SOURCE_FILES=$(find "$SRC" -name '*.java'); fi
if [ -z "$SOURCE_FILES" ]; then echo "源码目录里没有 .java 文件" >&2; exit 1; fi
javac -source 8 -target 8 -encoding UTF-8 -cp "$ANDROID_JAR:$TMP/api-classes" -d "$TMP/classes" $SOURCE_FILES
CLASS_FILES=$(find "$TMP/classes" -name '*.class' ! -name '*$*' | sort)
IMPL=""
while IFS= read -r cls; do [ -n "$cls" ] || continue
  rel="${cls#$TMP/classes/}"; fqcn="${rel%.class}"; fqcn="${fqcn//\//.}"
  if javap -classpath "$TMP/classes:$TMP/api-classes" "$fqcn" 2>/dev/null | grep -q "implements .*com.ggbond.launcher.LauncherPlugin"; then
    if [ -n "$IMPL" ]; then echo "一个 JAR 只能声明一个 LauncherPlugin 实现（发现 $IMPL 和 $fqcn）" >&2; exit 1; fi
    IMPL="$fqcn"
  fi
done <<< "$CLASS_FILES"
if [ -z "$IMPL" ]; then echo "没有找到实现 com.ggbond.launcher.LauncherPlugin 的类" >&2; exit 1; fi
ALL_CLASSES=$(find "$TMP/classes" -name '*.class' | sort | tr '\n' ' ')
"$D8" --min-api 23 --lib "$ANDROID_JAR" --classpath "$TMP/api-classes" --output "$TMP/dex" $ALL_CLASSES
cp "$TMP/dex/classes.dex" "$TMP/jarroot/classes.dex"
printf '%s\n' "$IMPL" > "$TMP/jarroot/META-INF/services/com.ggbond.launcher.LauncherPlugin"
if [ -z "$OUT" ]; then OUT="$ROOT/plugins/${IMPL##*.}-1.0.0.jar"; fi
mkdir -p "$(dirname "$OUT")"
OUT="$(cd "$(dirname "$OUT")" && pwd)/$(basename "$OUT")"
(cd "$TMP/jarroot" && jar cf "$OUT" .)
chmod 444 "$OUT" 2>/dev/null || true
echo "built: $OUT"
echo "impl: $IMPL"
echo "size: $(stat -c%s "$OUT" 2>/dev/null || python3 -c 'import os,sys;print(os.path.getsize(sys.argv[1]))' "$OUT")"
sha256sum "$OUT" 2>/dev/null || python3 -c 'import hashlib,sys;print(hashlib.sha256(open(sys.argv[1],"rb").read()).hexdigest(), sys.argv[1])' "$OUT"
