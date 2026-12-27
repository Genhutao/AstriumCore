#!/usr/bin/env bash
# 第 161 轮（round 116）：确保 build/cmd-probe/plugins/CommandStateProbe.jar 存在。
# 缺失或源码更新时，用当前 JDK 从 tools/server-bench/command-probe/CommandStateProbe.java
# 编译 + 打包 plugin.yml；供 redstone_probe.py / command_probe.py 的 /cmdstate 插件使用。
# 用法：bash tools/server-bench/ensure_cmdstate_plugin.sh
set -u
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
SRC="$ROOT/tools/server-bench/command-probe/CommandStateProbe.java"
YML="$ROOT/tools/server-bench/command-probe/plugin.yml"
OUT_DIR="$ROOT/build/cmd-probe/plugins"
OUT_JAR="$OUT_DIR/CommandStateProbe.jar"

if [ -f "$OUT_JAR" ] && [ ! "$SRC" -nt "$OUT_JAR" ]; then
  exit 0
fi
if [ -z "${JAVA_BIN:-}" ]; then
  if command -v java >/dev/null 2>&1; then
    JAVA_BIN="$(command -v java)"
  elif [ -x "F:/JDK21/jdk-21.0.3+9/bin/java.exe" ]; then
    JAVA_BIN="F:/JDK21/jdk-21.0.3+9/bin/java.exe"
  fi
fi
JAVA_DIR="$(dirname "$JAVA_BIN")"
JAVAC_BIN="${MCCHAJIAN_JAVAC:-$JAVA_DIR/javac}"
[ -x "$JAVAC_BIN" ] || [ -x "$JAVAC_BIN.exe" ] && [ -x "$JAVAC_BIN.exe" ] && JAVAC_BIN="$JAVAC_BIN.exe"
if [ ! -x "$JAVAC_BIN" ]; then
  if [ -x "F:/JDK21/jdk-21.0.3+9/bin/javac.exe" ]; then
    JAVAC_BIN="F:/JDK21/jdk-21.0.3+9/bin/javac.exe"
  else
    JAVAC_BIN="$(command -v javac 2>/dev/null || true)"
  fi
fi
JAR_BIN="${MCCHAJIAN_JAR:-$JAVA_DIR/jar}"
[ -x "$JAR_BIN" ] || [ -x "$JAR_BIN.exe" ] && [ -x "$JAR_BIN.exe" ] && JAR_BIN="$JAR_BIN.exe"
if [ ! -x "$JAR_BIN" ]; then
  if [ -x "F:/JDK21/jdk-21.0.3+9/bin/jar.exe" ]; then
    JAR_BIN="F:/JDK21/jdk-21.0.3+9/bin/jar.exe"
  else
    JAR_BIN="$(command -v jar 2>/dev/null || true)"
  fi
fi
if [ -z "$JAVAC_BIN" ] || [ -z "$JAR_BIN" ] || [ ! -d "$ROOT/java/rt/build/classes" ]; then
  echo "[ensure-cmdstate] javac/jar/java classes missing; skip" >&2
  exit 1
fi
ROOT_WIN="$(cygpath -m "$ROOT" 2>/dev/null || printf '%s' "$ROOT")"
LIBS="${MCCHAJIAN_LIBS:-J:/MC-chajian/_testserver/libraries}"
# Bukkit API 的 Adventure 传递类型（JavaPlugin/Player 签名引用）需在编译期 classpath：
# 运行时由 host JVM 的 Bukkit/Adventure 运行库提供；这里只用于 javac。
KYORI_JARS="$(find "$LIBS/net/kyori" -name '*.jar' 2>/dev/null | tr '\n' ';')"
DEPS_CP="$(cat "$ROOT/tools/codegen/deps-cp.txt" 2>/dev/null || true)"
CP="$ROOT_WIN/java/rt/build/classes;$ROOT_WIN/java/demo/build/classes;$DEPS_CP$KYORI_JARS"
STAGE="$OUT_DIR/.classes"
rm -rf "$STAGE"
mkdir -p "$STAGE"
if ! "$JAVAC_BIN" -proc:none -encoding UTF-8 -cp "$CP" -d "$STAGE" "$ROOT_WIN/tools/server-bench/command-probe/CommandStateProbe.java"; then
  echo "[ensure-cmdstate] javac failed" >&2
  exit 1
fi
cp "$YML" "$STAGE/plugin.yml"
rm -f "$OUT_JAR"
( cd "$STAGE" && "$JAR_BIN" cf "$OUT_JAR" . ) || { echo "[ensure-cmdstate] jar failed" >&2; exit 1; }
echo "[ensure-cmdstate] built $OUT_JAR"
