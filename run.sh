#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")"

PORT="${PORT:-8080}"
OUT_DIR="target/classes"
mkdir -p "$OUT_DIR"
cp -r src/main/resources/* "$OUT_DIR/" 2>/dev/null || true

find_java() {
  if command -v java >/dev/null 2>&1; then
    command -v java
  elif [ -x "$HOME/.local/lib/python3.11/site-packages/jdk4py/java-runtime/bin/java" ]; then
    echo "$HOME/.local/lib/python3.11/site-packages/jdk4py/java-runtime/bin/java"
  else
    echo "Ошибка: не найдена среда выполнения Java 21 (java)." >&2
    exit 1
  fi
}

JAVA_BIN="$(find_java)"
SOURCES=$(find src/main/java -name "*.java")

if command -v javac >/dev/null 2>&1; then
  echo "[ArtSfera] Компиляция через javac (Java 21)..."
  javac --release 21 -encoding UTF-8 -d "$OUT_DIR" $SOURCES
else
  ECJ_JAR=$(find "$HOME/.local/java-tools" -name "org.eclipse.jdt.core.compiler.batch_*.jar" 2>/dev/null | head -n 1 || true)
  if [ -n "$ECJ_JAR" ]; then
    echo "[ArtSfera] Компиляция через Eclipse JDT Compiler (Java 21)..."
    "$JAVA_BIN" -jar "$ECJ_JAR" -21 -encoding UTF-8 -d "$OUT_DIR" $SOURCES
  else
    echo "Ошибка: не найден компилятор javac." >&2
    exit 1
  fi
fi

echo "[ArtSfera] Запуск сервера на порту $PORT..."
exec "$JAVA_BIN" -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -Dstderr.encoding=UTF-8 -cp "$OUT_DIR" com.artsfera.Application
