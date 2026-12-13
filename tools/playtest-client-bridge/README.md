# Relicbound — Dev-Only Headless Playtest Client Bridge

Option B of the 26.2 playtest fabric: a tiny **client-only** Fabric mod that
exposes a loopback JSON bridge plus a headless Xvfb launcher and a stdlib-only
Python CLI. It lets scripted bots drive real Minecraft clients against the
disposable staging server (`127.0.0.1:25575`) — movement, look, hotbar, chat,
container clicks, screenshots and state snapshots.

> **Staging only. Never production.**
> This mod gives any local process full control of the client (inputs, inventory
> clicks, chat/commands, screenshots). It must **never** be copied into
> `server/mods/`, `pack/`, `dist/`, `client-allowlist-sha256.tsv`, or
> `relicbound.json`, and its id (`relicbound_playtest_bridge`) must never appear in
> a shipped `.mrpack`. It is isolated under `tools/playtest-client-bridge/` on
> purpose.

## Layout

```
tools/playtest-client-bridge/
├── build-bridge.sh                      # direct javac build (no Gradle daemon)
├── run-headless-client.sh               # xvfb-run launcher with PID/log management
├── bot_cli.py                           # stdlib-only HTTP CLI
├── src/main/resources/fabric.mod.json   # id relicbound_playtest_bridge, environment client
└── src/main/java/com/relicbound/playtest/
    ├── PlaytestClientBridgeMod.java     # no-op unless -Drelicbound.playtest.bridgePort=<port>
    ├── BridgeHttpServer.java            # loopback HTTP + render-thread marshalling
    └── ChatLog.java                     # bounded 60-line chat buffer
```

## RAM / CPU budget

| Process                         | Heap    | Notes                                   |
|---------------------------------|---------|-----------------------------------------|
| Each headless client            | `-Xmx2G`| Budget ~1.5–2 GiB RSS + llvmpipe CPU    |
| Staging server                  | `-Xmx2G`| Same server used by the Carpet playtest |
| 3 bots + server (rough total)   | —       | ~8 GiB RAM, software GL is CPU-hungry   |

The launcher defaults to `-Xmx2G` (`CLIENT_MEMORY=2G`). Reduce the render window
(1280×720 by default) if you need more clients per host.

## Host prerequisites (read-only check)

```bash
which xvfb-run Xvfb glxinfo java javac
ldconfig -p | grep -iE 'GL|EGL|vulkan|osmesa|swrast'
```

Required OS packages when missing:

- `xvfb` — provides both `Xvfb` and `xvfb-run` (plus `xauth`, usually pulled in)
- Mesa software GL: `libgl1-mesa-dri`, `libglx-mesa0`, `libegl-mesa0`,
  `mesa-vulkan-drivers` (for `llvmpipe` / `LIBGL_ALWAYS_SOFTWARE=1`)

This script **never** runs `sudo` or installs anything. If `xvfb-run` is missing,
install it yourself (for Debian/Ubuntu: `sudo apt-get install xvfb`).

The launcher also needs the Loom asset cache (`assets/indexes/26.2-32.json`).
Set `MC_ASSETS_DIR=/path/to/assets` if your assets live elsewhere.

## Build (no Gradle)

```bash
bash tools/playtest-client-bridge/build-bridge.sh
```

The script compiles with plain `javac --release 25` against the already-cached
Minecraft 26.2 merged jar, Fabric Loader, Fabric API module jars, Gson and
authlib under `~/.gradle/caches/`, then packages:

```
tools/playtest-client-bridge/build/playtest-client-bridge.jar
```

It validates that the jar contains `fabric.mod.json` and
`PlaytestClientBridgeMod.class`. No Gradle daemon is started.

## Launch a headless client

```bash
# start BotA on bridge port 25601 against 127.0.0.1:25575
bash tools/playtest-client-bridge/run-headless-client.sh BotA 25601

# status / stop
bash tools/playtest-client-bridge/run-headless-client.sh status BotA
bash tools/playtest-client-bridge/run-headless-client.sh stop BotA
```

The launcher uses:

- `xvfb-run -a -s "-screen 0 1280x720x24"`
- `LIBGL_ALWAYS_SOFTWARE=1`, `GALLIUM_DRIVER=llvmpipe`
- `-Drelicbound.playtest.bridgePort=<port>`
- `--quickPlayMultiplayer 127.0.0.1:25575`
- offline `--username <name>`
- a per-client game dir (`run/<name>/`), log (`logs/<name>.log`) and PID file
  (`run/<name>.pid`)

The staging server must allow offline usernames (`online-mode=false`).

## Drive the client

```bash
python3 tools/playtest-client-bridge/bot_cli.py --port 25601 health
python3 tools/playtest-client-bridge/bot_cli.py --port 25601 state
python3 tools/playtest-client-bridge/bot_cli.py --port 25601 cmd '/duel BotB'
python3 tools/playtest-client-bridge/bot_cli.py --port 25601 click --slot 11 --button 0 --click-type PICKUP
python3 tools/playtest-client-bridge/bot_cli.py --port 25601 input --forward --sprint --ticks 20 --yaw 90
python3 tools/playtest-client-bridge/bot_cli.py --port 25601 screenshot --path /tmp/bot.png
```

All commands print JSON; the process exits non-zero when the bridge returns
`{"ok": false}` (transport errors included).

## HTTP API

The server binds **only** to `127.0.0.1:<bridgePort>`. Game-state work is
marshalled onto the client render thread with
`Minecraft.getInstance().execute(...)` and bounded by a 3 s `CompletableFuture`
timeout (HTTP 504 on timeout).

| Method | Path         | Description |
|--------|--------------|-------------|
| GET    | `/health`    | `{ok, playerName, connected, screenClass}` |
| GET    | `/state`     | `{connected, playerName, uuid, hp, maxHp, food, gamemode, pos, yaw, pitch, selectedSlot, inventory[41], screen{...}, chat[60], nearbyPlayers[]}` |
| POST   | `/chat`      | `{"text":"..."}` → `sendCommand` when it starts with `/`, else `sendChat` |
| POST   | `/gui/click` | `{"slot":11,"button":0,"clickType":"PICKUP|QUICK_MOVE|SWAP|THROW","close":false}` → `handleContainerInput` / `closeContainer` |
| POST   | `/input`     | `{forward,back,left,right,jump,sprint,sneak,attack,use,yaw,pitch,slot,ticks}` applied on `ClientTickEvents.START_CLIENT_TICK` |
| GET    | `/screenshot`| `?path=/tmp/bot.png` → saves a PNG via the MC `Screenshot` API |

Inventory entries are `{index, item, count, displayName, lore[]}`. Open-container
slots use the same shape. Chat lines are `{time, type, text}` with `type` of
`chat` or `game`, rolling last-60.

## Notes

- `-Drelicbound.playtest.bridgePort` unset (or `<= 0`) → the mod is a complete no-op.
- The bridge is client-only (`"environment": "client"`); the dedicated server
  never loads it.
- `attack` / `use` are injected as real mouse clicks; movement/sprint/sneak go
  through the vanilla `KeyMapping` state so normal client physics apply.
- Screenshots are captured from the real main render target, so they include the
  HUD and any open screen.
