#!/usr/bin/env bash
set -euo pipefail

# Charles Native MCP 零侵入启动脚本
# 安全红线：
# - 严禁修改 /Applications/Charles.app 内任何文件
# - 严禁开启 macOS 本机系统代理（macOS Proxy）

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
PROJECT_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
AGENT_JAR="$PROJECT_DIR/dist/charles-mcp-agent.jar"
CHARLES_APP="${CHARLES_APP:-/Applications/Charles.app}"
CHARLES_BIN="$CHARLES_APP/Contents/MacOS/Charles"
CHARLES_JAR="$CHARLES_APP/Contents/Java/charles.jar"
MCP_HOST="${CHARLES_MCP_HOST:-127.0.0.1}"
MCP_PORT="${CHARLES_MCP_PORT:-18888}"
LOG_FILE="${CHARLES_MCP_LOG:-/tmp/charles-mcp.log}"

BACKGROUND=0
EXTRA_ARGS=()
for arg in "$@"; do
  if [[ "$arg" == "--bg" || "$arg" == "--background" ]]; then
    BACKGROUND=1
  else
    EXTRA_ARGS+=("$arg")
  fi
done

if [[ ! -f "$AGENT_JAR" ]]; then
  echo "[launch] Agent jar missing, running build.sh..."
  "$PROJECT_DIR/build.sh"
fi

if [[ ! -x "$CHARLES_BIN" ]]; then
  echo "[ERROR] Charles binary not found at: $CHARLES_BIN" >&2
  exit 1
fi

# 动态收集 com.charlesproxy 模块内的主要包，生成 --add-opens 供纯反射访问
ADD_OPENS=""
while IFS= read -r pkg; do
  [[ -z "$pkg" ]] && continue
  ADD_OPENS="$ADD_OPENS --add-opens=com.charlesproxy/${pkg}=ALL-UNNAMED"
done < <(
  unzip -Z1 "$CHARLES_JAR" 2>/dev/null \
    | grep '\.class$' \
    | grep -v '^module-info\.class$' \
    | grep '/' \
    | sed 's|/[^/]*$||' \
    | sort -u \
    | tr '/' '.'
)

# 注入 Charles 进程（兼容 Charles 5.2.2 内置精简 JRE 25，无需 java.instrument）
export JAVA_TOOL_OPTIONS="-Djava.class.path=${AGENT_JAR} --add-modules=com.google.gson -Djava.util.logging.config.class=io.charlesmcp.agent.AgentMain -Dcharles.mcp.host=${MCP_HOST} -Dcharles.mcp.port=${MCP_PORT}${ADD_OPENS} ${CHARLES_EXTRA_JVM_OPTS:-}"

echo "[launch] Starting Charles 5.2.2 with Native MCP at http://${MCP_HOST}:${MCP_PORT}/mcp"
echo "[launch] Note: macOS system proxy will NOT be enabled by this script."

if [[ "$BACKGROUND" -eq 1 ]]; then
  nohup "$CHARLES_BIN" ${EXTRA_ARGS[@]+"${EXTRA_ARGS[@]}"} >"$LOG_FILE" 2>&1 &
  CHARLES_PID=$!
  echo "[launch] Charles started in background (PID=$CHARLES_PID, log=$LOG_FILE)"
  for _ in $(seq 1 40); do
    if curl --noproxy '*' -sf "http://${MCP_HOST}:${MCP_PORT}/health" >/dev/null 2>&1; then
      echo "[launch] MCP Server ready:"
      curl --noproxy '*' -s "http://${MCP_HOST}:${MCP_PORT}/health"
      echo ""
      exit 0
    fi
    sleep 0.5
  done
  echo "[launch] Warning: MCP Server did not respond within 20s. Check $LOG_FILE" >&2
  exit 1
else
  exec "$CHARLES_BIN" ${EXTRA_ARGS[@]+"${EXTRA_ARGS[@]}"}
fi
