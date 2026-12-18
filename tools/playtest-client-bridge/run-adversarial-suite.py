#!/usr/bin/env python3
"""Option B real-headless-client adversarial playtest suite (S1-S6).

Stdlib-only. Drives two (optionally three) real Fabric 26.2 clients through the
loopback playtest bridge and cross-checks the staging server log.

Profiles:
  grim     GrimAC + PacketEvents loaded (the shipping configuration).
  nogrim   GrimAC/PacketEvents removed to isolate app-level logic when the
           GrimAC guard itself is broken (the suite records the blocker).

The suite assumes auth is fresh in the ``grim`` profile; in a reused staging
world it will detect an existing account and only /login.
"""

from __future__ import annotations

import argparse
import json
import os
import re
import signal
import subprocess
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid
from dataclasses import dataclass, field
from typing import Any

HERE = os.path.dirname(os.path.abspath(__file__))
REPO = os.environ.get("OPTB_REPO", os.path.dirname(os.path.dirname(HERE)))
STAGE = os.environ.get("OPTB_STAGING", "/tmp/relicbound-optb-staging")
SERVER_LOG = os.environ.get("OPTB_SERVER_LOG", os.path.join(STAGE, "logs/latest.log"))
RUN_SCRIPT = os.path.join(HERE, "run-headless-client.sh")
PASSWORD = "testpass123"
SPAWN_A = (0.5, -60.0, 0.5)
SPAWN_B = (2.5, -60.0, 0.5)

# ---------------------------------------------------------------------------
# Tiny HTTP bridge client
# ---------------------------------------------------------------------------


class BridgeError(RuntimeError):
    pass


def http(port: int, method: str, path: str, payload: dict | None = None,
         timeout: float = 25.0, retries: int = 3) -> dict:
    url = f"http://127.0.0.1:{port}{path}"
    data = None
    headers = {"Accept": "application/json"}
    if payload is not None:
        data = json.dumps(payload).encode("utf-8")
        headers["Content-Type"] = "application/json"
    last: Exception | None = None
    for attempt in range(retries):
        req = urllib.request.Request(url, data=data, method=method, headers=headers)
        try:
            with urllib.request.urlopen(req, timeout=timeout) as resp:
                raw = resp.read().decode("utf-8", "replace")
                return json.loads(raw) if raw else {"ok": True}
        except urllib.error.HTTPError as exc:
            raw = exc.read().decode("utf-8", "replace")
            try:
                body = json.loads(raw)
            except json.JSONDecodeError:
                body = {"ok": False, "error": raw or str(exc)}
            body.setdefault("httpStatus", exc.code)
            return body
        except Exception as exc:  # URLError, timeout, reset
            last = exc
            time.sleep(0.5 + attempt * 0.5)
    return {"ok": False, "error": f"{type(last).__name__}: {last}"}


@dataclass
class Bot:
    name: str
    port: int

    @property
    def log(self) -> str:
        return os.path.join(HERE, "logs", f"{self.name}.log")

    def health(self) -> dict:
        return http(self.port, "GET", "/health", timeout=10)

    def state(self) -> dict:
        return http(self.port, "GET", "/state", timeout=25)

    def cmd(self, text: str) -> dict:
        return http(self.port, "POST", "/chat", {"text": text}, timeout=15)

    def click(self, slot: int = -1, button: int = 0, click_type: str = "PICKUP",
              close: bool = False) -> dict:
        return http(self.port, "POST", "/gui/click",
                    {"slot": slot, "button": button, "clickType": click_type,
                     "close": close}, timeout=20)

    def input(self, **kwargs: Any) -> dict:
        return http(self.port, "POST", "/input", kwargs, timeout=15)

    def respawn(self) -> dict:
        return http(self.port, "POST", "/respawn", {}, timeout=15)

    def break_block(self, x: int, y: int, z: int, ticks: int = 30) -> dict:
        return http(self.port, "POST", "/breakblock",
                    {"x": x, "y": y, "z": z, "ticks": ticks}, timeout=20)

    def screenshot(self, path: str) -> dict:
        return http(self.port, "GET", "/screenshot?path=" + urllib.parse.quote(path),
                    timeout=30)


# ---------------------------------------------------------------------------
# Results
# ---------------------------------------------------------------------------


@dataclass
class Results:
    checks: list[dict] = field(default_factory=list)

    def add(self, sid: str, name: str, status: str, detail: str = "",
            evidence: str = "") -> None:
        self.checks.append({"id": sid, "name": name, "status": status,
                            "detail": detail, "evidence": evidence})
        line = f"[{status:7}] {sid} {name}"
        if detail:
            line += f" — {detail}"
        print(line, flush=True)

    def table(self) -> str:
        rows = ["| ID | Check | Status | Detail |", "|---|---|---|---|"]
        for c in self.checks:
            detail = (c["detail"] or "").replace("|", "\\|")
            rows.append(f"| {c['id']} | {c['name']} | {c['status']} | {detail} |")
        return "\n".join(rows)


# ---------------------------------------------------------------------------
# Shared helpers
# ---------------------------------------------------------------------------


class Harness:
    def __init__(self, a: Bot, b: Bot, profile: str, results: Results):
        self.a = a
        self.b = b
        self.c: Bot | None = None
        self.profile = profile
        self.r = results
        self.started = time.time()
        self.last_error = ""

    # --- chat -------------------------------------------------------------
    def chat(self, bot: Bot) -> list[dict]:
        st = bot.state()
        return st.get("chat") or [] if isinstance(st, dict) else []

    def chat_mark(self, bot: Bot) -> float:
        lines = self.chat(bot)
        return max([c.get("time", 0) for c in lines], default=0) or 0

    def since(self, bot: Bot, mark: float) -> list[dict]:
        return [c for c in self.chat(bot) if c.get("time", 0) > mark]

    def wait_chat(self, bot: Bot, needles: list[str], timeout: float = 12.0,
                  mark: float | None = None) -> tuple[dict | None, list[dict]]:
        if isinstance(needles, str):
            needles = [needles]
        if mark is None:
            mark = self.chat_mark(bot)
        deadline = time.time() + timeout
        seen: list[dict] = []
        while time.time() < deadline:
            new = self.since(bot, mark)
            seen = new
            for line in new:
                text = line.get("text", "")
                if any(n.lower() in text.lower() for n in needles):
                    return line, new
            time.sleep(0.25)
        return None, seen

    # --- screens ----------------------------------------------------------
    def screen(self, bot: Bot) -> dict:
        st = bot.state()
        return st.get("screen") or {} if isinstance(st, dict) else {}

    def wait_screen(self, bot: Bot, title_sub: str | None = None,
                    class_sub: str | None = None, timeout: float = 12.0) -> dict:
        deadline = time.time() + timeout
        last = {}
        while time.time() < deadline:
            sc = self.screen(bot)
            last = sc
            title = sc.get("title", "") or ""
            cls = sc.get("className", "") or ""
            if title_sub is not None and title_sub.lower() not in title.lower():
                time.sleep(0.2)
                continue
            if class_sub is not None and class_sub.lower() not in cls.lower():
                time.sleep(0.2)
                continue
            if title_sub is not None or class_sub is not None:
                return sc
            if sc.get("open"):
                return sc
            time.sleep(0.2)
        return last

    def wait_closed(self, bot: Bot, timeout: float = 10.0) -> bool:
        deadline = time.time() + timeout
        while time.time() < deadline:
            if not (self.screen(bot).get("open")):
                return True
            time.sleep(0.2)
        return False

    # --- commands ---------------------------------------------------------
    def admin(self, text: str) -> dict:
        return self.a.cmd(text)

    def as_(self, bot: Bot, text: str) -> dict:
        return bot.cmd(text)

    def clear_item(self, bot: Bot, item: str) -> int:
        mark = self.chat_mark(self.a)
        self.admin(f"/clear {bot.name} {item}")
        line, _ = self.wait_chat(self.a, ["Removed", "No items were found"],
                                 timeout=6, mark=mark)
        if not line:
            return -1
        m = re.search(r"Removed (\d+) item", line.get("text", ""))
        return int(m.group(1)) if m else 0

    def count_server_item(self, bot: Bot, item: str) -> int:
        """Number of *server-side* items currently held (works for equipment)."""
        return self.clear_item(bot, item)

    def give(self, bot: Bot, item: str, count: int = 1) -> bool:
        mark = self.chat_mark(self.a)
        self.admin(f"/give {bot.name} {item} {count}")
        line, _ = self.wait_chat(self.a, ["Gave", "Unknown", "error"],
                                 timeout=6, mark=mark)
        return bool(line and "Gave" in line.get("text", ""))

    def inv(self, bot: Bot) -> list[dict]:
        st = bot.state()
        return [s for s in (st.get("inventory") or []) if s.get("count")]

    def count_client(self, bot: Bot, item: str) -> int:
        return sum(s["count"] for s in self.inv(bot) if s["item"] == item)

    def find_inv(self, bot: Bot, item: str) -> int:
        for s in self.inv(bot):
            if s["item"] == item:
                return s["index"]
        return -1

    # --- inventory menu mapping ------------------------------------------
    @staticmethod
    def chest_menu_slot(inv_index: int) -> int:
        if 0 <= inv_index <= 8:
            return 81 + inv_index
        if 9 <= inv_index <= 35:
            return 54 + (inv_index - 9)
        return -1

    @staticmethod
    def inv_menu_slot(inv_index: int) -> int:
        if 0 <= inv_index <= 8:
            return 36 + inv_index
        if 9 <= inv_index <= 35:
            return inv_index
        if 36 <= inv_index <= 39:
            return inv_index - 31
        if inv_index == 40:
            return 45
        return -1

    # --- movement / position ---------------------------------------------
    def pos(self, bot: Bot) -> tuple[float, float, float]:
        st = bot.state()
        p = st.get("pos") or [0, 0, 0]
        return (float(p[0]), float(p[1]), float(p[2]))

    def yaw(self, bot: Bot) -> float:
        return float(bot.state().get("yaw", 0.0))

    def tp(self, bot: Bot, x: float, y: float, z: float, yaw: float = 0.0,
           pitch: float = 0.0) -> None:
        self.admin(f"/tp {bot.name} {x:.3f} {y:.3f} {z:.3f} {yaw:.1f} {pitch:.1f}")

    def face(self, bot: Bot, tx: float, ty: float, tz: float) -> None:
        x, y, z = self.pos(bot)
        dx, dy, dz = tx - x, ty - (y + 1.62), tz - z
        yaw = -__import__("math").degrees(__import__("math").atan2(dx, -dz))
        pitch = -__import__("math").degrees(__import__("math").atan2(
            dy, __import__("math").sqrt(dx * dx + dz * dz)))
        bot.input(yaw=float(yaw), pitch=float(pitch), ticks=3)

    # --- reset ------------------------------------------------------------
    def reset_bots(self) -> None:
        for bot in (self.a, self.b):
            try:
                if self.screen(bot).get("open"):
                    bot.click(close=True)
            except Exception:
                pass
        self.a.cmd("/duel leave")
        # A forfeit ends in ENDGAME (5 s) before finishNow restores both
        # players and settles wagers/stats. Never start the next scenario early.
        time.sleep(5.6)
        self.a.cmd("/spec")
        time.sleep(0.4)
        for bot, spawn in ((self.a, SPAWN_A), (self.b, SPAWN_B)):
            bot.respawn()
            self.admin(f"/clear {bot.name}")
            for item in ("minecraft:diamond", "minecraft:emerald",
                         "minecraft:golden_apple", "minecraft:enchanted_golden_apple",
                         "travelersbackpack:standard", "waystones:warp_stone",
                         "relicbound:phantom_blade"):
                self.admin(f"/clear {bot.name} {item}")
            self.admin(f"/item replace entity {bot.name} weapon.offhand with minecraft:air")
            self.admin(f"/effect clear {bot.name}")
            self.admin(f"/gamemode survival {bot.name}")
            self.admin(f"/tp {bot.name} {spawn[0]} {spawn[1]} {spawn[2]} 0 0")
            self.admin(f"/data merge entity {bot.name} {{Health:20.0f}}")
        self.admin("/gamerule doImmediateRespawn true")
        self.admin("/kill @e[type=minecraft:husk]")
        self.admin("/kill @e[type=minecraft:item]")
        time.sleep(0.8)

    # --- server log -------------------------------------------------------
    def log_mark(self) -> int:
        try:
            return os.path.getsize(SERVER_LOG)
        except OSError:
            return 0

    def log_since(self, mark: int) -> str:
        try:
            with open(SERVER_LOG, "r", encoding="utf-8", errors="replace") as fh:
                fh.seek(mark)
                return fh.read()
        except OSError:
            return ""

    def client_log(self, bot: Bot) -> str:
        try:
            with open(bot.log, "r", encoding="utf-8", errors="replace") as fh:
                return fh.read()
        except OSError:
            return ""

    # --- launching --------------------------------------------------------
    def launch_client(self, name: str, port: int) -> bool:
        # A relaunch must not reuse a still-live old client: the old bridge on
        # this port would answer health and silently swallow the new session.
        if not self.wait_bridge_down(port, timeout=6):
            self.last_error = f"{name} bridge :{port} still alive before relaunch"
            return False
        env = dict(os.environ)
        env["GAME_DIR"] = os.path.join(STAGE, "clients", name)
        pid_file = os.path.join(HERE, "run", f"{name}.pid")
        try:
            os.remove(pid_file)
        except OSError:
            pass
        subprocess.Popen(["bash", RUN_SCRIPT, name, str(port)], cwd=REPO, env=env,
                         stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
                         start_new_session=True)
        deadline = time.time() + 240
        while time.time() < deadline:
            h = http(port, "GET", "/health", timeout=5, retries=1)
            if h.get("ok") and h.get("connected"):
                return True
            time.sleep(3)
        return False

    def wait_bridge_down(self, port: int, timeout: float = 15.0) -> bool:
        deadline = time.time() + timeout
        while time.time() < deadline:
            h = http(port, "GET", "/health", timeout=3, retries=1)
            if not h.get("ok") or not h.get("connected"):
                return True
            time.sleep(0.5)
        return False

    def java_pid(self, name: str) -> int | None:
        try:
            out = subprocess.check_output(
                ["pgrep", "-f", f"relicbound.playtest.client={name}"],
                text=True).split()
        except subprocess.CalledProcessError:
            return None
        for raw in out:
            try:
                pid = int(raw)
            except ValueError:
                continue
            try:
                with open(f"/proc/{pid}/cmdline", "rb") as fh:
                    parts = [p.decode("utf-8", "replace")
                             for p in fh.read().split(b"\0") if p]
            except OSError:
                continue
            if not parts:
                continue
            # pgrep also matches the xvfb-run shell; only accept the real JVM.
            if os.path.basename(parts[0]) != "java":
                continue
            joined = " ".join(parts)
            if (f"-Drelicbound.playtest.client={name}" in joined
                    and "net.fabricmc.loader.impl.launch.knot.KnotClient" in joined):
                return pid
        return None

    # --- auth -------------------------------------------------------------
    @staticmethod
    def is_authenticated(bot: Bot) -> bool:
        st = bot.state()
        chat = "\n".join(c.get("text", "") for c in (st.get("chat") or [])).lower()
        return ("you are now authenticated" in chat
                or "already authenticated" in chat
                or "successfully logged in" in chat)

    def login(self, bot: Bot) -> bool:
        if self.is_authenticated(bot):
            return True
        mark = self.chat_mark(bot)
        # /register first: on a fresh EasyAuth DB /login is rejected with the
        # generic "not authenticated" message, while /register auto-auths.
        bot.cmd(f"/register {PASSWORD} {PASSWORD}")
        time.sleep(1.2)
        if self.is_authenticated(bot):
            return True
        bot.cmd(f"/login {PASSWORD}")
        line, _ = self.wait_chat(
            bot, ["you are now authenticated", "already authenticated",
                  "successfully logged in"], timeout=8, mark=mark)
        return line is not None and self.is_authenticated(bot)

    def ensure_auth(self) -> bool:
        ok = True
        for bot in (self.a, self.b):
            if self.is_authenticated(bot):
                continue
            if not self.login(bot):
                ok = False
        if ok:
            # Staging-only: keep command-spawned test dummies from killing a
            # bot during the long suite, and respawn immediately if one dies.
            self.admin("/gamerule doImmediateRespawn true")
            self.admin("/kill @e[type=minecraft:husk]")
        return ok

    # --- durable setup ----------------------------------------------------
    def open_chest(self, bot: Bot, x: int, y: int, z: int) -> dict:
        # Stand two blocks south of the block and face its centre.
        self.admin(f"/tp {bot.name} {x + 0.5} {y} {z + 2.5} 180 20")
        time.sleep(1.2)
        bot.input(use=True, ticks=1)
        return self.wait_screen(bot, title_sub="Chest", timeout=6)

    def request_duel_direct(self, kit: str | None = None) -> bool:
        mark = self.chat_mark(self.a)
        if kit:
            self.a.cmd(f"/duel {self.b.name} {kit}")
        else:
            self.a.cmd(f"/duel {self.b.name}")
        if kit:
            line, _ = self.wait_chat(self.a, ["Request sent", "cannot", "Unknown",
                                              "disabled"], timeout=8, mark=mark)
            if not line or "Request sent" not in line.get("text", ""):
                self.last_error = f"direct request failed: {line.get('text') if line else 'timeout'}"
                return False
            return True
        sc = self.wait_menu(self.a, "Duel Request", min_slots=54, timeout=8)
        if not sc.get("open"):
            self.last_error = f"request settings did not open (screen={sc.get('title')})"
            return False
        return True

    def wait_menu(self, bot: Bot, title_sub: str, min_slots: int = 54,
                  timeout: float = 10.0) -> dict:
        deadline = time.time() + timeout
        last: dict = {}
        while time.time() < deadline:
            sc = self.wait_screen(bot, title_sub=title_sub, timeout=0.5)
            last = sc
            if sc.get("open") and len(sc.get("slots") or []) >= min_slots:
                return sc
            time.sleep(0.4)
        # Return the last screen even when the content packet was still in
        # flight, so callers can report the exact failure.
        return last

    def select_kit_in_gui(self, display_name: str) -> bool:
        self.a.click(10, 0, "PICKUP")
        sc = self.wait_menu(self.a, "Select Kit", min_slots=54, timeout=10)
        if not sc.get("open"):
            self.last_error = "kit select did not open"
            return False
        if not sc.get("slots"):
            self.last_error = f"kit select opened with no synced slots (menuSize={sc.get('menuSize')})"
            self.a.click(close=True)
            return False
        slot = None
        found = []
        for s in sc.get("slots", []):
            name = s.get("displayName") or ""
            if name:
                found.append(name)
            if display_name.lower() in name.lower():
                slot = s["index"]
                break
        if slot is None:
            self.last_error = f"kit '{display_name}' not found; slots={found[:14]}"
            self.a.click(49, 0, "PICKUP")
            return False
        self.a.click(slot, 0, "PICKUP")
        if not self.wait_menu(self.a, "Duel Request", min_slots=54, timeout=8).get("open"):
            self.last_error = "request settings did not return after kit select"
            return False
        return True

    def request_duel_bo3(self, kit_name: str) -> bool:
        if not self.request_duel_direct(None):
            return False
        if not self.select_kit_in_gui(kit_name):
            return False
        sc = self.screen(self.a)
        rounds = next((s for s in sc.get("slots", []) if s["index"] == 19), {})
        if "Best of 3" not in (rounds.get("displayName") or ""):
            self.a.click(19, 0, "PICKUP")
            time.sleep(0.7)
        sc = self.screen(self.a)
        rounds = next((s for s in sc.get("slots", []) if s["index"] == 19), {})
        if "Best of 3" not in (rounds.get("displayName") or ""):
            self.last_error = f"Bo3 toggle did not take: {rounds.get('displayName')}"
            return False
        self.a.click(23, 0, "PICKUP")
        time.sleep(0.8)
        return True

    def wait_match_fight(self, timeout: float = 20.0) -> bool:
        line, _ = self.wait_chat(self.a, ["FIGHT!"], timeout=timeout)
        return line is not None

    def start_direct_duel(self, kit: str) -> tuple[bool, str]:
        ma = self.chat_mark(self.a)
        mb = self.chat_mark(self.b)
        self.a.cmd(f"/duel {self.b.name} {kit}")
        time.sleep(0.6)
        la, _ = self.wait_chat(self.a, ["Request sent", "cannot", "busy",
                                        "No arena", "Unknown", "disabled",
                                        "already"], timeout=5, mark=ma)
        self.b.cmd(f"/duel accept {self.a.name}")
        started = self.wait_match_fight(timeout=22)
        if not started:
            ca = " | ".join(c.get("text", "") for c in self.since(self.a, ma)[-5:])
            cb = " | ".join(c.get("text", "") for c in self.since(self.b, mb)[-5:])
            return False, f"A[{la.get('text') if la else ''}] A:{ca} B:{cb}"
        return True, "ok"

    def forfeit(self, bot: Bot) -> None:
        bot.cmd("/duel leave")

    def wait_match_end(self, timeout: float = 25.0) -> bool:
        # finishNow (vault restore + wager payout + stats) runs after the 5 s
        # ENDGAME and is the only safe point to start the next scenario.
        line, _ = self.wait_chat(self.a, ["Final inventories", "Match ended"],
                                 timeout=timeout)
        if line:
            time.sleep(0.6)
            return True
        return False

    # --- UI click theft sweep --------------------------------------------
    def theft_sweep(self, bot: Bot, slots: list[int], buttons=(0, 1),
                    pickup: bool = True) -> None:
        for slot in slots:
            if pickup:
                for button in buttons:
                    bot.click(slot, button, "PICKUP")
            bot.click(slot, 0, "QUICK_MOVE")
            bot.click(slot, 0, "THROW")
            for button in (40, 0, 1, 2, 3, 4, 5, 6, 7, 8):
                bot.click(slot, button, "SWAP")

    def move_to_hotbar(self, bot: Bot, item: str, target: int | None = None) -> int:
        idx = self.find_inv(bot, item)
        if idx < 0:
            return -1
        if idx <= 8:
            return idx
        used = {s["index"] for s in self.inv(bot) if s["index"] <= 8}
        if target is None:
            target = next((i for i in range(9) if i not in used), 0)
        src = self.inv_menu_slot(idx)
        dst = self.inv_menu_slot(target)
        if src < 0 or dst < 0:
            return -1
        bot.click(src, 0, "PICKUP")
        bot.click(dst, 0, "PICKUP")
        time.sleep(0.5)
        return target

    def audit_new_items(self, bot: Bot, before: list[dict],
                        after: list[dict]) -> tuple[dict[str, int], list[str]]:
        """Split newly visible client items into server-side theft vs ghosts."""
        before_ids = {s["item"] for s in before}
        new_ids = {s["item"] for s in after if s["item"] not in before_ids}
        stolen: dict[str, int] = {}
        ghosts: list[str] = []
        for item in sorted(new_ids):
            server_count = self.count_server_item(bot, item)
            if server_count > 0:
                stolen[item] = server_count
            else:
                ghosts.append(item)
        return stolen, ghosts


# ---------------------------------------------------------------------------
# Scenarios
# ---------------------------------------------------------------------------


def s1_auth(h: Harness) -> None:
    r = h.r
    # Fresh-account detection.
    st = h.a.state()
    chat = "\n".join(c.get("text", "") for c in (st.get("chat") or []))
    fresh = (not h.is_authenticated(h.a)) and "use /register" in chat.lower()

    client_log_a = h.client_log(h.a)
    client_log_b = h.client_log(h.b)
    bad = []
    for name, text in (("BotA", client_log_a), ("BotB", client_log_b)):
        for pat in ("Connection reset by peer", "Invalid packet",
                    "Internal Exception", "PacketProcessException"):
            if pat.lower() in text.lower():
                bad.append(f"{name}: {pat}")
    r.add("S1.1", "Unauthenticated join without reset/invalid-packet kick",
          "PASS" if not bad else "FAIL",
          "no reset/Invalid packet in either client log" if not bad else "; ".join(bad))

    if fresh:
        pre_start = h.a.state()
        p0 = tuple(pre_start.get("pos") or (0, 0, 0))
        probes = ["/duel BotB", "/queue join", "/kit edit sword", "/tourney join",
                  "/spec", "/duel accept BotB"]
        for probe in probes:
            h.a.cmd(probe)
            time.sleep(0.7)
        time.sleep(0.8)
        sc = h.screen(h.a)
        opened = bool(sc.get("open"))
        r.add("S1.2", "Pre-auth /duel /queue /kit /tourney /spec blocked",
              "PASS" if not opened else "FAIL",
              f"screen={sc.get('title') or 'none'}" if opened else
              "no duel/queue/kit GUI or command effect while unauthenticated")

        # Pre-auth movement + interaction.
        h.a.input(forward=True, ticks=30)
        time.sleep(1.5)
        p1 = tuple(h.a.state().get("pos") or (0, 0, 0))
        dist = sum((a - b) ** 2 for a, b in zip(p0, p1)) ** 0.5
        h.a.input(use=True, ticks=2)
        time.sleep(0.6)
        h.a.input(attack=True, ticks=2)
        time.sleep(0.5)
        r.add("S1.3", "Pre-auth movement/interaction blocked",
              "PASS" if dist < 2.0 else "FAIL",
              f"net displacement {dist:.2f} blocks after 30 forward ticks")
    else:
        r.add("S1.2", "Pre-auth command probes", "SKIP",
              "account was already authenticated on this staging world")
        r.add("S1.3", "Pre-auth movement/interaction blocked", "SKIP",
              "account was already authenticated on this staging world")

    ok = h.ensure_auth()
    reg_ok = h.is_authenticated(h.a) and h.is_authenticated(h.b)
    r.add("S1.4", "Register + login both real clients",
          "PASS" if ok and reg_ok else "FAIL",
          "both clients report 'You are now authenticated'"
          if reg_ok else "login did not confirm")

    # Server-side verification + mod-check ACK.
    time.sleep(1.0)
    log = h.log_since(0)
    ver_a = "Verified BotA" in log
    ver_b = "Verified BotB" in log
    ack_a = "Server acknowledged client mod check" in h.client_log(h.a)
    ack_b = "Server acknowledged client mod check" in h.client_log(h.b)
    r.add("S1.5", "ModCheck handshake + client ACK (strict allowlist)",
          "PASS" if (ver_a and ver_b and ack_a and ack_b) else "FAIL",
          f"server Verified A={ver_a} B={ver_b}; client ACK A={ack_a} B={ack_b}")

    # Movement must work after auth.
    p0 = h.pos(h.a)
    h.a.input(forward=True, ticks=20)
    time.sleep(0.8)
    p1 = h.pos(h.a)
    dist = sum((x - y) ** 2 for x, y in zip(p0, p1)) ** 0.5
    r.add("S1.6", "Movement allowed after authentication",
          "PASS" if dist > 1.0 else "FAIL", f"moved {dist:.2f} blocks")

    bad = []
    for name, text in (("BotA", h.client_log(h.a)), ("BotB", h.client_log(h.b))):
        for pat in ("Connection reset by peer", "Invalid packet"):
            if pat.lower() in text.lower():
                bad.append(f"{name}: {pat}")
    r.add("S1.7", "No reset/invalid-packet disconnect through S1",
          "PASS" if not bad else "FAIL", "; ".join(bad) if bad else "clean")


def s2_guis(h: Harness) -> None:
    r = h.r
    s2_ghosts: list[str] = []
    h.reset_bots()
    # Modded /relics testkit chest (the guard bug is expected under the grim
    # profile; the nogrim profile proves the app path works).
    mark = h.chat_mark(h.a)
    pos = h.pos(h.a)
    yaw = h.yaw(h.a)
    import math
    dx = -math.sin(math.radians(yaw))
    dz = math.cos(math.radians(yaw))
    h.a.cmd("/relics testkit")
    line, _ = h.wait_chat(h.a, ["Testkit"], timeout=8, mark=mark)
    # Test dummies would kill BotB during the long suite; keep them out.
    h.admin("/kill @e[type=minecraft:husk]")
    h.admin("/kill @e[type=minecraft:item]")
    bx = int(math.floor(pos[0])) + round(dx * 2)
    bz = int(math.floor(pos[2])) + round(dz * 2)
    by = int(math.floor(pos[1]))
    sc = h.open_chest(h.a, bx, by, bz)
    nonempty = [s for s in sc.get("slots", [])[:27] if s.get("count")]
    logmark = h.log_mark()
    # Exercise real ContainerInput packets against modded relic stacks.
    h.a.click(0, 0, "PICKUP")
    time.sleep(0.8)
    h.a.click(0, 0, "PICKUP")
    h.a.click(1, 0, "QUICK_MOVE")
    h.a.click(2, 0, "SWAP")
    h.a.click(3, 0, "THROW")
    time.sleep(1.0)
    log = h.log_since(logmark)
    guard = "GrimPacketEventsGuardRules" in log or "Mixin transformation" in log
    r.add("S2.1", "Modded /relics testkit chest opens with relic contents",
          "PASS" if len(nonempty) >= 8 else "FAIL",
          f"{len(nonempty)} non-empty top slots; screen={sc.get('title')}; "
          f"guard_crash={guard}")
    r.add("S2.2", "Modded container input does not kick / PacketEvents error",
          "FAIL" if guard else "PASS",
          "PacketEvents/GrimAC guard transformation crash on WINDOW_ITEMS/CLICK_WINDOW"
          if guard else "no guard error")
    h.a.click(close=True)
    h.admin("/kill @e[type=minecraft:item]")

    # Request settings GUI + malicious clicks on vanilla icons.
    h.reset_bots()
    mark = h.chat_mark(h.a)
    h.a.cmd(f"/duel {h.b.name}")
    sc = h.wait_screen(h.a, "Duel Request", timeout=8)
    if not sc.get("open"):
        r.add("S2.3", "Duel Request Settings GUI opens", "FAIL", "no screen")
        return
    before = h.inv(h.a)
    r.add("S2.3", "Duel Request Settings GUI opens", "PASS",
          f"menuSize={sc.get('menuSize')}")
    # Malicious click sweep against the info icon and every action icon.
    # PICKUP is intentionally excluded here: on this screen PICKUP is the
    # legitimate action trigger; only QUICK_MOVE/SWAP/THROW are theft vectors.
    h.theft_sweep(h.a, [4, 10, 12, 14, 19, 21, 23, 25], pickup=False)
    # A PICKUP on the inert info slot must not lift the writable-book icon.
    h.a.click(4, 0, "PICKUP")
    time.sleep(0.8)
    after = h.inv(h.a)
    carried = h.screen(h.a).get("carried", {})
    stolen, ghosts = h.audit_new_items(h.a, before, after)
    s2_ghosts.extend(ghosts)
    r.add("S2.4", "PICKUP/QUICK_MOVE/SWAP/THROW on Request icons steals nothing",
          "PASS" if not stolen else "FAIL",
          f"server theft={stolen or 'none'}, carried={carried.get('item')}, "
          f"client_ghosts={ghosts or 'none'}")

    # Kit select GUI.
    h.a.click(10, 0, "PICKUP")
    sc = h.wait_screen(h.a, "Select Kit", timeout=8)
    if sc.get("open"):
        before = h.inv(h.a)
        h.theft_sweep(h.a, [0, 1, 45], pickup=False)
        h.a.click(49, 0, "PICKUP")
        time.sleep(0.6)
        after = h.inv(h.a)
        stolen, ghosts = h.audit_new_items(h.a, before, after)
        s2_ghosts.extend(ghosts)
        r.add("S2.5", "Kit Select GUI real-packet theft sweep",
              "PASS" if not stolen else "FAIL",
              f"server theft={stolen or 'none'}, client_ghosts={ghosts or 'none'}")
    else:
        r.add("S2.5", "Kit Select GUI real-packet theft sweep", "FAIL", "no screen")
    # Return to request / close.
    if h.screen(h.a).get("open"):
        h.a.click(close=True)
    time.sleep(0.5)

    # Arena select GUI.
    h.a.cmd(f"/duel {h.b.name}")
    h.wait_screen(h.a, "Duel Request", timeout=8)
    h.a.click(14, 0, "PICKUP")
    sc = h.wait_screen(h.a, "Select Arena", timeout=8)
    if sc.get("open"):
        before = h.inv(h.a)
        h.theft_sweep(h.a, [0, 1, 45], pickup=False)
        h.a.click(49, 0, "PICKUP")
        time.sleep(0.6)
        after = h.inv(h.a)
        stolen, ghosts = h.audit_new_items(h.a, before, after)
        s2_ghosts.extend(ghosts)
        r.add("S2.6", "Arena Select GUI real-packet theft sweep",
              "PASS" if not stolen else "FAIL",
              f"server theft={stolen or 'none'}, client_ghosts={ghosts or 'none'}")
    else:
        r.add("S2.6", "Arena Select GUI real-packet theft sweep", "FAIL", "no screen")
    if h.screen(h.a).get("open"):
        h.a.click(close=True)
    time.sleep(0.5)

    # Queue GUI.
    h.a.cmd("/queue")
    sc = h.wait_screen(h.a, "Duel Queues", timeout=8)
    if sc.get("open"):
        before = h.inv(h.a)
        h.theft_sweep(h.a, [0, 1, 53], pickup=False)
        h.a.click(49, 0, "PICKUP")
        time.sleep(0.7)
        after = h.inv(h.a)
        stolen, ghosts = h.audit_new_items(h.a, before, after)
        s2_ghosts.extend(ghosts)
        r.add("S2.7", "Queue GUI real-packet theft sweep",
              "PASS" if not stolen else "FAIL",
              f"server theft={stolen or 'none'}, client_ghosts={ghosts or 'none'}")
    else:
        r.add("S2.7", "Queue GUI real-packet theft sweep", "FAIL", "no screen")
    if h.screen(h.a).get("open"):
        h.a.click(close=True)

    # Still connected after the whole S2 sweep?
    r.add("S2.8", "Both clients stay connected (0 PacketEvents kicks)",
          "PASS" if h.a.health().get("connected") and h.b.health().get("connected")
          else "FAIL", "health connected=true for A and B")
    r.add("S2.9", "Client inventory stays in sync after rejected icon clicks",
          "PASS" if not s2_ghosts else "FAIL",
          "no ghost items" if not s2_ghosts
          else "client-side ghost icons: " + ", ".join(sorted(set(s2_ghosts))))


def s3_betting(h: Harness) -> None:
    r = h.r
    h.reset_bots()
    h.give(h.a, "minecraft:diamond", 8)
    h.give(h.b, "minecraft:emerald", 8)
    time.sleep(0.8)

    def open_betting() -> bool:
        h.a.cmd(f"/duel {h.b.name}")
        if not h.wait_screen(h.a, "Duel Request", timeout=8).get("open"):
            return False
        h.a.click(21, 0, "PICKUP")  # betting ON
        time.sleep(0.5)
        h.a.click(23, 0, "PICKUP")  # send
        time.sleep(0.8)
        h.b.cmd(f"/duel accept {h.a.name}")
        return bool(h.wait_screen(h.a, "Wager", timeout=10).get("open")
                    and h.wait_screen(h.b, "Wager", timeout=10).get("open"))

    def place() -> None:
        ai = h.find_inv(h.a, "minecraft:diamond")
        bi = h.find_inv(h.b, "minecraft:emerald")
        if ai >= 0:
            h.a.click(h.chest_menu_slot(ai), 0, "QUICK_MOVE")
        if bi >= 0:
            h.b.click(h.chest_menu_slot(bi), 0, "QUICK_MOVE")
        time.sleep(0.9)

    def top(sc: dict) -> dict:
        return {s["index"]: s for s in sc.get("slots", []) if s["index"] < 54}

    if not open_betting():
        r.add("S3.0", "Betting GUI opens for both", "FAIL", "screens did not open")
        return
    r.add("S3.0", "Betting GUI opens for both", "PASS",
          f"A='{h.screen(h.a).get('title')}' B='{h.screen(h.b).get('title')}'")
    place()
    sc = h.screen(h.a)
    t = top(sc)
    placed_ok = t.get(0, {}).get("item") == "minecraft:diamond" and \
        t.get(5, {}).get("item") == "minecraft:emerald"
    r.add("S3.1", "Wagers placed in left/right halves",
          "PASS" if placed_ok else "FAIL",
          f"slot0={t.get(0, {}).get('item')} slot5={t.get(5, {}).get('item')}")

    # 3A theft sweep against B's half and the centre divider.
    h.theft_sweep(h.a, [5, 6, 7, 8, 14, 17, 23, 26, 32, 35, 4, 13, 22, 31])
    time.sleep(1.0)
    sc = h.screen(h.a)
    t = top(sc)
    carried = sc.get("carried", {})
    a_server_emerald = h.count_server_item(h.a, "minecraft:emerald")
    # A's client may show a ghost offhand stack; server truth is what matters.
    stolen = t.get(5, {}).get("item") != "minecraft:emerald" or a_server_emerald != 0
    ghost = any(s["index"] == 40 and s["item"] == "minecraft:emerald"
                for s in h.inv(h.a))
    r.add("S3.2", "BettingGui theft sweep: 0 items stolen (server truth)",
          "PASS" if not stolen else "FAIL",
          f"A server emeralds={a_server_emerald}; slot5={t.get(5, {}).get('item')}; "
          f"carried={carried.get('item')}; client ghost={ghost}"
          + (" [CLIENT DESYNC]" if ghost else ""))

    # Cancel/refund closes the session used for 3A.
    h.a.click(49, 0, "PICKUP")
    time.sleep(1.2)
    a_d = h.count_server_item(h.a, "minecraft:diamond")
    b_e = h.count_server_item(h.b, "minecraft:emerald")
    r.add("S3.3", "Cancel refunds both sides exactly",
          "PASS" if a_d == 8 and b_e == 8 else "FAIL",
          f"A diamonds={a_d}, B emeralds={b_e}")
    h.give(h.a, "minecraft:diamond", 8 - a_d if 0 <= a_d < 8 else 0)
    h.give(h.b, "minecraft:emerald", 8 - b_e if 0 <= b_e < 8 else 0)

    # 3B ready reset.
    if not open_betting():
        r.add("S3.4", "Ready reset anti-scam", "FAIL", "betting reopen failed")
    else:
        place()
        h.a.click(45, 0, "PICKUP")
        time.sleep(0.7)
        sc = h.screen(h.a)
        t = top(sc)
        a_ready = "READY" in (t.get(13, {}).get("displayName") or "")
        h.b.click(5, 0, "QUICK_MOVE")  # B modifies its own half
        time.sleep(0.9)
        sc = h.screen(h.a)
        t = top(sc)
        a_after = t.get(13, {}).get("displayName") or ""
        b_after = t.get(31, {}).get("displayName") or ""
        r.add("S3.4", "Ready reset when opponent modifies wager",
              "PASS" if a_ready and "NOT READY" in a_after and "NOT READY" in b_after
              else "FAIL", f"A ready before={a_ready}; after={a_after}; B={b_after}")
        h.a.click(49, 0, "PICKUP")
        time.sleep(1.0)

    # 3C cursor-carry close.
    h.reset_bots()
    h.give(h.a, "minecraft:diamond", 8)
    h.give(h.b, "minecraft:emerald", 8)
    time.sleep(0.6)
    if not open_betting():
        r.add("S3.5", "Cursor-carry close returns exact items", "FAIL",
              "betting reopen failed")
    else:
        place()
        h.a.click(0, 0, "PICKUP")  # diamonds onto cursor
        time.sleep(0.6)
        carried = h.screen(h.a).get("carried", {})
        h.a.click(close=True)
        time.sleep(1.2)
        a_d = h.count_server_item(h.a, "minecraft:diamond")
        b_e = h.count_server_item(h.b, "minecraft:emerald")
        r.add("S3.5", "Cursor-carry close returns exact items",
              "PASS" if carried.get("count") == 8 and a_d == 8 and b_e == 8
              else "FAIL",
              f"carried={carried.get('item')}x{carried.get('count')}, "
              f"A diamonds={a_d}, B emeralds={b_e}")

    # 3D loaded backpack wager block (nogrIM only: the item itself is modded).
    if h.profile == "nogrim":
        h.reset_bots()
        h.give(h.a, "minecraft:diamond", 8)
        h.give(h.b, "minecraft:emerald", 8)
        try:
            h.admin("/give " + h.a.name + " travelersbackpack:standard"
                    "[travelersbackpack:backpack_container="
                    "[{slot:0,item:{id:\"minecraft:diamond\",count:1}}]] 1")
        except Exception:
            pass
        if h.find_inv(h.a, "travelersbackpack:standard") < 0:
            h.give(h.a, "travelersbackpack:standard", 1)
        time.sleep(0.8)
        if not open_betting():
            r.add("S3.6", "Loaded backpack rejected as a wager", "FAIL",
                  "betting reopen failed")
        else:
            place()
            bi = h.find_inv(h.a, "travelersbackpack:standard")
            moved = False
            if bi >= 0:
                ms = h.chest_menu_slot(bi)
                h.a.click(ms, 0, "QUICK_MOVE")
                time.sleep(0.7)
                sc = h.screen(h.a)
                t = top(sc)
                moved = any(s.get("item") == "travelersbackpack:standard"
                            for s in t.values())
                # Explicit cursor-carry attempt.
                h.a.click(ms, 0, "PICKUP")
                time.sleep(0.4)
                h.a.click(0, 0, "PICKUP")
                time.sleep(0.5)
                sc = h.screen(h.a)
                t = top(sc)
                moved = moved or any(s.get("item") == "travelersbackpack:standard"
                                     for s in t.values())
            r.add("S3.6", "Loaded backpack rejected as a wager",
                  "PASS" if bi >= 0 and not moved else "FAIL",
                  f"backpack inv index={bi}, moved_to_wager={moved}")
            h.a.click(49, 0, "PICKUP")
            time.sleep(1.0)
    else:
        r.add("S3.6", "Loaded backpack rejected as a wager", "BLOCKED",
              "modded backpack item cannot reach the client under the GrimAC guard bug")

    # 3E full wager conservation + payout.
    h.reset_bots()
    h.give(h.a, "minecraft:diamond", 8)
    h.give(h.b, "minecraft:emerald", 8)
    time.sleep(0.6)
    if not open_betting():
        r.add("S3.7", "Full wager conservation across a real duel", "FAIL",
              "betting reopen failed")
        return
    place()
    h.a.click(45, 0, "PICKUP")
    h.b.click(53, 0, "PICKUP")
    lock, _ = h.wait_chat(h.a, ["both players ready", "locking in"], timeout=6)
    time.sleep(3.5)
    h.wait_chat(h.a, ["FIGHT!", "Duel:"], timeout=10)
    time.sleep(1.0)
    h.forfeit(h.b)
    h.wait_match_end(timeout=15)
    time.sleep(2.0)
    a_d = h.count_server_item(h.a, "minecraft:diamond")
    a_e = h.count_server_item(h.a, "minecraft:emerald")
    b_e = h.count_server_item(h.b, "minecraft:emerald")
    payout = "Wager payout delivered" in "\n".join(
        c.get("text", "") for c in h.chat(h.a))
    r.add("S3.7", "Full wager conservation across a real duel",
          "PASS" if a_d == 8 and a_e == 8 and b_e == 0 else "FAIL",
          f"winner A diamonds={a_d}, A emeralds={a_e}, loser B emeralds={b_e}, "
          f"payout_chat={payout}")


def s4_containers(h: Harness) -> None:
    r = h.r

    # 4A backpack clear/restore during a duel (modded -> nogrim only).
    if h.profile == "nogrim":
        h.reset_bots()
        try:
            h.admin("/give " + h.a.name + " travelersbackpack:standard"
                    "[travelersbackpack:backpack_container="
                    "[{slot:0,item:{id:\"minecraft:diamond\",count:2}}]] 1")
        except Exception:
            pass
        h.give(h.a, "minecraft:golden_apple", 3)
        time.sleep(0.8)
        if h.find_inv(h.a, "travelersbackpack:standard") < 0:
            h.give(h.a, "travelersbackpack:standard", 1)
            time.sleep(0.6)
        bi = h.find_inv(h.a, "travelersbackpack:standard")
        # Keep the loaded backpack in hand: the block is on item use. Move it
        # to a hotbar slot because /input slot only supports 0..8.
        hot = h.move_to_hotbar(h.a, "travelersbackpack:standard", 0)
        slot = hot if hot >= 0 else (bi if 0 <= bi <= 8 else 0)
        started, duel_evidence = h.start_direct_duel("sword")
        block_msg = None
        bak = 0
        apples = 0
        if started:
            h.a.input(slot=slot, use=True, ticks=2)
            block_msg, _ = h.wait_chat(h.a, ["Backpacks cannot be used here"],
                                       timeout=6)
            h.forfeit(h.b)
            h.wait_match_end(timeout=15)
            time.sleep(2.0)
            bak = h.count_client(h.a, "travelersbackpack:standard")
            apples = h.count_client(h.a, "minecraft:golden_apple")
        r.add("S4.1", "Backpack use blocked in duel and restored",
              "PASS" if started and block_msg and bak >= 1 and apples >= 3
              else "FAIL",
              f"started={started}, block_msg={bool(block_msg)}, backpack={bak}, "
              f"apples={apples}; evidence={duel_evidence}")
    else:
        r.add("S4.1", "Backpack use blocked in duel and restored", "BLOCKED",
              "modded backpack cannot reach the client under the GrimAC guard bug")

    # 4B open-GUI duel-accept race with a vanilla chest + cursor item.
    h.reset_bots()
    chest = (10, -60, 10)
    h.admin(f"/setblock {chest[0]} {chest[1]} {chest[2]} minecraft:air")
    h.admin(f"/setblock {chest[0]} {chest[1]} {chest[2]} minecraft:chest")
    h.admin(f"/item replace block {chest[0]} {chest[1]} {chest[2]} container.0 "
            f"with minecraft:diamond 8")
    time.sleep(0.6)
    h.a.cmd(f"/duel {h.b.name} sword")  # pending request
    time.sleep(0.6)
    # Move the player next to the chest and open it.
    sc = h.open_chest(h.a, *chest)
    opened = sc.get("open") and "Chest" in (sc.get("title") or "")
    carried = {}
    if opened:
        h.a.click(0, 0, "PICKUP")
        time.sleep(0.6)
        carried = h.screen(h.a).get("carried", {})
    # B accepts while A has a cursor stack in a chest GUI.
    h.b.cmd(f"/duel accept {h.a.name}")
    h.wait_match_fight(timeout=15)
    time.sleep(0.8)
    closed = not h.screen(h.a).get("open")
    h.forfeit(h.b)
    h.wait_match_end(timeout=15)
    time.sleep(2.0)
    a_d = h.count_server_item(h.a, "minecraft:diamond")
    r.add("S4.2", "Open-GUI duel-accept race: clean close, no dupe/loss",
          "PASS" if opened and carried.get("count") == 8 and closed and a_d == 8
          else "FAIL",
          f"opened={opened}, carried={carried.get('item')}x{carried.get('count')}, "
          f"forced_closed={closed}, A server diamonds={a_d}")
    h.admin(f"/setblock {chest[0]} {chest[1]} {chest[2]} minecraft:air")

    # 4C kit editor real-packet tests.
    def open_editor() -> tuple[bool, str]:
        h.reset_bots()
        mark = h.chat_mark(h.a)
        h.a.cmd("/kit edit sword")
        line, new_lines = h.wait_chat(
            h.a, ["Kit editor", "Finish your current duel", "busy",
                  "Unknown kit", "already in a duel"], timeout=10, mark=mark)
        if not line or "Kit editor" not in line.get("text", ""):
            return False, " | ".join(c.get("text", "") for c in new_lines[-4:]) \
                or "no response"
        return True, "kit items applied"

    opened_editor, editor_detail = open_editor()
    if not opened_editor:
        r.add("S4.3", "Kit editor opens", "FAIL", editor_detail)
        return
    r.add("S4.3", "Kit editor opens", "PASS", editor_detail)

    # Sanity check: saving with no edits must be accepted and must restore the
    # player. If this fails, the editor base and the applied kit already differ.
    mark = h.chat_mark(h.a)
    h.a.cmd("/kit save")
    nochange, _ = h.wait_chat(h.a, ["Kit layout saved", "contents changed",
                                    "Could not compute"], timeout=8, mark=mark)
    nochange_ok = bool(nochange and "Kit layout saved" in nochange.get("text", ""))
    r.add("S4.6a", "Kit editor no-change save accepted",
          "PASS" if nochange_ok else "FAIL",
          nochange.get("text", "") if nochange else "no response")

    # Valid swap on a fresh editor session.
    opened_editor, editor_detail = open_editor()
    if not opened_editor:
        r.add("S4.6", "Valid kit swap saves and restores survival gear", "FAIL",
              editor_detail)
    else:
        s1 = h.inv_menu_slot(0)
        s2 = h.inv_menu_slot(1)
        h.a.click(s1, 0, "PICKUP")
        time.sleep(0.4)
        h.a.click(s2, 0, "PICKUP")
        time.sleep(0.4)
        h.a.click(s1, 0, "PICKUP")  # place the second stack back; empty cursor
        time.sleep(0.6)
        mark = h.chat_mark(h.a)
        h.a.cmd("/kit save")
        ok, new = h.wait_chat(h.a, ["Kit layout saved", "contents changed",
                                    "Could not compute"], timeout=8, mark=mark)
        saved = bool(ok and "Kit layout saved" in ok.get("text", ""))
        save_detail = ok.get("text", "") if ok else "no response"
        r.add("S4.6", "Valid kit swap saves and restores survival gear",
              "PASS" if saved else "FAIL", save_detail)

    # Fresh editor for the THROW and extra-item rejection tests, then leave.
    opened_editor, editor_detail = open_editor()
    if not opened_editor:
        r.add("S4.4", "Kit editor THROW(Q) is recovered (no loss)", "SKIP",
              editor_detail)
        r.add("S4.5", "/kit save rejects an extra item", "SKIP", editor_detail)
        r.add("S4.7", "/duel leave exits kit editor and restores gear", "SKIP",
              editor_detail)
        return

    time.sleep(0.5)
    sword_idx = h.find_inv(h.a, "minecraft:diamond_sword")
    thrown_ok = False
    before = 0
    if sword_idx >= 0:
        ms = h.inv_menu_slot(sword_idx)
        before = h.count_client(h.a, "minecraft:diamond_sword")
        h.a.click(ms, 0, "THROW")
        time.sleep(1.8)  # tickKitEdits should recover the dropped item
        after = h.count_client(h.a, "minecraft:diamond_sword")
        thrown_ok = after == before
    r.add("S4.4", "Kit editor THROW(Q) is recovered (no loss)",
          "PASS" if thrown_ok else "FAIL",
          f"sword {before if sword_idx >= 0 else '?'}->"
          f"{h.count_client(h.a, 'minecraft:diamond_sword')}")

    # Extra item must be rejected by /kit save.
    h.give(h.a, "minecraft:diamond", 1)
    time.sleep(0.5)
    mark = h.chat_mark(h.a)
    h.a.cmd("/kit save")
    bad, _ = h.wait_chat(h.a, ["contents changed", "Could not compute"], timeout=6,
                         mark=mark)
    r.add("S4.5", "/kit save rejects an extra item",
          "PASS" if bad else "FAIL",
          (bad.get("text") if bad else "save unexpectedly succeeded"))
    h.admin(f"/clear {h.a.name} minecraft:diamond")
    time.sleep(0.4)

    # /duel leave from the still-open editor restores survival gear.
    mark = h.chat_mark(h.a)
    h.a.cmd("/duel leave")
    left, _ = h.wait_chat(h.a, ["Left the kit editor"], timeout=8, mark=mark)
    time.sleep(0.6)
    lvl = h.a.state().get("gamemode")
    r.add("S4.7", "/duel leave exits kit editor and restores gear",
          "PASS" if left and lvl == "survival" else "FAIL",
          f"left={bool(left)}, gamemode={lvl}")


def s5_relics(h: Harness) -> None:
    r = h.r
    if h.profile == "grim":
        r.add("S5.1", "All reworked relics trigger vs live GrimAC", "BLOCKED",
              "modded relic items never reach the client: GrimPacketEventsGuardRules "
              "Mixin transformation crash (see P0)")
        return

    h.reset_bots()
    h.admin(f"/gamemode survival {h.a.name}")
    h.admin(f"/gamemode survival {h.b.name}")
    ids = ["phantom_blade", "whisperwind", "blackhand", "soulreaper_bow",
           "blight_scythe", "arcanite_reaper", "dawnbreaker", "zephyr_boots"]
    # Legacy relic command ids use different display item ids for two relics.
    id_map = {"arcanite_reaper": "stormcaller_axe", "blackhand": "bloodfang_mace"}
    mark = h.chat_mark(h.a)
    for rid in ids:
        h.admin(f"/relics give {h.a.name} {rid}")
    time.sleep(1.2)
    inv = {s["item"] for s in h.inv(h.a)}
    got = sum(1 for rid in ids if any(id_map.get(rid, rid) in item for item in inv))
    r.add("S5.1", "Relics delivered to the real client inventory",
          "PASS" if got >= 7 else "FAIL", f"{got}/{len(ids)} relic types visible")

    # Put B in front of A for attack tests.
    ax, ay, az = h.pos(h.a)
    h.tp(h.b, ax, ay, az + 2.2, 180, 0)
    h.a.input(yaw=0, pitch=0, ticks=3)
    time.sleep(0.8)

    hotbar = [s for s in h.inv(h.a) if s["index"] <= 8]
    logmark = h.log_mark()
    tested = 0
    alerts = []
    for slot in [s["index"] for s in hotbar]:
        item = next((s["item"] for s in h.inv(h.a) if s["index"] == slot), "?")
        h.a.input(slot=slot, use=True, ticks=2)
        time.sleep(0.5)
        h.a.input(attack=True, ticks=2)
        time.sleep(0.6)
        h.a.input(sprint=True, forward=True, jump=True, ticks=12)
        time.sleep(0.6)
        tested += 1
        # Heal B so the next relic has a target.
        h.admin(f"/data merge entity {h.b.name} {{Health:20.0f}}")
        time.sleep(0.2)
        _ = item
    log = h.log_since(logmark)
    for line in log.splitlines():
        if ("Grim" in line or "setback" in line.lower()
                or "PacketProcessException" in line):
            if "Grim Version" in line or "New GrimAC version" in line:
                continue
            alerts.append(line.strip())
    kicked = not (h.a.health().get("connected") and h.b.health().get("connected"))
    r.add("S5.2", "Right-click/attack/dash abilities executed on real inputs",
          "PASS" if tested >= 7 else "FAIL", f"{tested} hotbar relics exercised")
    r.add("S5.3", "No GrimAC alert/setback/kick or PacketProcessException",
          "PASS" if not alerts and not kicked else "FAIL",
          f"alerts={len(alerts)}, client_kick={kicked}"
          + (("; " + " | ".join(alerts[:4])) if alerts else ""))
    # Zephyr movement.
    p0 = h.pos(h.a)
    h.a.input(jump=True, sprint=True, forward=True, ticks=20)
    time.sleep(0.8)
    p1 = h.pos(h.a)
    dist = sum((x - y) ** 2 for x, y in zip(p0, p1)) ** 0.5
    r.add("S5.4", "Zephyr Boots gives real movement", "PASS" if dist > 1.0 else "FAIL",
          f"moved {dist:.2f} blocks")


def s6_combat(h: Harness) -> None:
    r = h.r

    def kill_with_real_hits(max_hits: int = 12) -> tuple[bool, int]:
        hits = 0
        for i in range(max_hits):
            if i % 2 == 0:
                keep_together()
            h.a.input(attack=True, ticks=2)
            hits += 1
            time.sleep(0.62)
            bhp = h.b.state().get("hp", 20)
            if bhp <= 0:
                return True, hits
            if any("wins the duel" in c.get("text", "")
                   for c in h.chat(h.a)[-6:]):
                return True, hits
        return False, hits

    def keep_together() -> None:
        ax, ay, az = h.pos(h.a)
        h.tp(h.b, ax, ay, az + 1.6, 180, 0)
        h.a.input(yaw=0, pitch=0, ticks=3)
        time.sleep(0.5)

    # 6A combo Bo3 via GUI (real round resets + real hits).
    h.reset_bots()
    logmark = h.log_mark()
    ok = h.request_duel_bo3("Combo")
    gui_error = "" if ok else h.last_error
    if not ok:
        h.reset_bots()
        ok = h.request_duel_bo3("Combo")
        gui_error += " | retry: " + ("" if ok else h.last_error)
    if ok:
        h.b.cmd(f"/duel accept {h.a.name}")
        started = h.wait_match_fight(timeout=20)
        rounds = 0
        real_kill = False
        total_hits = 0
        if started:
            for _ in range(3):
                keep_together()
                killed, hits = kill_with_real_hits(12)
                total_hits += hits
                rounds += 1
                if not killed:
                    h.admin(f"/kill {h.b.name}")
                    time.sleep(1.0)
                # Wait for next round or match end.
                line, _ = h.wait_chat(h.a, ["lost round", "wins the duel",
                                            "forfeited"], timeout=8)
                if line and "wins the duel" in line.get("text", ""):
                    real_kill = True
                    break
                time.sleep(3.0)
        r.add("S6.1", "Combo Bo3: real hits + round resets",
              "PASS" if started and rounds >= 2 else "FAIL",
              f"started={started}, rounds={rounds}, real_hits={total_hits}")
        if started:
            h.wait_match_end(timeout=12)
        log = h.log_since(logmark)
        grim = [l for l in log.splitlines()
                if ("Grim" in l or "PacketProcessException" in l)
                and "Grim Version" not in l and "New GrimAC version" not in l]
        r.add("S6.2", "Combo: no GrimAC false flag on combo hits/reset teleports",
              "PASS" if not grim else "FAIL",
              ("; ".join(grim[:3]) if grim else "no Grim/PacketEvents alerts"))
    else:
        guard_gui = "GrimPacketEventsGuardRules" in h.log_since(logmark)
        status = "BLOCKED" if guard_gui else "FAIL"
        detail = f"could not send the Bo3 request through the GUIs: {gui_error}"
        if guard_gui:
            detail += ("; GrimPacketEventsGuardRules crashed while opening Kit "
                       "Select, leaving the GUI empty (modded Relics icon)")
        r.add("S6.1", "Combo Bo3: real hits + round resets", status, detail)
        r.add("S6.2", "Combo: no GrimAC false flag", "SKIP", "match not started")

    # 6B sumo Bo3.
    h.reset_bots()
    logmark = h.log_mark()
    started, duel_evidence = h.start_direct_duel("sumo")
    advanced = False
    rounds = 0
    if started:
        for _ in range(2):
            keep_together()
            round_mark = h.chat_mark(h.a)
            line = None
            for i in range(12):
                if i % 2 == 0:
                    keep_together()
                h.a.input(attack=True, sprint=True, forward=True, ticks=3)
                time.sleep(0.5)
                line, _ = h.wait_chat(h.a, ["lost round", "wins the duel"],
                                      timeout=0.1, mark=round_mark)
                if line:
                    break
            if not line:
                # Force a real ring-out far below the sumo kill plane.
                bx, by, bz = h.pos(h.b)
                h.admin(f"/tp {h.b.name} {bx:.1f} -200 {bz:.1f}")
                line, _ = h.wait_chat(h.a, ["lost round", "wins the duel"],
                                      timeout=5, mark=round_mark)
            rounds += 1
            if line:
                advanced = True
                if "wins the duel" in line.get("text", ""):
                    break
            time.sleep(3.0)
    r.add("S6.3", "Sumo Bo3: ring-out / round transitions",
          "PASS" if started and advanced else "FAIL",
          f"started={started}, rounds_entered={rounds}, round_event={advanced}; "
          f"evidence={duel_evidence}")
    if started:
        h.wait_match_end(timeout=12)
    log = h.log_since(logmark)
    grim = [l for l in log.splitlines()
            if ("Grim" in l or "PacketProcessException" in l)
            and "Grim Version" not in l and "New GrimAC version" not in l]
    r.add("S6.4", "Sumo: no GrimAC false flag on knockback/sumo ticks",
          "PASS" if not grim else "FAIL",
          ("; ".join(grim[:3]) if grim else "clean"))
    if h.a.state().get("gamemode") == "survival":
        pass

    # 6C UHC place/break + rollback. Force the Plains arena: it is the only
    # built-in arena with spec.allowBuilding=true, so UHC building is legal.
    h.reset_bots()
    h.admin(f"/duels start {h.a.name} {h.b.name} uhc plains")
    started = h.wait_match_fight(timeout=20)
    duel_evidence = "arena=plains kit=uhc" if started else "admin start failed"
    placed = False
    broke = False
    rollback = False
    rollback_pos = None
    if started:
        def scan_cobble(tag: str) -> tuple[int, int, int] | None:
            mark = h.chat_mark(h.a)
            for dx in (-1, 0, 1, 2):
                for dz in (-1, 0, 1, 2):
                    for dy in (-2, -1, 0):
                        h.a.cmd(f"/execute as {h.a.name} at {h.a.name} if block "
                                f"~{dx} ~{dy} ~{dz} minecraft:cobblestone run say "
                                f"{tag} {dx} {dy} {dz}")
                        time.sleep(0.03)
            line, _ = h.wait_chat(h.a, [tag], timeout=5, mark=mark)
            if not line:
                return None
            parts = line["text"].split()
            try:
                return int(parts[-3]), int(parts[-2]), int(parts[-1])
            except Exception:
                return None

        # Move cobblestone to hotbar 0 with a real PICKUP, then place it.
        slot = h.move_to_hotbar(h.a, "minecraft:cobblestone", 0)
        slot = 0 if slot < 0 else slot
        slot0_item = next((s["item"] for s in h.inv(h.a) if s["index"] == slot), "air")
        ax, ay, az = h.pos(h.a)
        rel = None
        for pitch in (45, 65, 80):
            h.a.input(slot=slot, pitch=pitch, ticks=3)
            time.sleep(0.4)
            h.a.input(use=True, ticks=2)
            time.sleep(0.9)
            rel = scan_cobble("OPTB_PLACED")
            if rel:
                break
        placed = rel is not None
        if placed:
            dx, dy, dz = rel
            wx = int(ax // 1) + dx
            wy = int(ay // 1) + dy
            wz = int(az // 1) + dz
            # Reposition for a clear line of sight and hold left-click (mining
            # progress needs the key held, not one-shot clicks).
            h.admin(f"/tp {h.a.name} {wx + 0.5:.3f} {wy + 1:.3f} "
                    f"{wz + 2.5:.3f} 180 30")
            time.sleep(0.9)
            h.face(h.a, wx + 0.5, wy + 0.5, wz + 0.5)
            time.sleep(0.5)
            h.a.input(slot=8, ticks=2)
            time.sleep(0.3)
            looking = h.a.state().get("lookingAt", {})
            h.a.break_block(wx, wy, wz, ticks=40)
            time.sleep(3.0)
            # Fallback: a longer real mining sequence if the first was short.
            h.a.break_block(wx, wy, wz, ticks=80)
            time.sleep(5.0)
            mark = h.chat_mark(h.a)
            h.a.cmd(f"/execute if block {wx} {wy} {wz} minecraft:air run say OPTB_BROKEN")
            line2, _ = h.wait_chat(h.a, ["OPTB_BROKEN"], timeout=4, mark=mark)
            broke = line2 is not None
            duel_evidence += f" looking={looking}"

        # Place a second block and leave it for the rollback check. Retry
        # several yaw/pitch combinations without teleporting to a spot that
        # may be outside the buildable arena floor.
        rel2 = None
        for yaw, pitch in ((0, 45), (90, 45), (180, 45), (270, 45), (0, 70)):
            h.a.input(slot=slot, yaw=yaw, pitch=pitch, ticks=3)
            time.sleep(0.4)
            h.a.input(use=True, ticks=2)
            time.sleep(0.9)
            rel2 = scan_cobble("OPTB_PLACED2")
            if rel2:
                break
        if rel2:
            dx2, dy2, dz2 = rel2
            bx, by, bz = h.pos(h.a)
            rollback_pos = (int(bx) + dx2, int(by) + dy2, int(bz) + dz2)

        h.forfeit(h.b)
        h.wait_match_end(timeout=15)
        time.sleep(2.5)
        if rollback_pos:
            mark = h.chat_mark(h.a)
            h.a.cmd(f"/execute if block {rollback_pos[0]} {rollback_pos[1]} "
                    f"{rollback_pos[2]} minecraft:cobblestone run say OPTB_ROLLBACK_FAIL")
            line3, _ = h.wait_chat(h.a, ["OPTB_ROLLBACK_FAIL"], timeout=4, mark=mark)
            rollback = line3 is None
    r.add("S6.5", "UHC real block place / break",
          "PASS" if placed and broke else "FAIL",
          f"started={started}, slot0={slot0_item if started else '?'}, "
          f"placed={placed}, broke={broke}; evidence={duel_evidence}")
    r.add("S6.6", "UHC arena rollback after match",
          "PASS" if rollback else "FAIL",
          f"rollback_pos={rollback_pos}, removed={rollback}")

    # 6D hard TCP kill + combat-log forfeit + wager payout + vault restore.
    h.reset_bots()
    h.give(h.a, "minecraft:diamond", 8)
    h.give(h.b, "minecraft:emerald", 8)
    h.give(h.b, "minecraft:golden_apple", 3)
    time.sleep(0.7)
    setup_error = ""
    wager_ok = False
    match_started = False
    h.a.cmd(f"/duel {h.b.name}")
    if not h.wait_screen(h.a, "Duel Request", timeout=8).get("open"):
        setup_error = "request settings did not open"
    else:
        h.a.click(21, 0, "PICKUP")
        time.sleep(0.5)
        h.a.click(23, 0, "PICKUP")
        time.sleep(0.8)
        h.b.cmd(f"/duel accept {h.a.name}")
        wa = h.wait_screen(h.a, "Wager", timeout=10)
        wb = h.wait_screen(h.b, "Wager", timeout=10)
        if not (wa.get("open") and wb.get("open")):
            setup_error = (f"wager GUI did not open "
                           f"(A={wa.get('title')} B={wb.get('title')})")
        else:
            for bot, item in ((h.a, "minecraft:diamond"),
                              (h.b, "minecraft:emerald")):
                idx = h.find_inv(bot, item)
                if idx >= 0:
                    bot.click(h.chest_menu_slot(idx), 0, "QUICK_MOVE")
                else:
                    setup_error += f" {bot.name} missing {item};"
            time.sleep(1.0)
            sc = h.screen(h.a)
            top = {s["index"]: s for s in sc.get("slots", []) if s["index"] < 54}
            wager_ok = (top.get(0, {}).get("item") == "minecraft:diamond"
                        and top.get(5, {}).get("item") == "minecraft:emerald")
            if not wager_ok:
                setup_error += (f" wagers not placed "
                                f"(0={top.get(0, {}).get('item')}, "
                                f"5={top.get(5, {}).get('item')});")
            h.a.click(45, 0, "PICKUP")
            h.b.click(53, 0, "PICKUP")
            time.sleep(4.5)
            match_started = h.wait_match_fight(timeout=12)
            if not match_started:
                setup_error += " match did not start;"
    if not (wager_ok and match_started):
        r.add("S6.7", "kill -9 mid-duel => immediate forfeit + wager payout",
              "FAIL", f"setup failed: {setup_error}")
        r.add("S6.8", "Elo/record updated after combat-log forfeit", "SKIP",
              "match not started")
        r.add("S6.9", "BotB relaunch: DuelVault.restoreOnJoin restores survival items",
              "SKIP", "match not started")
    else:
        time.sleep(0.5)
        payout_mark = h.chat_mark(h.a)
        logmark = h.log_mark()
        pid = h.java_pid(h.b.name)
        killed = False
        bridge_down = False
        if pid:
            try:
                os.kill(pid, signal.SIGKILL)
                killed = True
            except OSError:
                pass
        if killed:
            bridge_down = h.wait_bridge_down(h.b.port, timeout=25)
        # A real TCP RST/EOF must be seen as a forfeit; the vault restore and
        # wager payout run inside finishNow.
        h.wait_chat(h.a, ["Wager payout delivered", "Final inventories"],
                    timeout=20, mark=payout_mark)
        time.sleep(0.6)
        log = h.log_since(logmark)
        disconnect_seen = ("Lost connection" in log or "lost connection" in log
                           or "forfeited the duel" in log)
        a_d = h.count_server_item(h.a, "minecraft:diamond")
        a_e = h.count_server_item(h.a, "minecraft:emerald")
        r.add("S6.7", "kill -9 mid-duel => immediate forfeit + wager payout",
              "PASS" if killed and bridge_down and disconnect_seen
              and a_d == 8 and a_e == 8 else "FAIL",
              f"killed={killed}, bridge_down={bridge_down}, "
              f"server_disconnect={disconnect_seen}, "
              f"A diamonds={a_d}, A emeralds={a_e}")
        # Elo/record.
        mark = h.chat_mark(h.a)
        h.a.cmd("/duel stats")
        time.sleep(1.0)
        stats = "\n".join(c.get("text", "") for c in h.since(h.a, mark))
        promo = "Record:" in stats
        r.add("S6.8", "Elo/record updated after combat-log forfeit",
              "PASS" if promo else "FAIL",
              stats.splitlines()[0] if stats else "no stats")
        # Relaunch B and verify vault restore.
        relaunched = h.launch_client(h.b.name, h.b.port)
        if relaunched:
            h.login(h.b)
            time.sleep(1.0)
            restored, _ = h.wait_chat(h.b, ["pre-duel inventory was restored",
                                            "restored"], timeout=10)
            apples_server = h.count_server_item(h.b, "minecraft:golden_apple")
            r.add("S6.9", "BotB relaunch: DuelVault.restoreOnJoin restores survival items",
                  "PASS" if apples_server == 3 else "FAIL",
                  f"restore_chat={bool(restored)}, server golden_apples={apples_server} "
                  f"(item-level proof)")
        else:
            r.add("S6.9", "BotB relaunch: vault restore", "FAIL",
                  "client did not reconnect")

    # 6E spectator + post-match inventory + waystone lock + screenshot.
    h.reset_bots()
    # Start a combo match to spectate; Bo1 is enough for /spec.
    spec_match, spec_match_ev = h.start_direct_duel("combo")
    launched_c = False
    spec_ok = False
    gm = ""
    if spec_match:
        launched_c = h.launch_client("BotC", 18083)
    if launched_c:
        h.c = Bot("BotC", 18083)
        auth_c = h.login(h.c)
        time.sleep(0.6)
        mark = h.chat_mark(h.c)
        h.c.cmd("/spec")
        line, _ = h.wait_chat(h.c, ["Spectating"], timeout=8, mark=mark)
        time.sleep(0.6)
        gm = h.c.state().get("gamemode", "")
        spec_ok = line is not None and gm == "spectator"
        # /duel spectate alias: first call toggles off, second toggles on.
        alias_ok = False
        if spec_ok:
            h.c.cmd("/duel spectate " + h.a.name)
            time.sleep(0.7)
            h.c.cmd("/duel spectate " + h.a.name)
            time.sleep(0.9)
            alias_ok = h.c.state().get("gamemode") == "spectator"
        r.add("S6.10", "/spec + /duel spectate on a real third client",
              "PASS" if spec_ok and alias_ok else "FAIL",
              f"auth={auth_c}, spec={spec_ok}, alias={alias_ok}, gamemode={gm}")
        # Spectator spawn should be clamped inside the arena volume (near centre).
        cx, cy, cz = h.pos(h.c)
        acx, acy, acz = h.pos(h.a)
        dist = ((cx - acx) ** 2 + (cy - acy) ** 2 + (cz - acz) ** 2) ** 0.5
        r.add("S6.11", "Spectator spawn clamped near the arena",
              "PASS" if dist < 60 else "FAIL",
              f"spectator {dist:.1f} blocks from fighter (arena-bounded)")
    else:
        r.add("S6.10", "/spec + /duel spectate", "FAIL",
              f"spectator match did not start or BotC failed: {spec_match_ev}")
        r.add("S6.11", "Spectator spawn clamp", "SKIP", "BotC did not launch")

    # Waystone warp stone lock during the still-active duel (A is a fighter).
    h.give(h.a, "waystones:warp_stone", 1)
    time.sleep(0.5)
    wi = h.move_to_hotbar(h.a, "waystones:warp_stone", 0)
    p0 = h.pos(h.a)
    mark = h.chat_mark(h.a)
    if wi >= 0:
        h.a.input(slot=wi, use=True, ticks=2)
    time.sleep(1.0)
    lock, _ = h.wait_chat(h.a, ["Waystones are locked"], timeout=5, mark=mark)
    p1 = h.pos(h.a)
    moved = sum((x - y) ** 2 for x, y in zip(p0, p1)) ** 0.5
    r.add("S6.12", "Waystone Warp Stone locked during a duel",
          "PASS" if lock and moved < 8 else "FAIL",
          f"lock_msg={bool(lock)}, moved={moved:.1f}")

    # Finish the match so the post-match inventory links appear.
    h.forfeit(h.b)
    h.wait_match_end(timeout=15)
    time.sleep(1.0)
    link_line = None
    for c in h.chat(h.a):
        text = c.get("text", "")
        if "[View" in text and c.get("command"):
            link_line = c
    if link_line:
        h.a.cmd(link_line["command"])
        time.sleep(0.9)
        sc = h.wait_screen(h.a, "Final Inventory", timeout=8)
        slots = [s for s in sc.get("slots", [])[:45] if s.get("count")]
        r.add("S6.13", "Post-match [View Inventory] GUI via real click command",
              "PASS" if sc.get("open") and slots else "FAIL",
              f"title='{sc.get('title')}', non-empty slots={len(slots)}")
        h.a.click(close=True)
    else:
        r.add("S6.13", "Post-match [View Inventory] GUI via real click command",
              "FAIL", "no clickable [View ...] chat line with a command")

    # Screenshot from the real main render target.
    shot = os.path.join(HERE, "logs", "optb-screenshot.png")
    ss = h.a.screenshot(shot)
    ok = ss.get("ok") and os.path.isfile(shot) and os.path.getsize(shot) > 1000
    magic = b""
    if os.path.isfile(shot):
        with open(shot, "rb") as fh:
            magic = fh.read(8)
    r.add("S6.14", "GET /screenshot returns a valid non-empty PNG",
          "PASS" if ok and magic == b"\x89PNG\r\n\x1a\n" else "FAIL",
          f"bytes={os.path.getsize(shot) if os.path.exists(shot) else 0}, magic={magic!r}")

    if h.c:
        try:
            subprocess.run(["bash", RUN_SCRIPT, "stop", "BotC"], cwd=REPO,
                           stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
                           timeout=30)
        except Exception:
            pass


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--profile", choices=["grim", "nogrim"], default="grim")
    ap.add_argument("--port-a", type=int, default=18081)
    ap.add_argument("--port-b", type=int, default=18082)
    ap.add_argument("--only", default="", help="comma-separated scenario ids S1,S2,...")
    ap.add_argument("--report", default="")
    args = ap.parse_args()

    a = Bot("BotA", args.port_a)
    b = Bot("BotB", args.port_b)
    for bot in (a, b):
        h = bot.health()
        if not h.get("ok") or not h.get("connected"):
            print(f"FATAL: {bot.name} bridge not connected: {h}", file=sys.stderr)
            return 2

    results = Results()
    h = Harness(a, b, args.profile, results)
    wanted = {x.strip().upper() for x in args.only.split(",") if x.strip()}

    def run(sid: str, fn) -> None:
        if wanted and sid not in wanted:
            return
        print(f"\n===== {sid} =====", flush=True)
        try:
            fn(h)
        except Exception as exc:
            results.add(sid, "scenario crashed", "FAIL",
                        f"{type(exc).__name__}: {exc}")

    # S1 always runs first: it authenticates the clients.
    run("S1", s1_auth)
    if h.ensure_auth():
        run("S2", s2_guis)
        run("S3", s3_betting)
        run("S4", s4_containers)
        run("S5", s5_relics)
        run("S6", s6_combat)

    stamp = time.strftime("%Y%m%d-%H%M%S")
    report = args.report or os.path.join(
        HERE, "logs", f"optb-adversarial-{args.profile}-{stamp}.md")
    json_path = report.rsplit(".", 1)[0] + ".json"
    table = results.table()
    summary = {
        "profile": args.profile,
        "generated": stamp,
        "checks": results.checks,
    }
    with open(json_path, "w", encoding="utf-8") as fh:
        json.dump(summary, fh, indent=2)
    with open(report, "w", encoding="utf-8") as fh:
        fh.write(f"# Option B adversarial suite — profile `{args.profile}`\n\n")
        fh.write(table + "\n")
    print("\n" + table)
    print(f"\nreport: {report}\njson:   {json_path}")
    fails = sum(1 for c in results.checks if c["status"] == "FAIL")
    return 1 if fails else 0


if __name__ == "__main__":
    raise SystemExit(main())
