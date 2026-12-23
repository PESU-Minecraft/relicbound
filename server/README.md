# PESU MC S4 — Relicbound Fabric 26.2 server bundle

This folder contains the tracked server configs, scripts, manifests and parkour
regions. Run one setup command to turn it into a complete, self-contained server
with the Fabric runtime, vanilla server jar, verified mods, generated world and
preloaded parkour dimension.

## Quick start

Requires **Java 25** on `PATH` (or `JAVA_BIN=/path/to/java25/bin/java`), `curl`,
`sha512sum`, and `tar`. From the repo checkout (or a copied server bundle with
`relicbound-1.0.0.jar` available):

```bash
cd chaos-protocol-26.2/server
./setup-server.sh
./start.sh
```

`setup-server.sh` is interactive and prompts for:

1. **Server bind IP** — default `127.0.0.1` (local only). Use `0.0.0.0` to bind
   all interfaces, or a specific interface IP.
2. **Minecraft port** — default `25565`.
3. **Voice-chat host** — the public IP/domain clients connect to for Simple
   Voice Chat; default `127.0.0.1`.
4. **Voice-chat UDP port** — default `24454`.
5. **Minecraft EULA** acceptance (`https://aka.ms/MinecraftEULA`).

Then it automatically:

- checks Java 25 and required tools;
- downloads the SHA-512-pinned Fabric installer `1.1.2` and installs Fabric
  `0.20.1` for Minecraft `26.2` plus the vanilla `server.jar`;
- downloads and SHA-512-verifies every server mod from `mods-manifest.tsv`
  using `sync-mods.sh`;
- fills the bind IP/ports and voice-chat config, writes `eula.txt`, and ensures
  `ops.json` / `whitelist.json` exist;
- runs `preflight-world.sh`;
- on first setup, boots once to generate `world/`, applies the starter
  20,000-block world border, stops, installs the preloaded parkour dimension,
  and re-runs preflight against the world.

At the end it offers to start the server immediately (or run `./start.sh`).
For non-interactive/automated setup, pass `--non-interactive --accept-eula` and
optionally `--bind-ip`, `--port`, `--voice-host`, `--voice-port`,
`--skip-first-boot`, `--start`/`--no-start`. See `./setup-server.sh --help`.

> **Deploying outside a repo checkout:** copy this folder and place
> `dist/relicbound-1.0.0.jar` in it or in `mods/`, or pass
> `RELICBOUND_JAR=/path/to/relicbound-1.0.0.jar`. Runtime files (Fabric
> libraries, mods, world, auth/account databases, logs, backups) stay local and
> are gitignored; never commit them.

## Updating an existing server (mods and generated default tab style)

To update only the server mods, ModCheck hash metadata, and the generated
default Styled Player List tab style on an existing server — without changing
settings, configs, world, ops/whitelist, EasyAuth or disabled-mod state — from
a clone of the repo:

```bash
./server/update-server.sh
# or target a separate live server folder:
./server/update-server.sh --target /path/to/server-folder
```

Stop the server first, run the script, then start it with your own launcher or
panel. For a Crafty Controller server, stop it in Crafty, run this from your
repo clone with `--target /path/to/crafty/server/folder`, then start it in
Crafty again. The script fetches the latest `origin/main` commit into Git
objects (without touching your working-tree settings), downloads/verifies the
new jar and server mods via `sync-mods.sh`, updates
`config/relicbound.json` **only** for `allowedJarHashes`, keeps
`mods-disabled/` jars disabled, and replaces the generated
`config/styledplayerlist/styles/default.json` only while it still advertises
the mod name (`Styled Player List`); custom headers are preserved. `--local`,
`--branch`, `--source` and `--dry-run` are available; see `--help`.

## Required edits before first launch

If you launch manually instead of using `setup-server.sh`, you **must** edit
these placeholders first (the script does this for you during setup):

1. `server.properties`
   - `server-ip=YOUR_SERVER_IP_HERE` — replace with the IP/interface to bind
     (for a VPS use its public/private IPv4; `0.0.0.0` binds all interfaces).
   - `server-port=25565` — change if you want a different game port.
2. `config/voicechat/voicechat-server.properties`
   - `bind_address=YOUR_SERVER_IP_HERE` — replace with the bind IP/interface, or
     `*` to bind all interfaces.
   - `voice_host=YOUR_SERVER_IP_HERE` — replace with the public IP or hostname
     clients should use for Simple Voice Chat (for local testing,
     `127.0.0.1`).
   - Voice chat uses UDP port `24454` by default (`port=24454`).

The placeholders are intentionally invalid; `run-server.sh` refuses to launch
until they are replaced. Never reuse the original live-server IP in the
committed templates.

## Launch, console and stop

```bash
./start.sh
# or: ./run-server.sh
```

Memory defaults to `-Xms6G -Xmx8G`; override if needed:

```bash
XMS=4G XMX=6G ./start.sh
```

The launcher exposes a console FIFO at `server/server.in`:

```bash
printf 'list\n' >> server/server.in
printf 'stop\n' >> server/server.in
```

On a production host, copy the bundle to `/srv/minecraft/pesu-mc-s4` and install
`pesu-mc-s4.service` (see `docs/SERVER_OPS.md` and `docs/LAUNCH_CHECKLIST.md`).

## What is in the repo vs. generated locally

Tracked in git: configs, `defaultconfigs/`, manifests, `server-icon.png`, helper
scripts (`setup-server.sh`, `start.sh`, `run-server.sh`, `sync-mods.sh`,
`preflight-world.sh`, `install-parkour-dimension.sh`, `backup.sh`,
`quiesce-backup.sh`, `restore-drill.sh`), parkour regions, the systemd template
and the LuckPerms group template.

Generated/downloaded locally by `setup-server.sh` (ignored by git):
`fabric-server-launch.jar`, `server.jar`, `libraries/`, `versions/`, `.fabric/`,
`mods/`, `mods-disabled/`, `world/`, `eula.txt`, `EasyAuth/`, `sdlinkstorage/`,
player caches/bans, `logs/`, `cache/`, `crash-reports/`, `backups/`, and the
`setup-first-boot.log` / `.setup-cache/` files.
