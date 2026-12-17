#!/usr/bin/env bash
set -euo pipefail

PROJECT_DIR="$(cd "$(dirname "$0")" && pwd)"
SRC_DIR="$PROJECT_DIR/src/main/java"
BUILD_DIR="$PROJECT_DIR/build/classes"
DIST_DIR="$PROJECT_DIR/dist"
JAR_FILE="$DIST_DIR/charles-mcp-agent.jar"
GSON_JAR="${CHARLES_GSON_JAR:-/Applications/Charles.app/Contents/Java/gson-2.10.1.jar}"

if [[ ! -f "$GSON_JAR" ]]; then
  echo "[ERROR] gson jar not found at: $GSON_JAR" >&2
  exit 1
fi

rm -rf "$BUILD_DIR"
mkdir -p "$BUILD_DIR" "$DIST_DIR"

JAVA_FILES=()
while IFS= read -r f; do
  JAVA_FILES+=("$f")
done < <(find "$SRC_DIR" -name "*.java" | sort)

if [[ ${#JAVA_FILES[@]} -eq 0 ]]; then
  echo "[ERROR] No Java source files found under $SRC_DIR" >&2
  exit 1
fi

echo "[build] Compiling ${#JAVA_FILES[@]} Java files with $(javac -version 2>&1) ..."
javac --release 17 -encoding UTF-8 -cp "$GSON_JAR" -d "$BUILD_DIR" "${JAVA_FILES[@]}"

MANIFEST_FILE="$PROJECT_DIR/build/MANIFEST.MF"
cat > "$MANIFEST_FILE" <<'EOF'
Manifest-Version: 1.0
Premain-Class: io.charlesmcp.agent.AgentMain
Agent-Class: io.charlesmcp.agent.AgentMain
Main-Class: io.charlesmcp.agent.AgentMain
Can-Redefine-Classes: false
Can-Retransform-Classes: false
EOF

jar cfm "$JAR_FILE" "$MANIFEST_FILE" -C "$BUILD_DIR" .
chmod +x "$PROJECT_DIR/scripts/launch_charles_mcp.sh" "$PROJECT_DIR/scripts/mcp_stdio_bridge.py" 2>/dev/null || true

echo "[build] Success: $JAR_FILE ($(du -h "$JAR_FILE" | awk '{print $1}'))"
