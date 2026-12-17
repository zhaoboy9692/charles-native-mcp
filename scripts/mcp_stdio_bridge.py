#!/usr/bin/env python3
"""
Charles Native MCP stdio <-> Streamable HTTP Bridge.
将标准 MCP stdio JSON-RPC (行分隔 JSON) 透传到 Charles 进程内的 HTTP MCP Server
(默认 http://127.0.0.1:18888/mcp)，供 Claude Desktop / Cursor / Antigravity / Codex 等 MCP 客户端直接接入。
"""

import json
import os
import sys
import urllib.error
import urllib.request

MCP_URL = os.environ.get("CHARLES_MCP_URL", "http://127.0.0.1:18888/mcp")
TIMEOUT_SEC = float(os.environ.get("CHARLES_MCP_TIMEOUT", "60"))


def forward_request(payload: str, session_id: str | None) -> tuple[str | None, str | None]:
    headers = {
        "Content-Type": "application/json",
        "Accept": "application/json",
    }
    if session_id:
        headers["Mcp-Session-Id"] = session_id

    req = urllib.request.Request(
        MCP_URL,
        data=payload.encode("utf-8"),
        headers=headers,
        method="POST",
    )
    # 严禁走系统代理访问 127.0.0.1
    opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
    with opener.open(req, timeout=TIMEOUT_SEC) as resp:
        new_sid = resp.headers.get("Mcp-Session-Id") or session_id
        body = resp.read().decode("utf-8").strip()
        if resp.status == 202 or not body:
            return None, new_sid
        return body, new_sid


def make_error(req_id, code: int, message: str) -> str:
    return json.dumps(
        {
            "jsonrpc": "2.0",
            "id": req_id,
            "error": {"code": code, "message": message},
        },
        ensure_ascii=False,
    )


def main() -> int:
    session_id = None
    for raw_line in sys.stdin:
        line = raw_line.strip()
        if not line:
            continue
        req_id = None
        try:
            obj = json.loads(line)
            if isinstance(obj, dict):
                req_id = obj.get("id")
        except Exception as exc:
            sys.stdout.write(make_error(None, -32700, f"Invalid JSON: {exc}") + "\n")
            sys.stdout.flush()
            continue

        try:
            resp_body, session_id = forward_request(line, session_id)
            if resp_body is not None:
                sys.stdout.write(resp_body + "\n")
                sys.stdout.flush()
        except urllib.error.HTTPError as exc:
            err_body = exc.read().decode("utf-8", errors="replace").strip()
            if err_body.startswith("{"):
                sys.stdout.write(err_body + "\n")
            elif req_id is not None:
                sys.stdout.write(
                    make_error(req_id, -32000, f"HTTP {exc.code}: {err_body or exc.reason}") + "\n"
                )
            sys.stdout.flush()
        except Exception as exc:
            if req_id is not None:
                sys.stdout.write(
                    make_error(req_id, -32001, f"Failed to reach Charles MCP at {MCP_URL}: {exc}") + "\n"
                )
                sys.stdout.flush()
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
