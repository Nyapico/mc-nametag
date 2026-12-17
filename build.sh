#!/usr/bin/env bash
# DomNametag のビルド（Gradle 不使用。サーバー API に対して直接コンパイルする）
#
# 使い方:
#   bash build.sh
#
# 出力:
#   dist/DomNametag-<version>.jar   （version は src/main/resources/plugin.yml から読む）
#
# 必要なもの:
#   - JDK 21（javac / jar）。JAVA_HOME か既定の /usr/lib/jvm/java-21-openjdk-amd64
#   - purpur-api（開発サーバーは Purpur。paper-api は置いていない）と adventure / guava
#
# クラスパスは次の順で集める。見つかったものは全部足す:
#   1. 環境変数 LIBS（jar を置いたディレクトリ）
#   2. このリポジトリ直下の libs/
#   4. /opt/minecraft/libraries 以下の purpur-api / adventure / guava
set -e

ROOT="$(cd "$(dirname "$0")" && pwd)"
MODULE="$ROOT/domnametag"
SRC="$MODULE/src/main/java"
RES="$MODULE/src/main/resources"
OUT="$ROOT/build"
DIST="$ROOT/dist"

JAVA_HOME="${JAVA_HOME:-/usr/lib/jvm/java-21-openjdk-amd64}"
JAVAC="$JAVA_HOME/bin/javac"
JAR_BIN="$JAVA_HOME/bin/jar"
[ -x "$JAVAC" ] || { echo "javac が見つかりません: $JAVAC" >&2; exit 1; }

# plugin.yml が CRLF で保存されていると version に \r が混ざって壊れた jar 名になる
VERSION="$(grep -E '^version:' "$RES/plugin.yml" | head -1 | tr -d '\r' | awk '{print $2}' | tr -d "'\"")"
[ -n "$VERSION" ] || { echo "plugin.yml から version を読めませんでした" >&2; exit 1; }

CP=""
add_jar() { [ -e "$1" ] && CP="$CP:$1"; return 0; }
add_dir() {
  [ -d "$1" ] || return 0
  for j in "$1"/*.jar; do
    [ -e "$j" ] || continue
    CP="$CP:$j"
  done
}

add_dir "${LIBS:-}"
add_dir "$ROOT/libs"

SERVER_LIBS="${SERVER_LIBS:-/opt/minecraft/libraries}"
# purpur-api（開発サーバーは Purpur。paper-api は無い）
case "$CP" in
  *purpur-api*|*paper-api*) ;;
  *)
    API="$(find "$SERVER_LIBS" -iname 'purpur-api-*.jar' 2>/dev/null | sort -V | tail -1)"
    [ -z "$API" ] && API="$(find "$SERVER_LIBS" -iname 'paper-api-*.jar' 2>/dev/null | sort -V | tail -1)"
    add_jar "$API"
    ;;
esac
# adventure（サーバー API の jar には同梱されていない）
case "$CP" in
  *adventure-api*) ;;
  *)
    for name in adventure-api adventure-key adventure-text-serializer-legacy examination-api; do
      add_jar "$(find "$SERVER_LIBS" -iname "$name-*.jar" 2>/dev/null | sort -V | tail -1)"
    done
    ;;
esac
# guava（Material 等の型注釈の解決に要る）
case "$CP" in
  *guava*) ;;
  *)
    add_jar "$(find "$SERVER_LIBS" "$HOME/.gradle/caches" -iname 'guava-*-jre.jar' 2>/dev/null | sort -V | tail -1)"
    ;;
esac
# org.jetbrains.annotations（@NotNull）
case "$CP" in
  *annotations-*) ;;
  *)
    add_jar "$(find "$SERVER_LIBS" -iname 'annotations-*.jar' 2>/dev/null | sort -V | tail -1)"
    ;;
esac

CP="${CP#:}"
case "$CP" in
  *purpur-api*|*paper-api*) ;;
  *) echo "サーバー API の jar が見つかりません。LIBS か SERVER_LIBS を指定してください" >&2; exit 1 ;;
esac

rm -rf "$OUT"
mkdir -p "$OUT/classes" "$DIST"

echo "== version: $VERSION"
find "$SRC" -name '*.java' > "$OUT/sources.txt"
echo "== compile: $(wc -l < "$OUT/sources.txt") files"
"$JAVAC" -nowarn -encoding UTF-8 --release 21 -cp "$CP" -d "$OUT/classes" @"$OUT/sources.txt"

cp -r "$RES/." "$OUT/classes/"
JAR="$DIST/DomNametag-$VERSION.jar"
rm -f "$JAR"
(cd "$OUT/classes" && "$JAR_BIN" --create --file "$JAR" .)

echo "== built: $JAR"
echo "OK"
