#!/usr/bin/env python3
"""Stdlib-only CLI for the Relicbound playtest client bridge.

Drives one headless Minecraft client through its loopback JSON bridge. Intended
for scripted / multi-client AI playtests against the staging server only.

Examples:
    bot_cli.py --port 25601 health
    bot_cli.py --port 25601 state
    bot_cli.py --port 25601 cmd '/duel BotB'
    bot_cli.py --port 25601 click --slot 11 --button 0 --click-type PICKUP
    bot_cli.py --port 25601 input --forward --sprint --ticks 20 --yaw 90
    bot_cli.py --port 25601 screenshot --path /tmp/bot.png
"""

from __future__ import annotations

import argparse
import json
import sys
import urllib.error
import urllib.parse
import urllib.request

DEFAULT_HOST = "127.0.0.1"
DEFAULT_PORT = 25601


def call(host: str, port: int, method: str, path: str,
         payload: dict | None = None, timeout: float = 10.0) -> dict:
    url = f"http://{host}:{port}{path}"
    headers = {"Accept": "application/json"}
    data = None
    if payload is not None:
        data = json.dumps(payload).encode("utf-8")
        headers["Content-Type"] = "application/json"

    request = urllib.request.Request(url, data=data, method=method, headers=headers)
    try:
        with urllib.request.urlopen(request, timeout=timeout) as response:
            raw = response.read().decode("utf-8", "replace")
            return json.loads(raw) if raw else {"ok": True}
    except urllib.error.HTTPError as exc:
        raw = exc.read().decode("utf-8", "replace")
        try:
            body = json.loads(raw)
        except json.JSONDecodeError:
            body = {"ok": False, "error": raw or str(exc)}
        body.setdefault("httpStatus", exc.code)
        return body
    except (urllib.error.URLError, TimeoutError, OSError) as exc:
        return {"ok": False, "error": str(exc)}


def add_common(parser: argparse.ArgumentParser) -> None:
    parser.add_argument("--host", default=DEFAULT_HOST,
                        help=f"bridge host (default: {DEFAULT_HOST})")
    parser.add_argument("--port", type=int, default=DEFAULT_PORT,
                        help=f"bridge port (default: {DEFAULT_PORT})")
    parser.add_argument("--timeout", type=float, default=10.0,
                        help="HTTP timeout in seconds (default: 10)")


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        description="Drive a headless Relicbound playtest client.")
    add_common(parser)
    parser.add_argument("--compact", action="store_true",
                        help="print single-line JSON")

    sub = parser.add_subparsers(dest="command", required=True)

    sub.add_parser("health", help="GET /health")

    sub.add_parser("state", help="GET /state")

    chat = sub.add_parser("cmd", help="POST /chat (prefix with / for commands)")
    chat.add_argument("text", nargs="+", help="chat text or /command")

    click = sub.add_parser("click", help="POST /gui/click")
    click.add_argument("--slot", type=int, default=-1,
                       help="container slot index (default: -1; use with --close)")
    click.add_argument("--button", type=int, default=0)
    click.add_argument("--click-type", default="PICKUP",
                       choices=["PICKUP", "QUICK_MOVE", "SWAP", "THROW"])
    click.add_argument("--close", action="store_true",
                       help="close the open container instead of clicking")

    inp = sub.add_parser("input", help="POST /input")
    for flag in ("forward", "back", "left", "right", "jump",
                 "sprint", "sneak", "attack", "use"):
        inp.add_argument(f"--{flag}", action="store_true")
    inp.add_argument("--yaw", type=float)
    inp.add_argument("--pitch", type=float)
    inp.add_argument("--slot", type=int)
    inp.add_argument("--ticks", type=int, default=1)

    shot = sub.add_parser("screenshot", help="GET /screenshot")
    shot.add_argument("--path", default="/tmp/relicbound-playtest-screenshot.png")

    return parser


def main(argv: list[str] | None = None) -> int:
    args = build_parser().parse_args(argv)
    host, port, timeout = args.host, args.port, args.timeout

    if args.command == "health":
        result = call(host, port, "GET", "/health", timeout=timeout)
    elif args.command == "state":
        result = call(host, port, "GET", "/state", timeout=timeout)
    elif args.command == "cmd":
        text = " ".join(args.text)
        result = call(host, port, "POST", "/chat", {"text": text}, timeout=timeout)
    elif args.command == "click":
        payload = {
            "slot": args.slot,
            "button": args.button,
            "clickType": args.click_type,
            "close": args.close,
        }
        result = call(host, port, "POST", "/gui/click", payload, timeout=timeout)
    elif args.command == "input":
        payload = {
            "forward": args.forward,
            "back": args.back,
            "left": args.left,
            "right": args.right,
            "jump": args.jump,
            "sprint": args.sprint,
            "sneak": args.sneak,
            "attack": args.attack,
            "use": args.use,
            "ticks": args.ticks,
        }
        for key in ("yaw", "pitch", "slot"):
            value = getattr(args, key)
            if value is not None:
                payload[key] = value
        result = call(host, port, "POST", "/input", payload, timeout=timeout)
    elif args.command == "screenshot":
        query = urllib.parse.urlencode({"path": args.path})
        result = call(host, port, "GET", f"/screenshot?{query}", timeout=timeout)
    else:  # pragma: no cover - argparse enforces the choices
        print(f"unknown command: {args.command}", file=sys.stderr)
        return 2

    if args.compact:
        print(json.dumps(result, separators=(",", ":")))
    else:
        print(json.dumps(result, indent=2, sort_keys=False))

    return 1 if result.get("ok") is False else 0


if __name__ == "__main__":
    raise SystemExit(main())
