# Relicbound — Server Operations

Production server notes for **Minecraft 26.2 / Fabric / Java 25**.

The dev server lives in `run/`; this document and the `server/` directory describe the
production bundle. `run/config/relicbound.json` is owned by workstream A2 — the
production copy is `server/config/relicbound.json`.

## Status at a glance

| Item | State |
| --- | --- |
| Server mod set | **Complete** — 97 jars (88 base + 9 S4 server-only additions), every jar verified against `server/mods-manifest.tsv` (SHA-512); Chunky is server-only and upgraded to `1.5.116` |
| Fabric API | `0.161.1+26.2` |
| Launch mode | **Mode B** — `online-mode=false`, `enforce-secure-profile=false`, `white-list=false`, `enforce-whitelist=false`; EasyAuth is the password gate; whitelist is off by default and optional |
| Client mod check | **Option A**: `strictWhitelistMode=false` (intentionally kept because students may add client mods), core JAR integrity (`requireCoreJarIntegrity=true`, the 5 `requiredCoreModIds` + pinned core JAR hashes) + always-on `blockedModIds` + `[ModCheck] AUDIT` logging; EasyAuth/whitelist/GrimAC/Ledger remain. 159 mod IDs + 78 JAR SHA-256 hashes ship for the optional `strictWhitelistMode=true` exact-pack mode, matching the 77 mods in `pack/extracted/modrinth.index.json` plus the Relicbound override; **Chunky is not in the client allowlist or pack**; **AmbientSounds stays in the base pack** (client-optional, do not remove) |
| Performance / crash safety | Krypton, C2ME, VMP, ScalableLux, ServerCore, Neruina (+ Configurable), Get It Together Drops, Let Me Despawn (+ Almanac), Fabric Per-Player Spawns, Debugify, Ksyxis, AchievementOptimizer, Structure Layout Optimizer (+ ResourcefulConfig), Entity View Distance, CrashExploitFixer, RecipeCooldown, Quick Pack, Disconnect Packet Fix, RailOptimization. Parity-oriented defaults; accepted minor behavior/startup trade-offs are listed under "Parity-focused defaults" below |
| GrimAC | **Fabric 26.2 build exists and is included** (`2.3.75-078259b`), optional defence-in-depth; bundled Fabric jar lacks `sqlite-jdbc`, so `config/GrimAC/database.yml` keeps `database.enabled: false` with display tag `server-name: PESU-MC-S4` and persistent `/grim history` unavailable; Day-1 `config/GrimAC/punishments.yml` is alert-heavy, never auto-bans, and only `BadPackets` kicks at `80:40` while `Simulation`/`Reach`/`Hitboxes`/`Misc` are alert/log-only with deduplicated log intervals; staff review live `/grim alerts`, `grep -i grim logs/latest.log`, and Ledger rollback/audit; shipped `config/GrimAC/config.yml` sets `alerts.print-to-console: false` and `check-for-updates: false`; PacketEvents modded-item guard lives in the mod so `/relics testkit` items do not trip checks |
| EasyAuth | Included, server-side only, **required for Mode B**; hardened `session-timeout=0`, 5 login tries, 120s kick timeout, 8-character password floor, username-spoof checks, NAT-safe `ip-limit` (250 accounts/IP, 110 concurrent sessions/IP), single custom-packet allowlist; SQLite DB at `EasyAuth/easyauth.db` |
| Discord | **Simple Discord Link 3.4.5 + CraterLib 26.2-3.1.3**, shipped **disabled** (`enabled = false`, blank token/webhooks/channel IDs); plus Relicbound's **built-in event webhook** (`discordEventWebhookEnabled: false`, `discordEventWebhookUrl: ""` in `config/relicbound.json`) — strictly off by default, no Discord API traffic until an admin opts in |
| Permissions / skins / QoL | LuckPerms (paste-ready groups in `config/luckperms/setup-groups.txt`), Skin Restorer, InvRestore, No Portals, Locator Bar Removed, Sparse Structures, Styled Player List, Voice Chat Interaction, AudioPlayer, Players Drop Heads, RightClickHarvest, Trade Cycling, Universal Shops, Image2Map, Sit! |
| Chunky | Server-only `Chunky-Fabric-1.5.116.jar`; pre-gen commands in §8; initial border is **20,000 blocks across** (`worldborder set 20000`, ±10,000 radius); optional later expansion via `worldborder set <diameter> 600` |
| systemd | `server/pesu-mc-s4.service` — Java 25 Generational ZGC (`-Xms16G -Xmx16G -XX:SoftMaxHeapSize=14G`, `-XX:+UseZGC`, `-XX:+UseCompactObjectHeaders`, `-XX:+AlwaysPreTouch`, `-XX:+UseTransparentHugePages`, `-XX:ConcGCThreads=2`) sized for the `pesumc.top` 8 vCPU / 64 GB host, `MALLOC_ARENA_MAX=2`, `User=minecraft`, journald, graceful SIGINT stop |
| Backups | `server/backup.sh`: world + configs + `EasyAuth/easyauth.db` + `mods/luckperms/luckperms-h2-v2.mv.db`, right-sized for the **100 GB total disk**: configurable `KEEP` (default **3**), built-in `MIN_FREE_MB=5120` (5 GB free-space floor), tar-listing verification + `.sha256` sidecar, lock + log, cron-friendly; `server/quiesce-backup.sh` live wrapper (systemd stop/start, `QUIESCE_CMD`/`RESUME_CMD`, or console FIFO `save-off`/`save-all flush`/`save-on`; no RCON), `server/restore-drill.sh` isolated restore check, `server/preflight-world.sh` launch readiness; 8-hourly/daily cron + daily off-host example in `docs/LAUNCH_CHECKLIST.md` |

## `pesumc.top` Production Profile & Crafty Controller Command

The live production server at **`https://pesumc.top/`** is a Google Cloud C4D host:

| Spec | Value |
| --- | --- |
| Cloud / machine type | Google Cloud Platform C4D — `c4d-highmem-8` |
| CPU | **8 vCPUs** — AMD Turin EPYC 9B (Zen 5, **4 physical cores** / 8 SMT threads, AVX2/AVX-512) |
| RAM | **64 GB DDR5** |
| Management | **Crafty Controller** dashboard + GCP idle detection and automated scaling policies |
| Capacity / network | **100 max players** (`0/100 Players` on the website and S3), dedicated static IP `pesumc.top`, `< 30 ms` ping |
| Gameplay | `view-distance=12` / `simulation-distance=12`, vanilla-parity mob/villager/redstone defaults (AI/breeding/activation-range/dynamic trimming disabled); accepted minor optimizer behavior/startup trade-offs are listed below |
| JVM heap | **16G** Generational ZGC (`-XX:SoftMaxHeapSize=14G`) leaving ~48 GB for Linux LZ4 world page cache, Crafty Controller, SQLite/H2 and OS |

### Ready-to-paste Crafty Controller Server Execution Command

Put this in Crafty Controller's **Server Execution Command** field (Java 25;
do **not** add the removed `-XX:+ZGenerational` flag — Java 25 runs
Generational ZGC automatically with `-XX:+UseZGC`):

```bash
java -Xms16G -Xmx16G -XX:SoftMaxHeapSize=14G -XX:+UseZGC -XX:+UseCompactObjectHeaders -XX:+AlwaysPreTouch -XX:+UseTransparentHugePages -XX:+DisableExplicitGC -XX:+PerfDisableSharedMem -XX:ConcGCThreads=2 -Djava.awt.headless=true -Dterminal.jline=false -jar fabric-server-launch.jar nogui
```

Also set `MALLOC_ARENA_MAX=2` in the server's environment/startup wrapper and
apply the Linux shmem THP setting for ZGC if the host has not already done so:

```bash
echo advise | sudo tee /sys/kernel/mm/transparent_hugepage/shmem_enabled
```

That `advise` setting is a harmless fallback if not enabled; without it Java logs a
one-line warning and continues normally. Burst scaling for sustained 80–100 concurrent
players with heavy exploration: `-Xms20G -Xmx20G -XX:SoftMaxHeapSize=18G`. Smaller
dev/staging hosts: `-Xms6G -Xmx6G` / `-Xms8G -Xmx8G` (the systemd template carries
the full ZGC flags and a `>=12G` Aikar G1GC fallback block).

**8-vCPU thread budget:** 1 Minecraft main tick thread + 4 C2ME workers (C2ME
auto-detects OSHI's **4 physical cores** on this SMT host and defaults
`globalExecutorParallelism` to 4; leave auto-detection intact) + 2 ZGC concurrent GC
threads (`-XX:ConcGCThreads=2`) + 1 Netty/Ledger/OS thread = 8 runnable threads
across 8 vCPUs, with the two GC threads not over-subscribing the 4 physical Zen 5
cores.

**Parity-focused defaults:**
`server/config/servercore/config.yml` sets `dynamic.enabled: false` so ServerCore
never dynamically lowers simulation/view distance, chunk-tick distance or mobcap
percentage when MSPT rises, disables villager lobotomy / breeding caps /
activation-range throttling, and pins the schema-verified
`dynamic.default-values.CHUNK_TICK_DISTANCE: 12` (the mod's hardcoded default is
`10`, which would clamp mob spawning/ticking below `simulation-distance=12`) with
`MOBCAP_PERCENTAGE: 100`. The 11 parity-safe Relicbound flags stay `true`, and
`optimizePathfindingBackoff` / `optimizeThirdPartyTickHogs` stay `false`. Some
bundled optimizations still make minor behavior/startup trade-offs: **Clumps**
merges XP orbs, **Let Me Despawn** despawns mobs that picked up items, **Ksyxis**
releases always-loaded spawn chunks, **ServerCore** keeps XP merge
(`xp-merge-fraction: 40`, `xp-merge-radius: 0.5`), item merge
(`item-merge-radius: 0.5`), `autosave-interval-seconds: 300`,
`reduce-sync-loads: true` and `cache-ticking-chunks: true`, **RecipeCooldown**
limits recipe-book requests to 50 ms per player, **Get It Together Drops**
merges nearby item drops, and performance mods (Lithium, FerriteCore, C2ME
alpha, Krypton, VMP, ScalableLux, RailOptimization, Structure Layout Optimizer,
AchievementOptimizer, Quick Pack, CrashExploitFixer, Disconnect Packet Fix)
change implementation details and startup timing. Describe the server as parity-focused with accepted minor
optimizer differences.

## Directory layout

```text
server/
├── server.properties              # production settings (whitelist/online-mode/border cap/MOTD)
├── server-icon.png                # 64×64 RGBA server icon (gold/violet relic emblem, no title logo pack)
├── config/
│   ├── relicbound.json         # production config (Option A client mod check, strictWhitelistMode=false)
│   ├── relicbound/
│   │   ├── relics.json            # editable weapon tuning (/relics reload)
│   │   └── loot.json              # editable relic-shard loot injection
│   ├── bettercombat/
│   │   └── server.json5           # movement_speed_while_attacking=1.0 (GrimAC parity)
│   ├── EasyAuth/
│   │   ├── README.md              # Mode B production checklist + schema notes
│   │   ├── main.conf              # session-timeout=0, 120s kick, 5 tries, spawn safety
│   │   └── extended.conf          # lockdown, 8-char password floor, ip-limit, mod-check allowlist
│   ├── GrimAC/
│   │   ├── README.md              # status, tolerance + fallback
│   │   ├── config.yml             # console alerts + update check off; checks unchanged
│   │   ├── database.yml           # shipped override: datastore history disabled
│   │   └── punishments.yml        # Day-1 alert-heavy, no-auto-ban template
│   ├── luckperms/
│   │   └── setup-groups.txt       # paste-ready default/mod/admin groups
│   ├── simple-discord-link/
│   │   └── simple-discord-link.toml  # shipped disabled: blank token/webhooks/IDs
│   ├── servercore/
│   │   ├── config.yml             # features, dynamic, opt-in breeding-cap/activation-range
│   │   └── optimizations.yml      # sync-load/chunk-cache on, fast-biome-lookups off
│   ├── ledger.toml                # batched/purged audit log + ambient-source blacklist
│   ├── toms_storage.json          # Tom's Storage scan/thread/hopper tuning
│   ├── travelersbackpack-server.toml  # magnet/refill tick-rate tuning
│   ├── openpartiesandclaims-server.toml  # claims/parties, autosaveInterval 20
│   ├── entity-view-distance.json  # disabled by default (opt-in server entity tracking)
│   ├── recipecooldown.toml        # recipe-book spam cooldown (50 ms)
│   ├── neruina.json5              # ticking-entity crash protection
│   ├── vmp.properties             # VMP networking defaults
│   ├── sparsestructures.json5     # spreadFactor 2
│   ├── invrestore/config.json     # snapshot retention
│   ├── skinrestorer/config.json   # Mojang auto-fetch, empty Mineskin key
│   └── styledplayerlist/
│       ├── config.json            # default style selection
│       └── styles/default.json    # tab-list header/footer (PESU MC S4, not mod name)
├── mods/                          # 97 server jars (populated by sync-mods.sh)
├── mods/luckperms/                # runtime LuckPerms H2 database (mods/luckperms/luckperms-h2-v2.mv.db)
├── EasyAuth/easyauth.db           # runtime EasyAuth SQLite database (server root, not config/)
├── mods-manifest.tsv              # file, size, SHA-512, source, URL — source of truth
├── setup-server.sh                # one-command bootstrap (Fabric + mods + IP/ports + EULA + first boot/parkour)
├── start.sh / run-server.sh       # launch helpers (FIFO console server.in; XMS/XMX overrides)
├── sync-mods.sh                   # idempotent download + SHA-512 verification
├── install-parkour-dimension.sh   # installs relicbound:parkour regions into a world
├── parkour-world/
│   └── parkour-regions.tar.gz     # Parkour Line + Tryzz's Parkour Spiral regions
├── backup.sh                      # POSIX sh backup (world + configs; verifies tar + .sha256 sidecar; KEEP=3, MIN_FREE_MB=5120)
├── quiesce-backup.sh              # live backup wrapper (systemd stop/backup/start, QUIESCE_CMD/RESUME_CMD, or console FIFO)
├── restore-drill.sh               # verifies archive/sidecar and test-extracts into isolated scratch dir
├── preflight-world.sh             # static bundle + optional world launch-readiness checks
├── backups/                       # archives + .sha256 sidecars + backup.log (git-ignored by convention)
├── pesu-mc-s4.service             # production systemd unit template
├── whitelist.json                 # [] — add players before opening
├── ops.json                       # [] — curated explicit OP levels (2 moderator/staff, 3 admin, 4 owner)
└── client-allowlist-sha256.tsv    # audit list of the 78 client JAR SHA-256s
ready-mods/                        # download cache for server extras + pack deps
dist/PESU-MC-S4-26.2.mrpack        # client pack (built from pack/extracted/modrinth.index.json)
tools/set-pack-server.py           # raw-NBT servers.dat stamper + .mrpack repacker
docs/LAUNCH_CHECKLIST.md           # Day-0/Day-1 public launch runbook
docs/PLAYER_GUIDE.md               # student install/auth/gameplay guide
```

## 1. Install

### Prerequisites

* **Java 25** (`java -version` must report 25; the pack targets MC 26.2).
* Fabric loader **0.20.1** (current stable for 26.2) and Fabric installer 1.1.2.
* Production target: the `pesumc.top` 8 vCPU / 64 GB host with a 16G ZGC heap
  (see the production profile above); 8–12 GB hosts can use the smaller
  `-Xms6G -Xmx6G` / `-Xms8G -Xmx8G` dev/staging heaps.
* The server bundle in `server/` copied to the server working directory (or run directly
  from a checkout of this repo).

### One-command bootstrap (recommended)

From a repo checkout (or a copied bundle with `relicbound-1.0.0.jar` beside it):

```bash
cd chaos-protocol-26.2/server
./setup-server.sh
./start.sh
```

`setup-server.sh` checks Java 25, installs Fabric `1.1.2` server loader `0.20.1`
for MC `26.2` + the vanilla server jar, downloads and SHA-512-verifies all 97
server mods via `sync-mods.sh`, prompts for bind IP/ports/voice-chat host and
EULA, replaces the `YOUR_SERVER_IP_HERE` placeholders, runs `preflight-world.sh`,
boots once to generate `world/` with the starter 20,000-block border, installs the
parkour dimension, and re-runs preflight against the world. See
[`server/README.md`](../server/README.md) for interactive and
`--non-interactive` options. For a production host, run it in the copied bundle
at `/srv/minecraft/pesu-mc-s4` (large runtime files, mods, world and auth data
stay local and gitignored).

### Manual install (alternative)

```bash
# From an empty server directory:
java -jar fabric-installer-1.1.2.jar server \
  -mcversion 26.2 -loader 0.20.1 -downloadMinecraft
# Produces fabric-server-launch.jar and the vanilla server jar.
```

Then copy the bundle:

```bash
cp -a /path/to/relicbound-26.2/server/. /srv/minecraft/pesu-mc-s4/
cd /srv/minecraft/pesu-mc-s4
sh sync-mods.sh          # downloads/copies all 97 jars and verifies SHA-512
# Replace YOUR_SERVER_IP_HERE in server.properties and
# config/voicechat/voicechat-server.properties before launching.
sh install-parkour-dimension.sh world   # installs relicbound:parkour regions (after first boot)
sh preflight-world.sh world              # static + world checks; exits nonzero on FAIL
```

**World preset requirement:** the Overworld must be created with
`level-type=wover\:normal` in `server.properties` (the shipped default) so BetterEnd and
BetterNether biomes generate. A world created with plain `minecraft\:normal` will not
generate those modded biomes (create a fresh world with the correct preset before launch).

`install-parkour-dimension.sh <world_dir>` unpacks the preloaded **Parkour
Line** (`line`) and **Tryzz's Parkour Spiral** (`spiral`) regions into
`<world_dir>/dimensions/relicbound/parkour/region/` (`r.0.-1.mca`, `r.0.0.mca`,
`r.1.1.mca`, `r.1.2.mca`). It creates only that custom-dimension folder and never
writes the Overworld `<world_dir>/dimensions/minecraft/overworld/region/`. Run it once
against the server world directory (after `world/` exists or is pre-created) before
opening the server, alongside the normal `sync-mods.sh` run. The dimension is mob-free:
`ParkourMobBlockMixin` blocks natural spawns and saved mobs are discarded on
chunk load. Parkour races use the full courses with a **10:00** limit
(`parkourDurationMinutes=10`).

Accept the Minecraft EULA (read it first):

```bash
echo "eula=true" > eula.txt
```

Add whitelist entries and curate `ops.json` **before** opening the server:

```bash
# From the server console after first start, or edit the JSON files offline:
whitelist add <PlayerName>
whitelist list
# MC 26.2 OP levels: ALL=0, MODERATORS=1, GAMEMASTERS=2, ADMINS=3, OWNERS=4.
# server.properties has op-permission-level=2, so plain `op <name>` grants the
# moderator/event-staff GAMEMASTERS tier; for admins set "level": 3 and for the
# single owner set "level": 4 in the curated ops.json.
```


Start:

```bash
java -Xms16G -Xmx16G -XX:SoftMaxHeapSize=14G -XX:+UseZGC -XX:+UseCompactObjectHeaders -XX:+AlwaysPreTouch -XX:+UseTransparentHugePages -XX:+DisableExplicitGC -XX:+PerfDisableSharedMem -XX:ConcGCThreads=2 -Djava.awt.headless=true -Dterminal.jline=false -jar fabric-server-launch.jar nogui
```

The first boot generates the remaining `config/GrimAC/` files (messages, languages,
databases), the Chunky config, and any mod config missing from the shipped overlays.
Shipped overlays include `config/GrimAC/{config,database,punishments}.yml`,
`config/relicbound/{relics,loot}.json`,
`config/bettercombat/server.json5` (`movement_speed_while_attacking = 1.0` and
`movement_speed_applied_smoothly = false` for smooth combat & GrimAC parity),
`config/EasyAuth/{main,extended}.conf`,
`config/simple-discord-link/simple-discord-link.toml`,
`config/openpartiesandclaims-server.toml`, `config/servercore/*.yml`,
`config/ledger.toml`, `config/toms_storage.json`,
`config/travelersbackpack-server.toml`, `config/entity-view-distance.json`,
`config/recipecooldown.toml`, `config/neruina.json5`, `config/vmp.properties`,
`config/sparsestructures.json5`, `config/invrestore/config.json`,
`config/skinrestorer/config.json`, and `config/styledplayerlist/{config.json,styles/default.json}`
(replacing the mod's generated "Styled Player List" tab header with the server name).
Let generated files appear before editing them; do not pre-create player databases.
Existing server folders that already generated the old `styledplayerlist/styles/default.json`
should update that file from the shipped overlay so the tab list stops advertising the mod name.

The production command and systemd unit use Java 25 Generational ZGC with
`-XX:+UseTransparentHugePages` (pairs with `-XX:+AlwaysPreTouch` for 2M heap pages on
Linux hosts with `transparent_hugepage/shmem_enabled = advise`) and
`Environment=MALLOC_ARENA_MAX=2` (limits glibc native arena fragmentation). Either can
be rolled back on its own if profiling shows an RSS regression.

`no-portals` is the exception: its file is `<world>/noportals.json` (the world directory,
not `config/`). See §3.4.

## 2. Production `server.properties`

Key values in the shipped file:

| Key | Value | Why |
| --- | --- | --- |
| `white-list` | `false` | Open admission by default; enable for invite-only |
| `enforce-whitelist` | `false` | Only relevant when the whitelist is enabled |
| `online-mode` | `false` | Mode B: cracked/SKLauncher allowed; EasyAuth passwords are the account gate |
| `enforce-secure-profile` | `false` | Required with offline mode |
| `level-type` | `wover\:normal` | WorldWeaver preset required for BetterEnd/BetterNether biome generation; plain `minecraft\:normal` disables them |
| `max-world-size` | `29999984` | Vanilla max radius cap so `worldborder set 20000` (±10,000 radius, 20,000 across) and any future expansion are never clipped at 5,000 |
| `max-players` | `100` | Matches the `pesumc.top` production capacity (100-player slot count) |
| `view-distance` / `simulation-distance` | `12` / `12` | Production `pesumc.top` parity-focused default: full 12-chunk view with simulation distance >= view distance (minor optimizer trade-offs listed below) |
| `op-permission-level` | `2` | Default level for `/op`: MC 26.2 GAMEMASTERS (`COMMANDS_GAMEMASTER`), enough for `/relics`, `/whitelist` and tournament ops; admins/owner get explicit level 3/4 in curated `ops.json` |
| `sync-chunk-writes` | `false` | Less synchronous chunk I/O; OS page cache and clean save-all/stop flush |
| `region-file-compression` | `lz4` | Faster region read/write than deflate (slightly larger region files) |
| `max-chained-neighbor-updates` | `1000000` | Vanilla default so large redstone contraptions are never truncated |
| `spawn-protection` | `16` | Protects spawn |
| `enable-rcon` / `enable-query` | `false` | No unauthenticated remote admin surface |
| `pause-when-empty-seconds` | `60` | Saves CPU on an empty server |
| `player-idle-timeout` | `0` | Preserves AFK farms and idle players; `20` is only an optional emergency ops lever if player count saturates near 95–100 |
| `difficulty` | `hard` | Season difficulty |
| `allow-flight` | `true` | Hang Glider and elytra-safe; GrimAC still checks movement |
| `motd` | gold/diamond 2-line S4 Relicbound MOTD | Server-list greeting (`§`/`\u00A7` colours, `\n` second line); edit only this line |
| `server-icon.png` | `64×64` RGBA PNG | Gold-bordered obsidian/violet crossed-relic emblem shown in the multiplayer list; no client resource pack or title-screen logo is used |

`allow-flight=true` is required for Hang Glider and prevents false kicks; movement
exploits remain covered by GrimAC plus the Relicbound Option A core-integrity client-mod check
(`strictWhitelistMode=false`).

**Parity-focused defaults (`pesumc.top`):** production runs
`simulation-distance=12` / `view-distance=12`, restores vanilla
`max-chained-neighbor-updates=1000000`, and keeps gameplay-changing throttles off by
default. ServerCore villager lobotomy, breeding caps and activation-range throttling
are disabled (the boss-exclusion block remains ready for opt-in use), dynamic MSPT
trimming is disabled (`dynamic.enabled: false`) with schema-verified
`dynamic.default-values.CHUNK_TICK_DISTANCE: 12` and `MOBCAP_PERCENTAGE: 100` so
chunk ticking matches `simulation-distance=12` without runtime reduction, `fast-biome-lookups`
is off for exact vanilla biome spawn parity, `entity-view-distance.json` is `"disabled"`
(no item/XP-orb/armor-stand/item-frame tracking pop-in), Tom's Storage uses upstream
`invConnectorScanRange = 16` / `basicHopperCooldown = 10` with `onlyTrims = false` and
`runMultithreaded = false`, Traveler's Backpack restores magnet `tickRate = 10` and refill
`tickRate = 5`, and Relicbound defaults
`optimizePathfindingBackoff = false` and `optimizeThirdPartyTickHogs = false` while
keeping the 11 parity-safe optimization flags `true`. **Accepted minor
behavior/startup trade-offs remain:** Clumps merges XP orbs; Let Me Despawn
despawns item-carrying mobs; Ksyxis releases spawn chunks; ServerCore keeps XP/item
merge radii, `reduce-sync-loads`, `cache-ticking-chunks` and 300s autosave; and
RecipeCooldown limits recipe-book requests to 50 ms per player. Do not call the
configuration as having no behavior/startup trade-offs. See the config-schema notes below.

## 3. Mod list and verification

The full server set is `server/mods-manifest.tsv` (97 rows: 88 base + 9 S4 server-only
additions). Every row contains the exact file name, byte size, SHA-512, source and
Modrinth CDN URL. `sync-mods.sh` refuses to install a jar whose SHA-512 does not match.
Current `server/mods/` has **97 jars** and all of them match the manifest. The base static
audit of the 88 pre-S4-extra top-level jars plus every nested `META-INF/jars/*.jar`
reports **0 unsatisfied hard dependencies** and **0 triggered breaks/conflicts** for the
26.2 server set; the 9 new server-only jars were verified for SHA-512, ZIP integrity and
`fabric.mod.json`, with their declared dependencies satisfied (for example
`Structure Layout Optimizer` depends on `ResourcefulConfig`, which is included).

### Core server extras (Modrinth-verified for 26.2 Fabric)

| Jar | Role | Project / version | SHA-512 |
| --- | --- | --- | --- |
| `Chunky-Fabric-1.5.116.jar` | Pre-generation (server-only) | [`chunky`](https://modrinth.com/mod/chunky) `1.5.116` (version `4TTPJJVn`) | `63d783de4a623302d058c246a9e4c73ad4272554283d97a2f6e3c0c9e6d65cf680f01922120846f4a0a5ef1d2650e43e26292c33d225651e0dc8c66f42a5a44e` |
| `easyauth-mc26.2-3.5.2.jar` | Auth / offline fallback | [`easyauth`](https://modrinth.com/mod/easyauth) `3.5.2` | `2254881bdd056f72cd400511c07951db27077c35065869c2d339d125d3bc6e6610be27f68a49351f6bd9908af69d536eea76b613ac467c1819dbe9c73b1a7af7` |
| `fabric-api-0.161.1+26.2.jar` | Required API | [`fabric-api`](https://modrinth.com/mod/fabric-api) `0.161.1+26.2` | `621b358bee5b9ffd09d70f8a540d78a2383bd3accff0345b1adb9596ea6364fd55aa420ee7624375b2904423e0bcca71c7e5f5776c29fcc1bf8a7a0495b55444` |
| `fabric-language-kotlin-1.14.4+kotlin.2.5.0.jar` | Kotlin runtime (Ledger hard dependency) | [`fabric-language-kotlin`](https://modrinth.com/mod/fabric-language-kotlin) `1.14.4+kotlin.2.5.0` (project `Ha28R6CL`, version `5gm6MHc3`) | `abba59557a24f1a8d01d5d34106bea4ab3af5e20a3329ca09ec838247105eacdcadf8c6bbf8c94a7849623df6b28efab17dd6fbe3729a57c83af982db6e9aac7` |
| `graves-3.12.0+26.2.jar` | Universal Graves (death recovery) | [`graves`](https://modrinth.com/mod/universal-graves) `3.12.0+26.2` | `499f52b063b1313351d7128fc94f46ac0e256684ebd7d39206a6d331a74c7fb276364448ddb4563a8bc08f8ca3c948a2f7f065e70b23b10cf24686f69e8b3013` |
| `grimac-fabric-2.3.75-078259b.jar` | Anticheat (optional) | [`grimac`](https://modrinth.com/mod/grimac) `2.3.75-078259b` | `488df0a952787d17d43191a4dfc728d1a08077fc6c3495b5b9b033ebafd646d98fa42423f8cbdd45d77ae8c1e983408527fafa451c6edd1c0aecf30a67a4ac1d` |
| `ledger-1.3.23.jar` | Rollback / audit log | [`ledger`](https://modrinth.com/mod/ledger) `1.3.23` | `d5df460ccb86f130fac83af9c6fec3ff3a36d071af01c7d2d49c5a9abc915938fc172782e2762d857f1a3e7f5b2c78c68f7e62dc416d6eed907570a176977763` |
| `open-parties-and-claims-fabric-26.2-0.34.1.jar` | Claims / parties | [`open-parties-and-claims`](https://modrinth.com/mod/open-parties-and-claims) `0.34.1` | `d73dec0b72f7ddacf260386ad36ad9721ef23493ff0ad61593aba013e2e00cde50febae89e19c900009cc505e7a9f7b9b26ad8d8b62173efd0f3744feed943d5` |
| `polymer-bundled-0.17.5+26.2.jar` | Server-side registry support | [`polymer`](https://modrinth.com/mod/polymer) `0.17.5+26.2` | `bcf72922fba4a6a94cdce10c55018e616831be9d780345ddd010e0de35c6aa7e1e5863ac7afbb9738514b3a4ea4702779631c465e19c390c754b941687b42bcb` |
| `spark-1.10.199-fabric.jar` | Profiling | [`spark`](https://modrinth.com/mod/spark) `1.10.199-fabric` | `fbef8982187aa4d94f1a06a80839f4ce6ee0a332bfe19caa78ccc4131e775f8b1ce94364eacec01e0f4106ba1043bbc5879a37f75e7da89a9d63ee16b87572bc` |

Modrinth versions and hashes were checked through the Modrinth v2 API; every added mod
reports a `26.2` Fabric build and a `client_side` of `unsupported` or `optional`. The
static dependency audit of the 88 base top-level jars (333 active server-side mod entries,
277 distinct IDs) reports 0 unsatisfied hard `depends` and 0 triggered `breaks`/`conflicts`.
Multi-version aggregator jars (GrimAC and PacketEvents) ship one nested variant per MC era;
41 out-of-range nested variants are inactive on 26.2 by design (for example
`grimac-fabric-intermediary` is `>=1.16.1 <26`, while the bundled `grimac-fabric-official`
is `>=26.1.2 <26.5`). None of the inactive variants is referenced by an active mod.

### S3 performance & crash-safety stack (server-only or server-optional)

| Jar | Role | Project / version |
| --- | --- | --- |
| `krypton-0.3.1.jar` | Netty/network stack optimisation | [`krypton`](https://modrinth.com/mod/krypton) `0.3.1` |
| `c2me-fabric-mc26.2-0.4.2-alpha.0.73.jar` | Concurrent chunk management (alpha, 26.2) | [`c2me-fabric`](https://modrinth.com/mod/c2me-fabric) `0.4.2-alpha.0.73+26.2` |
| `vmp-fabric-mc26.2-0.2.0+beta.7.236-all.jar` | Very Many Players networking | [`vmp-fabric`](https://modrinth.com/mod/vmp-fabric) `0.2.0+beta.7.236+26.2` |
| `ScalableLux-0.2.1+fabric.2b08348-all.jar` | Scalable light engine | [`scalablelux`](https://modrinth.com/mod/scalablelux) `0.2.1+fabric.2b08348` |
| `servercore-fabric-1.5.19+26.2.jar` | Autosave, merge radii, dynamic MSPT target | [`servercore`](https://modrinth.com/mod/servercore) `1.5.19+26.2` |
| `neruina-3.3.5+26.2-fabric.jar` | Ticking-entity crash quarantine | [`neruina`](https://modrinth.com/mod/neruina) `3.3.5` |
| `configurable-3.5.3+26.3-fabric.jar` | Neruina's config library; supports 26.1–26.3 | [`configurable`](https://modrinth.com/mod/configurable) `3.5.3` |
| `getittogetherdrops-fabric-26.1.1-1.5.1.jar` | Item-drop merge optimisation | [`get-it-together-drops`](https://modrinth.com/mod/get-it-together-drops) `1.5.1` |
| `fabric-per-player-spawns-3.2.1.jar` | Per-player mob caps (spawn distribution) | [`fabric-per-player-spawns`](https://modrinth.com/mod/fabric-per-player-spawns) `3.2.1` |
| `letmedespawn-fabric-26.2-1.26.11.1.jar` | Despawns mobs that picked up items (mob-cap leak fix) | [`lmd`](https://modrinth.com/mod/lmd) `1.26.11.1` |
| `almanac-fabric-26.2-1.26.11.1.jar` | Let Me Despawn's config library (bundles `dungeonconfig`) | [`almanac`](https://modrinth.com/mod/almanac) `1.26.11.1` |
| `debugify-26.2.0.1.jar` | Vanilla bug fixes (server mixins only; client mixins gated) | [`debugify`](https://modrinth.com/mod/debugify) `26.2.0.1` |
| `Ksyxis-1.4.6.jar` | Drops unneeded always-loaded spawn chunks | [`ksyxis`](https://modrinth.com/mod/ksyxis) `1.4.6` |

`get-it-together-drops` advertises `minecraft >=26.1.1` in its `fabric.mod.json`, so 26.2 is
covered even though the file name says 26.1.1. `c2me` is an alpha build for 26.2; it is the
only 26.2 build published and can be removed independently if it misbehaves.
`letmedespawn` hard-depends on `almanac` (project `Gi02250Z`) and on the `dungeonconfig` mod
that Almanac ships as a nested jar; the single Almanac row covers both. `Ksyxis` removes the
constant spawn-chunk load, so do not rely on spawn chunks staying loaded while no player is
near spawn (put spawn-area redstone/farms inside a player-loaded chunk or keep Ksyxis out).

### S4 server-only performance & hardening additions (26.2 Fabric, `source=server`)

All nine jars below are server-only (absent from the client `.mrpack` and client
allowlist) and were verified by exact byte size, SHA-512, ZIP integrity
(`ZipFile.testzip() == None`) and presence of `fabric.mod.json`. They live under the
`# --- S4 server-only additions (26.2 Fabric, client_side unsupported) ---` section of
`server/mods-manifest.tsv`.

| Jar | Role | Mod id / version (Modrinth project) | SHA-512 |
| --- | --- | --- | --- |
| `AchievementOptimizer-fabric-26.2-3.0.0.jar` | Server-side advancement optimisation (same grants as vanilla) | `achiopt` `3.0.0` ([`SvXrP8rT`](https://modrinth.com/project/SvXrP8rT)) | `05ef41ade3145b74569ca710bd66837bce6cc041eaee70a3e6a875cc407a5591d417699f6fc2cc061bd61fac8c91eead3b1c4b45f738220bdc00ff7acd03e4c9` |
| `structure_layout_optimizer-1.1.4+26.1-fabric.jar` | Jigsaw structure layout generation optimisation | `structure_layout_optimizer` `1.1.4+26.1-fabric` ([`ayPU0OHc`](https://modrinth.com/project/ayPU0OHc)) | `d0a443e5a71dc6a40f6345b49b73aee5290d5726f68a5b05d3b31b9ff71262dd2986518df8a560f2097e7584b944ff462d621499f5dede10afa624a34359e8cc` |
| `ResourcefulConfig-5.0.1.jar` | Structure Layout Optimizer's config library | `resourcefulconfig` `5.0.1` ([`M1953qlQ`](https://modrinth.com/project/M1953qlQ)) | `0654d6a4acda3889602067495775875f4974ae83f19b499b008be58ab39111410560b383e62b8392672ce0e8b066ae338bc5a79e8f475727687323488f19e69a` |
| `entity-view-distance-1.9.0+26.2.jar` | Per-entity view/tracking distance | `entity-view-distance` `1.9.0+26.2` ([`ihnBJ6on`](https://modrinth.com/project/ihnBJ6on)) | `0a31a8659c163ec241208f0494e3f5b8902bde9773b4ac68bb68a3b023c1fd5953bfd955f059f2f8cb2d790259f0bd6e4f62621339185881f20e8b5631f6a4ea` |
| `crashexploitfixer-fabric-2.0.0+26.1.2.jar` | NBT tag-parser crash-exploit guard (Paper port) | `crashexploitfixer` `2.0.0+26.1.2` ([`Z5GdSH3X`](https://modrinth.com/project/Z5GdSH3X)) | `68ddb6431a27d24b4b759f604e05c8be18bacbe03fa033e59cf7a9c71078deb77aa6e8fc4bb6a4ba03fcfe94d92b0a21da57f5040c0c8bcc58b72e00f49c7a83` |
| `RecipeCooldown-1.1.0+26.2.jar` | Recipe-book request rate limit (50 ms) | `recipecooldown` `1.1.0+26.2` ([`7LEWYKTV`](https://modrinth.com/project/7LEWYKTV)) | `fc43d4ae1310cb526bb0c31c26b328f7f8030347f03afca078643b2b758568834a90cf3b978e54c607bb5bb648947cf4090a928dfc5f067d6881b2d4a3848e42` |
| `quick-pack-fabric-1.5.2+26.2.jar` | Faster datapack/resource-pack ZIP loading | `quick-pack` `1.5.2+26.2` ([`pSISfJ4O`](https://modrinth.com/project/pSISfJ4O)) | `efd4ca5f9645a3042b76a94e08d691ba04784d50a92f74b8cf89f36e02873d74ca295c23f909487d142b61cd52abff03f7678823324771a87e3c9c8c31f43f46` |
| `disconnect-packet-fix-fabric-2.2.0.jar` | MC-271325 unknown disconnect-packet workaround | `disconnect-packet-fix` `2.2.0` ([`rd9rKuJT`](https://modrinth.com/project/rd9rKuJT)) | `c996bdefa9a91ea7869f39f764012b68232c5717993b776e8feeacb2a4c6930d894ff4dacdf4df3b2d8bd1f50e195eb53d69e8c86d0800a70da5bee9e0163048` |
| `railoptimization-2.5+mc26.1.2-fabric.jar` | Faster powered/activator rail state updates | `railoptimization` `2.5+mc26.1.2` ([`QSvN5pBU`](https://modrinth.com/project/QSvN5pBU)) | `3e4fc20ea127b75d45e6d9b1fa04f885ab4cab369c4c2294374dbe2c9d98b6eef30bbc26de015ea26732739996a3620f0e03cd257801e0e05448999fa16a2ce8` |

Compatibility notes from the jar metadata: `structure_layout_optimizer-1.1.4+26.1-fabric.jar`
declares `minecraft >=26.1` (so it accepts 26.2 despite the `26.1` filename) and
`java >=25`; `ResourcefulConfig-5.0.1.jar` requires `minecraft >=26.2`;
`entity-view-distance-1.9.0+26.2.jar` declares `minecraft >=26.1-`; `RecipeCooldown` and
`railoptimization` declare `minecraft >=26.1`; the remaining jars have no Minecraft
version break/conflict (the `26.2`/`26.1.2` builds target 26.2 Fabric). `Chunky Offline`
and `Jasione` are deliberately **not** installed.

### Discord, permissions, skins and admin

| Jar | Role | Project / version |
| --- | --- | --- |
| `SimpleDiscordLink-Universal-3.4.5.jar` | Discord bridge (shipped disabled) | [`sdlink`](https://modrinth.com/mod/sdlink) `3.4.5` |
| `CraterLib-Fabric-26.2-3.1.3.jar` | SimpleDiscordLink dependency | [`craterlib`](https://modrinth.com/mod/craterlib) `26.2-3.1.3` |
| `LuckPerms-Fabric-5.5.85.jar` | Permissions (bundles fabric-permissions-api 0.7.0) | [`luckperms`](https://modrinth.com/mod/luckperms) `5.5.85` |
| `skinrestorer-2.11.1+26.1-fabric.jar` | Server-side skins | [`skinrestorer`](https://modrinth.com/mod/skinrestorer) `2.11.1+26.1` |
| `invrestore-0.2.1.jar` | Inventory/snapshot restore | [`inv-restore`](https://modrinth.com/mod/inv-restore) `0.2.1` |
| `no-portals-26.2-1.1.10.jar` | Optional portal locking (disabled by default) | [`no-portals`](https://modrinth.com/mod/no-portals) `1.1.10` |

### SMP QoL / anti-cheat helpers

| Jar | Role | Project / version |
| --- | --- | --- |
| `locator-bar-removed-v1.1.2.jar` | Remove the locator bar | [`locator-bar-removed`](https://modrinth.com/mod/locator-bar-removed) `1.1.2` |
| `sparsestructures-fabric-26.2-3.1.4.jar` | Rarer structures (spreadFactor 2) | [`sparsestructures`](https://modrinth.com/mod/sparsestructures) `3.1.4` |
| `styledplayerlist-3.12.0+26.2.jar` | Tab-list formatting (bundles Placeholder API) | [`styledplayerlist`](https://modrinth.com/mod/styledplayerlist) `3.12.0+26.2` |
| `vcinteraction-fabric-1.0.8+26.2.jar` | Voice-chat interaction | [`voice-chat-interaction`](https://modrinth.com/mod/voice-chat-interaction) `1.0.8+26.2` |
| `audioplayer-fabric-2.5.2+26.2.jar` | Server-driven audio | [`audioplayer`](https://modrinth.com/mod/audioplayer) `2.5.2+26.2` |
| `players-drop-heads-107.1.jar` | Player heads on death | [`players-drop-heads`](https://modrinth.com/mod/players-drop-heads) `107.1` |
| `rightclickharvest-fabric-4.7.2-26.2.x.jar` | Right-click harvesting | [`rightclickharvest`](https://modrinth.com/mod/rightclickharvest) `4.7.2+26.2.x` |
| `jamlib-fabric-2.3.3-26.2.x.jar` | RightClickHarvest dependency | [`jamlib`](https://modrinth.com/mod/jamlib) `2.3.3+26.2.x` |
| `image2map-0.14.0+26.2.jar` | Render images on maps | [`image2map`](https://modrinth.com/mod/image2map) `0.14.0+26.2` |
| `sit!-1.2.6.3+26.2.jar` | Sitting | [`sit`](https://modrinth.com/mod/sit) `1.2.6.3+26.2` |
| `otterlib-0.4.0.0+26.2-fabric.jar` | Sit! dependency | [`otterlib`](https://modrinth.com/mod/otterlib) `0.4.0.0+26.2` |

`jamlib` and `otterlib` are hard library dependencies of RightClickHarvest and Sit!. Their
jars declare `environment: "*"` and load on a dedicated server; Modrinth labels their
project `client_side` as `required` only because the same jar also ships client code. They
are not gameplay mods and do not need to be in the client allowlist.

### S3 candidates skipped (no server/optional 26.2 build)

| Candidate | Why it was skipped |
| --- | --- |
| `antifreecam` | Modrinth reports `client_side = required`; the project is a client+server mod, so it fails the strict server-only filter. Not installed. |
| ~~`trade-cycling`~~ | **Now installed** as a client+server S4 addition (`1.0.23+26.2`); it is no longer a server-only candidate. |
| `placeholder-api` (standalone) | Not needed: Styled Player List bundles `placeholder-api-3.1.0-beta.1+26.2.jar` as a nested jar. Adding the standalone jar would duplicate the mod ID. |
| `dcintegration` | Removed in favour of Simple Discord Link. The old jar and its `config/Discord-Integration.toml` are not part of the S4 bundle. |
| `packet-fixer` | 26.2 Fabric release `3.3.6` has no declared `breaks`/`conflicts` and its mixin plugin disables the Krypton-overlapping `VarInt` patch. Skipped anyway because its default config is `allSizesUnlimited=true` (unbounded packet/NBT allocation = DoS surface) and the safe tuning lives in a new `config/packetfixer.properties` outside this change's scope. |
| `modernfix-mvus` | 26.2 Fabric `5.27.21-build.1` is a community fork (`mVUS`) that only breaks `dashloader`. Skipped because it adds a second chunk/autosave/dynamic-resource patch set on top of C2ME + ServerCore; static metadata cannot prove that overlap is safe without a live boot test. |
| `zfastnoise` | 26.2 Fabric `1.1.1+26.2` is a vanilla worldgen noise rewrite and declares `breaks` for `moonrise`/`antixray`. Skipped to avoid any chance of chunk-border/worldgen parity drift on a live world and to avoid adding its `zconfig` dependency. |

No candidate was skipped for lack of a 26.2 Fabric build. The two gameplay skips above are
strict server-only filter failures (`client_side = required`), not version failures.
`packet-fixer`, `modernfix-mvus`, and `zfastnoise` are deliberate risk/behavior skips, not
version failures.

Notable pack-provided server mods (also in the manifest): Waystones, Traveler's Backpack,
Better Combat, Lootr, Simple Voice Chat, Clumps, Lithium, FerriteCore, the world-gen set
(Tectonic, TerraBlender, Biomes O' Plenty, BClib, Better End/Nether, Repurposed Structures,
Dungeons & Taverns, Moog's structures), and the Relicbound jar
`relicbound-1.0.0.jar`.

### S4 client + server additions (26.2 Fabric)

These jars are in both the `.mrpack` and `server/mods-manifest.tsv` (source `pack`):

| Jar | Role | Project / version |
| --- | --- | --- |
| `open-parties-and-claims-fabric-26.2-0.34.1.jar` | Parties, claims, ally/party location sharing | [`open-parties-and-claims`](https://modrinth.com/mod/open-parties-and-claims) `0.34.1` |
| `inventorysorter-fabric-3.0.1+mc26.2.jar` | Inventory/chest sorting | [`inventory-sorting`](https://modrinth.com/mod/inventory-sorting) `3.0.1` |
| `Ping-Wheel-1.12.1-fabric-26.2.jar` | Party pings | [`ping-wheel`](https://modrinth.com/mod/ping-wheel) `1.12.1` |
| `toms_storage_fabric-26.2-2.11.4.jar` | Simple storage terminals | [`toms-storage`](https://modrinth.com/mod/toms-storage) `2.11.4` |
| `FarmersDelight-26.2-3.6.30+refabricated.jar` | Crops, cooking, knives | [`farmers-delight-refabricated`](https://modrinth.com/mod/farmers-delight-refabricated) `3.6.30` |
| `trade-cycling-fabric-1.0.23+26.2.jar` | Villager trade reroll | [`trade-cycling`](https://modrinth.com/mod/trade-cycling) `1.0.23` |
| `mcw-furniture-3.4.2-mc26.2fabric.jar` | Decorative furniture | [`macaws-furniture`](https://modrinth.com/mod/macaws-furniture) `3.4.2` |
| `friendsandfoes-fabric-5.0.7+mc26.2.jar` | Vanilla-style mobs | [`friends-and-foes`](https://modrinth.com/mod/friends-and-foes) `5.0.7` |

Client-only additions (in the `.mrpack`, allowlist and `allowedJarHashes`, not in the
server manifest): `xaerominimap-fabric-26.2-26.6.3.jar`, `xaeroworldmap-fabric-26.2-1.47.3.jar`,
`MouseTweaks-fabric-mc26.2-2.31.jar`, `zoomify-2.17.2+mc26.2-universal.jar`,
`yet_another_config_lib_v3-3.9.12+26.2-fabric.jar`,
`fabric-language-kotlin-1.14.4+kotlin.2.5.0.jar` (already a server-side Ledger dependency),
`chat_heads-1.3.3-fabric-26.1.jar` and `BetterAdvancements-Fabric-26.2-0.6.0.77.jar`.
`chat_heads` declares `minecraft >=26.1 <=26.2`, so Fabric Loader accepts it on 26.2.
`mcw-furniture-3.4.2` ships `"version": "3.4.1"` inside `fabric.mod.json`; that is an
upstream metadata quirk, the filename and Modrinth version are 3.4.2.

**Server-only addition:** `universal_shops-1.15.1+26.2.jar` (source `extra`). Universal
Shops requires Polymer, which is already supplied by `polymer-bundled-0.17.5+26.2.jar`;
it is intentionally absent from the client pack because Polymer makes the shop blocks
visible to unmodded clients.

### Open Parties and Claims + Xaero Fair-Play

Server config: `server/config/openpartiesandclaims-server.toml` (root `[serverConfig]`,
sub-tables `[serverConfig.parties]` / `[serverConfig.claims]`, verified from
`xaero.pac.common.server.config.ServerConfig`). It keeps parties and claims enabled,
keeps `claimsSynchronization = "ALL"` so the Xaero World Map can draw every claim,
sets `claimableDimensionsListType = "ALL_BUT"` excluding `relicbound:parkour`,
keeps `maxPlayerClaims = 100`, and raises `autosaveInterval` to `20` (from `10`);
all claim/party protections are unchanged.

Player-config defaults: OPAC stores them in
`<world>/serverconfig/openpartiesandclaims-default-player-config.toml`; the shipped
`server/defaultconfigs/openpartiesandclaims-default-player-config.toml` (mirrored at
`server/config/openpartiesandclaims-default-player-config.toml`) is copied there on a
fresh world. It sets `playerConfig.parties.shareLocationWithParty` and
`playerConfig.parties.shareLocationWithMutualAllyParties` (plus the two
`receiveLocations...` options) to `true`. Upstream defaults are `false`, which would hide
party markers under Fair-Play. Players can still opt out in the OPAC GUI. On an existing
world, edit `<world>/serverconfig/openpartiesandclaims-default-player-config.toml`
directly (or use the OPAC config GUI); the `server/config/` copy only seeds new worlds.

Xaero's Minimap 26.2 Fair-Play is a client-side mode forced by a hidden system-chat
code. `xaero.common.events.ClientEvents.handleClientSystemChatReceivedEvent(Component)`
matches the following strings:

| Code | Effect |
| --- | --- |
| `§f§a§i§r§x§a§e§r§o` | `MinimapProcessor.setFairPlayOnlyMessageReceived(true)` — force Fair-Play (hide global radar/cave maps) |
| `§r§e§s§e§t§x§a§e§r§o` | Reset all three forced-mode flags |
| `§n§o§m§i§n§i§m§a§p` | Force-hide the minimap |
| `§x§a§e§r§o§m§m§n§e§t§h§e§r§i§s§f§a§i§r` | `setConsideringNetherFairPlayMessage(true)` — Nether Fair-Play cave-map context |

`HudMod.isFairPlay()` reads `MinimapProcessor.getForcedFairPlay()`. There is **no**
`xaerominimap_server.txt` reader in the 26.2 jar, and `everyoneTracksEveryone` is a legacy
client common-config option, not a server config. A server plugin can also enforce rules
with `xaero.hud.packet.basic.ClientboundRulesPacket` (NBT keys `cm`, `ncm`, `r` for cave
mode, Nether cave mode and radar). Xaero 26.6.3 includes `SupportOPACServer`,
`OPACPlayerTrackerSystem` and `ClaimsHighlighter`; it reads OPAC's
`SHARE_LOCATION_WITH_PARTY` / `SHARE_LOCATION_WITH_PARTY_MUTUAL_ALLIES` effective player
config, so no extra Xaero server file is required.

**Server-only additions** (not in the client pack, so deliberately absent from
`allowedModIds`): Simple Discord Link, CraterLib, LuckPerms, Skin Restorer, InvRestore,
No Portals, C2ME, VMP, ScalableLux, ServerCore, Neruina, Configurable, Get It
Together Drops, Fabric Per-Player Spawns, Let Me Despawn, Almanac (with its nested
DungeonConfig), Debugify, Ksyxis, Locator Bar Removed, Sparse Structures, Styled Player
List, Voice Chat Interaction, AudioPlayer, Players Drop Heads, RightClickHarvest, JamLib,
Universal Shops (Polymer virtual blocks), Image2Map, Sit!, OtterLib, Universal Graves,
Ledger, Fabric Language Kotlin, Chunky, Spark, EasyAuth, GrimAC, AchievementOptimizer,
Structure Layout Optimizer, ResourcefulConfig, Entity View Distance, CrashExploitFixer,
RecipeCooldown, Quick Pack, Disconnect Packet Fix, and RailOptimization. Krypton and Fabric
Language Kotlin are shipped in **both** the server bundle and the client `.mrpack`, so
their IDs and JAR hashes are part of the client allowlist as well. Open Parties and Claims
is now a full client+server pack mod (not server-only).

### Portal phase toggle (`no-portals`)

`no-portals` reads **`<world>/noportals.json`** (the world directory root, not
`server/config/`). Static jar inspection (`javap` of `NoPortalsOptions`) shows:

```text
server.getWorldPath(LevelResource.ROOT).resolve("noportals.json")
```

The three toggles are `disableNetherPortal`, `disableEndPortal`, and `disableEndGateway`.
All default to `false`, so **portals stay enabled** until an admin explicitly locks them.
A default world file is equivalent to:

```json
{
  "disableNetherPortal": false,
  "disableEndPortal": false,
  "disableEndGateway": false
}
```

Commands: `/noportals option <nether|end|endGateway> <true|false>`, then `/noportals save`
(and `/noportals reload` after hand-editing). Use this only for a deliberate SMP phase;
do not ship a world-level lock by default.

### Config-schema notes

* `invrestore-0.2.1` only enforces `store_limits.max_per_player` (default 50). The shipped
  file also carries `max_total: 10000` for forward compatibility; this build ignores the
  key rather than failing the file. Re-check the schema before upgrading InvRestore.
* `skinrestorer` stores its Mineskin key under `providers.mineskin.apiKey` (not a
  top-level key). The shipped value is empty and `join.autoFetch.providers` is
  `["mojang"]`, so no third-party skin API is called with a credential.
* `servercore` 1.5.19 ships exactly **two** config files (`config.yml` and
  `optimizations.yml`, verified from the 1.5.19+26.2 jar); there are no separate
  `activation_range.yml` / `breeding_cap.yml` files in this version. `config.yml` carries
  the exact top-level sections `features`, `dynamic`, `breeding-cap`, `mob-spawning`,
  `commands`, and `activation-range` (dotted keys such as `lobotomize-villagers.enabled`
  are nested). The shipped parity-focused `config.yml` keeps
  `lobotomize-villagers` default `enabled: false` (`tick-interval: 20`),
  `breeding-cap` default `enabled: false` (limits kept ready for opt-in:
  `villagers: limit 32 / range 64`, `animals: limit 32 / range 32`,
  `happy-ghasts: limit 16 / range 64`, `unlimited-height: false`), and
  `activation-range` default `enabled: false` (throttle ranges kept ready for opt-in
  with `use-vertical-range: false`, `skip-non-immune: false`,
  `default-activation-type` 16 (misc), raiders 48, monsters 32, animals 16, and the
  upstream custom types), so full villager AI/restocking/iron farms, unrestricted
  breeding and full entity ticking across the 12-chunk simulation distance are on by
  default. `excluded-entity-types` keeps ServerCore's
  defaults (`minecraft:hopper_minecart`, `minecraft:ghast`, `minecraft:warden`) and adds
  `minecraft:wither`, `minecraft:ender_dragon`, `minecraft:elder_guardian`,
  `graveyard:nightmare`, `graveyard:corrupted_vindicator`, `graveyard:revenant`,
  `graveyard:reaper`, `graveyard:lich`, `mutantmonsters:mutant_zombie`,
  `mutantmonsters:mutant_skeleton`, `mutantmonsters:mutant_creeper`, and
  `mutantmonsters:mutant_enderman` — every boss in
  `data/relicbound/tags/entity_type/bosses.json` — so Boss Raids and dungeon bosses never
  stall (kept intact/ready while `activation-range.enabled: false`).
  The `dynamic` section ships `enabled: false` so runtime MSPT trimming never lowers
  `simulation-distance`, `view-distance`, `chunk-tick-distance`, or
  `mobcap-percentage`. The 1.5.19+26.2 jar's `DynamicConfig.defaultValues()` carries
  `@ConfKey("default-values")` over a `Map<DynamicSetting, Integer>` serialised with
  `Enum.name()` keys (verified from `DecomposerImpl.decompose` bytecode), so the YAML
  keys are uppercase: `default-values: { CHUNK_TICK_DISTANCE: 12, MOBCAP_PERCENTAGE: 100 }`.
  This overrides `CHUNK_TICK_DISTANCE`'s hardcoded default of `10` so ServerCore's
  chunk-tick radius matches `simulation-distance=12` (and pins mobcap at vanilla 100%).
  `optimizations.yml` sets `fast-biome-lookups: false` for exact vanilla biome spawn
  parity while keeping `reduce-sync-loads: true`, `cache-ticking-chunks: true`,
  `optimize-command-blocks: false`, and `cancel-duplicate-fluid-ticks: false`.
* `entity-view-distance-1.9.0+26.2` reads `config/entity-view-distance.json` with the exact
  keys `CONFIG_VERSION_DONT_TOUCH_THIS` (`1`), `_comment`, `mode`, and
  `entityViewDistance` (`minecraft:item` 32, `minecraft:experience_orb` 32,
  `minecraft:armor_stand` 48, `minecraft:item_frame` 48, `minecraft:glow_item_frame` 48).
  The shipped default is `mode: "disabled"` (no tracking-range
  reduction / pop-in on items, XP orbs, armor stands, or item frames). Setting
  `mode: "server"` is an opt-in throttle; players and bosses are intentionally absent
  from `entityViewDistance` so they would keep vanilla tracking range.
* `RecipeCooldown-1.1.0+26.2` reads `config/recipecooldown.toml` (kaleido
  `ReflectiveConfig`): `enabled = true` and `cooldownMs = 50` (50 ms minimum between
  recipe-book packets per player). The old `config/recipe_cooldown.cfg` is auto-migrated
  and deleted by the mod.
* **Ledger (`config/ledger.toml`):** ships the full Ledger 1.3.23 schema (matches the
  bundled default `ledger.toml`: `[database]`, `[search]`, `[color]`, `[actions]`,
  `[networking]`) with `[database]` `batchSize = 4000`, `batchDelay = 40`,
  `autoPurgeDays = 30` (upstream defaults `1000`, `10`, `-1`), and
  `worldBlacklist = ["relicbound:parkour"]`. `sourceBlacklist` is limited to ambient
  sources `["decay", "grow", "melt", "drip", "snow", "sponge", "portal", "redstone"]`;
  player, explosion, fire, lava and player-grief actions remain 100% logged. All other
  default keys are preserved; do not pre-create player databases.
* **Tom's Storage (`config/toms_storage.json`):** ships every field from
  `com.tom.storagemod.Config` (AutoConfig JSON) with upstream defaults restored:
  `invConnectorScanRange = 16`, `basicHopperCooldown = 10`, plus the safe
  `onlyTrims = false` and `runMultithreaded = false`.
* **Traveler's Backpack (`config/travelersbackpack-server.toml`):** ships the full
  11.3.4 server schema with abilities and player inventory mechanics unchanged; magnet
  `backpackUpgrades.magnetUpgradeSettings.tickRate = 10` and refill
  `backpackUpgrades.refillUpgradeSettings.tickRate = 5` are restored to their original
  responsiveness.
* **GrimAC (`config/GrimAC/config.yml`):** ships the bundled 2.3.75 default with only
  `alerts.print-to-console: false` and `check-for-updates: false`; all anticheat checks
  are unchanged; `punishments.yml` and `database.yml` are the shipped templates described above.
* **Relicbound server-optimization booleans:** `config/relicbound.json` (and
  `RelicboundConfig.java` defaults) keep all **11** parity-safe flags `true`:
  `enableRecipeLookupCache`, `enableVanillaMoveExemption`, `optimizeArmorStands`,
  `optimizeBrainSensors`, `optimizeGroundedArrows`, `optimizeGoalSelector`,
  `optimizeEntityTracking`, `optimizeEntityBlockEffects`, `coalesceNetworkFlushes`,
  `optimizeBrainBehaviors`, and `optimizeIdleEntityTick`. The two gameplay-delay throttles
  default to `false` (opt-in only): `optimizePathfindingBackoff` (no delayed repathing on
  obstructed paths) and `optimizeThirdPartyTickHogs` (no basket pickup latency, beacon
  scan delay, or ocelot scan delay). `ArmorStandPerfMixin` restricts its
  `pushEntities()` short-circuit strictly to `self.isMarker()` (zero collision box), so
  non-marker NoGravity stands keep 100% vanilla minecart interaction.

### Spark baseline and spike profiling

Spark (`spark-1.10.199-fabric.jar`) is installed server-side. Use it before and after
tuning, and during any reported lag spike:

```text
/spark health --memory --network
/spark profiler start --only-ticks-over 35 --timeout 300
```

`/spark health --memory --network` gives the baseline tick/CPU/memory and network view;
`--only-ticks-over 35` records a 300-second profile containing only ticks slower than
35 ms (the same baseline as ServerCore's inert `target-mspt` setting, safely under the
50 ms tick budget), so spike-heavy samples are not diluted by normal ticks. Inspect the generated report link
(or `/spark profiler open` in-game) before changing ServerCore/OPAC settings.

### Adding or updating a server mod

1. Resolve the exact Modrinth version for `26.2` + `fabric`.
2. Add/replace the row in `server/mods-manifest.tsv` with the **exact** SHA-512.
3. Put the same jar in `ready-mods/` if you want a local cache.
4. Run `cd server && sh sync-mods.sh`.
5. Never leave two copies of the same mod (Fabric aborts on duplicate mod IDs).

`sync-mods.sh` uses the `local:` prefix for the Relicbound jar
(`../dist/relicbound-1.0.0.jar`) and downloads everything else from the recorded CDN
URL.

## 4. Whitelist and client allowlist

### Vanilla whitelist

Shipped values (Mode B public launch):

```properties
white-list=false
enforce-whitelist=false
online-mode=false
enforce-secure-profile=false
```

`server/whitelist.json` and `server/ops.json` ship as empty arrays so the state is
explicit. **The server is open by default** (EasyAuth is still the password gate). Enable `white-list=true` and add players if you want invite-only admission. From the console:

```text
whitelist add <PlayerName>
whitelist list
whitelist reload
op <AdminName>
```

With `online-mode=false`, add players by their exact **cracked/SKLauncher username**
because there is no Mojang UUID check. EasyAuth is the password gate; the whitelist is the
admission gate. **Mode B username-squatting mitigation:** coordinate whitelist admission
with Discord IGN verification (match each student's exact cracked/SKLauncher username to
their Discord identity) and give newly admitted players an immediate `/register` window
before opening admission to the next batch so nobody can claim an unregistered student's
username. If you deliberately switch back to `online-mode=true` (Mode A), add players by
their Mojang name and keep EasyAuth optional.

**Shared sky arena reserve:** reserve the shared sky arena zone around
`(1600, 230, -1600)` via OPAC admin claims before opening so players cannot build or grief
there. The Architect's Scepter blocks stray building inside the protected zone.

### OP permission levels (MC 26.2)

| Level | Minecraft name | Use here |
| --- | --- | --- |
| `0` | ALL | everyone |
| `1` | MODERATORS | optional lower staff tier |
| `2` | GAMEMASTERS (`COMMANDS_GAMEMASTER`) | moderators / event staff; default granted by `op` with `server.properties op-permission-level=2`; covers `/relics`, `/whitelist`, tournament ops |
| `3` | ADMINS | admins; set `"level": 3` explicitly in curated `server/ops.json` |
| `4` | OWNERS | single owner only; set `"level": 4` explicitly in curated `server/ops.json` |

LuckPerms string nodes cannot raise vanilla command levels; keep `ops.json` small
and curated. `server/ops.json` ships as `[]`.

### Staff commands (OP level 2+)

MC 26.2 OP levels: ALL=0, MODERATORS=1, GAMEMASTERS=2 (`COMMANDS_GAMEMASTER`),
ADMINS=3, OWNERS=4. `server.properties` ships `op-permission-level=2` (the default for
moderators/event staff); admins and the owner use explicit `"level": 3` / `"level": 4`
entries in the curated `server/ops.json`.

```text
/relics start <event>         Start an event (blood_moon, blackout, supply_drop,
                             scavenger, structure_hunt, boss_raid, mythic_boss,
                             mythic_blood_moon, mythic_supply_drop, koth,
                             bounty, meteor, tourney_pvp, tourney_bracket,
                             tourney_ffa, tourney_parkour, tourney_build,
                             grand_pvp)
/relics skip                  Skip a Mythic warning / tournament countdown
/relics tp                    Teleport to the active event / arena
/relics arena <id>            Preview a structure arena (fire, ice, plains, water)
/relics parkour [course]      Preview a parkour course (line, spiral;
                             omit for a random course)
/relics reload                Reload config/relicbound/relics.json (no restart)
/relics selftest              Run the live vault/structure/relics self-test
/relics stop                  End the active event and clear arena previews
/relics unlockrelics          Skip the relic grace period
/relics testkit               Spawn a test chest and dummies
/relics give <player> <id>   Give a relic (id: arcanite_reaper, phantom_blade,
                             blackhand, soulreaper_bow, dawnbreaker,
                             whisperwind, blight_scythe, forgeheart,
                             architects_scepter, zephyr_boots)
/relics token                Give yourself 1 Relic Token
/tourney winner <player>     Crown a Building Challenge winner
```

Player-facing commands (including `/relics`, `/relics guide`, `/relics test`,
`/relics status`, `/relics submit`, `/relics leaderboard`, `/tourney join`, `/party`,
and `/quests`) are documented in [`docs/PLAYER_GUIDE.md`](PLAYER_GUIDE.md); `/relics`
is the sole Relicbound command root.

### Relicbound Option A client-mod check

`server/config/relicbound.json` ships the **Option A** profile:

```json
{
  "enableClientModCheck": true,
  "strictWhitelistMode": false,
  "requireCoreJarIntegrity": true,
  "requiredCoreModIds": ["relicbound", "bettercombat", "xaerominimap", "xaeroworldmap", "openpartiesandclaims"],
  "blockedModIds": ["freecam", "xray", "meteor-client", "baritone", "wurst", "killaura", "..."],
  "allowedModIds": ["...159 Fabric mod IDs (used by strict mode)..."],
  "allowedJarHashes": ["...78 SHA-256 hashes..."],
  "allowedOptionalModIds": []
}
```

**Why `strictWhitelistMode=false` is intentional:** public S4 lets students add
non-core client mods, so the shipped default audits extras instead of kicking them.
Core-JAR integrity (`requireCoreJarIntegrity=true` + pinned core hashes),
always-on `blockedModIds`, EasyAuth, the whitelist, GrimAC and Ledger all remain
enforced. Use `strictWhitelistMode=true` only for an exact-pack event.
**AmbientSounds stays in the base pack** (client-optional, server-unsupported) — do
not remove it.

How it works (see `RelicboundClientMod` / `RelicboundMod` / `ModWhitelist`):

* The client hashes every `mods/**/*.jar` (8 levels deep) with SHA-256 and sends the
  digest list, the loaded Fabric mod IDs, the comma-separated owner mod IDs for each
  JAR, and each JAR filename after joining. It retries every 2s until the server sends
  a `relicbound:mod_check_ack`, so a handshake sent before EasyAuth `/login` is not lost.
* **Layer 1 — core integrity** (`requireCoreJarIntegrity=true`): every id in
  `requiredCoreModIds` (always plus `relicbound`) must be present; at least one
  Relicbound-owned JAR must match a pinned hash; and every JAR owned by Relicbound or a
  required core mod must match `allowedJarHashes`. Failures name the problem:
  `missing required mod: <id>`, `unverified relicbound JAR`, or
  `modified core JAR: <file> (<owners>)`. This layer runs even when
  `strictWhitelistMode=false`.
* **Layer 2 — blacklist** (always): every mod ID, every comma-split JAR owner and every
  lowercased `.jar` filename is checked against `blockedModIds` and the built-in cheat
  tokens. A cheat JAR whose `fabric.mod.json` claims a harmless ID is rejected by its
  filename (`blocked JAR: Wurst-Client-26.2.jar`).
* **Layer 3 — audit** (accepted clients): extra non-core mod IDs and unpinned JARs are
  logged as
  `[ModCheck] AUDIT <player> joined with extra client mods (n): [...] | extra JARs (n): [...]`
  and sent to currently online OPs as a dark-gray/yellow chat line. Lunar's bundled
  `sodium`/`iris`, ReplayMod, Litematica or BetterF3 therefore pass without a kick.
  The audit is logged once per verification, and the in-game OP notice only fires on the
  player's first successful verification in that session.
* `server/client-allowlist-sha256.tsv` is the audit copy of the 78 pinned hashes
  (file name → SHA-256).

**Do not add server-only jars** (GrimAC, Ledger, Fabric Language Kotlin, Spark, Chunky,
EasyAuth, Fabric Per-Player Spawns, Let Me Despawn, Almanac/DungeonConfig, Debugify,
Ksyxis, AchievementOptimizer, Structure Layout Optimizer, ResourcefulConfig, Entity View
Distance, CrashExploitFixer, RecipeCooldown, Quick Pack, Disconnect Packet Fix,
RailOptimization) to `allowedModIds`; clients never load them, so they are not part of the
handshake. The pack's client mods are the only entries. (Modrinth marks Debugify and
Let Me Despawn `client_side = optional`, but neither jar is in the client pack, so neither
ID belongs in the allowlist.)

**If the client pack changes**, regenerate the two arrays before opening the server.
Otherwise strict-mode players get `Mod not in server whitelist` or
`Modified or unapproved mod JAR`. The current values were produced by downloading every
`mods/*.jar` listed in `pack/extracted/modrinth.index.json`, hashing with SHA-256, and
collecting Fabric mod IDs (including jar-in-jar `id` and `provides` aliases). Update
`server/client-allowlist-sha256.tsv` in the same commit as the config.

**Exact-pack events (`strictWhitelistMode: true`).** This restores the full allowlist:
every non-optional mod ID must be in `allowedModIds` and every JAR hash in
`allowedJarHashes`; an omitted hash list is rejected. `blockedModIds` and core integrity
remain enforced, and `allowedOptionalModIds` can still waive only an explicitly trusted
optional JAR. Leave it `false` for normal public play. This is a deterrent, not a
cryptographic attestation: a modified client controls the list and hashes it reports, so
the server cannot prove a client's mods. Use a server-side anti-cheat (GrimAC is bundled)
for enforcement.

**Lunar / manual Fabric users.** Build the flat drop-in zip with
`python3 pack/export_client_mods_zip.py`; it reuses/downloads every client JAR into
`pack/cache/verify/`, verifies SHA-512 against `modrinth.index.json`, adds the
Relicbound override and writes `dist/PESU-MC-S4-26.2-client-mods.zip` with 78 JARs at
the zip root. The zip is git-ignored and should be rebuilt after every mod or
Relicbound change.

### Editable tuning and loot templates (`config/relicbound/`)

Two server-owned overlays ship in `server/config/relicbound/`:

* `relics.json` — every damage, cooldown, range, radius, hit count, and multiplier for the
  combat relics lives in `config/relicbound/relics.json`. The mod ships the same file as a
  resource default (`src/main/resources/relicbound/relics.json`), so deleting the server
  copy restores the shipped values. A server copy is **not** auto-written (so a mod update
  can improve defaults without an old full copy masking new values); add only the keys you
  want to override, because the runtime file is overlaid on top of the shipped default and
  any omitted key keeps the shipped value. Apply edits live with `/relics reload`; no
  restart, world reload, or rejoin is needed. Malformed JSON or a non-numeric value is
  rejected, logged, and the previously active values stay in memory — the file is never
  partially applied. Non-weapon settings (event timers, boss HP, builder limits, mod
  checks) stay in `config/relicbound.json` and are not part of this file. The developer run
  directory ships a working copy at `run/config/relicbound/relics.json`.

  Example override that only changes the Phantom Blade blink range:

  ```json
  {
    "phantom_blade": {
      "blink": {
        "target_range": 11.0,
        "mythic_target_range": 13.0
      }
    }
  }
  ```

* `loot.json` — adds **Relic Shards** to real modded structure chest tables on the server.
  The file is generated on first launch and lists one entry per table:

  ```json
  {
    "loot_tables": [
      { "loot_table": "mes:end_rare", "chance": 0.12, "min": 1, "max": 2 },
      { "loot_table": "nova_structures:chests/lone_citadel/c_vault_boss", "chance": 0.18, "min": 1, "max": 2 }
    ]
  }
  ```

  `chance` is the per-chest-open probability (`0..1`); `min`/`max` are the stack size. Only
  IDs listed in the file are touched; an unknown table (mod not installed) is a no-op, and
  duplicate table IDs keep the first entry. Defaults cover 19 tables across Moog's End
  Structures (`mes`), Dungeons & Taverns (`nova_structures`), and Repurposed Structures;
  Better End / Better Nether do not ship chest loot tables (their content is used by
  quests and Structure Hunt instead). Injection uses Fabric `LootTableEvents.MODIFY` on
  the server; the file is read once at mod init, so **restart the server after editing it**
  (`/relics reload` reloads relic tuning only, not `loot.json`). Values are clamped to
  1..64.

Both are copies of the mod defaults (`src/main/resources/relicbound/relics.json` and
the generated `run/config/relicbound/loot.json`), so a fresh deploy behaves exactly like
the previous build. Change only the production copies under `server/config/`.

### Relicbound config reference (`config/relicbound.json`)

`config/relicbound.json` is generated on first launch and read at boot (restart after
editing). The shipped useful-settings excerpt (with full default lists; placeholder
allowlist entries shown shortened here):

```json
{
  "minEventIntervalMinutes": 60,
  "maxEventIntervalMinutes": 90,
  "minPlayersForAutoEvent": 5,
  "enableStructureHunt": true,
  "structureHuntDurationMinutes": 20,
  "structureHuntStructureIds": [
    "mes:enderkeep_courtyard",
    "mes:phantom_citadel",
    "mes:mythic_garden",
    "mes:manuscript_shrine",
    "mes:astral_hideaway",
    "mes:enderwatch_tower",
    "nova_structures:lone_citadel",
    "nova_structures:end_castle",
    "nova_structures:catacomb",
    "nova_structures:creeping_crypt",
    "nova_structures:illager_hideout",
    "nova_structures:nether_keep",
    "repurposed_structures:city_nether",
    "repurposed_structures:mansion_jungle",
    "repurposed_structures:pyramid_end",
    "repurposed_structures:mineshaft_end"
  ],
  "structureHuntBiomeIds": [
    "betterend:shadow_forest",
    "betterend:lantern_woods",
    "betterend:umbrella_jungle",
    "betterend:glowing_grasslands",
    "betterend:dragon_graveyards",
    "betternether:nether_jungle",
    "betternether:upside_down_forest",
    "betternether:soul_plain",
    "biomesoplenty:ominous_woods",
    "biomesoplenty:mystic_grove",
    "biomesoplenty:end_wilds"
  ],
  "relicGracePeriodHours": 72,
  "relicInactivityReclaimDays": 10,
  "personalRelics": true,
  "discordEventWebhookEnabled": false,
  "discordEventWebhookUrl": "",
  "relicShardCraftCost": 10,
  "zephyrMaceBonusMultiplier": 0.75,
  "bossTotemShardCost": 8,
  "bossTotemCooldownMinutes": 10,
  "normalBossEyeDropChance": 0.05,
  "mythicBossEyeDropChance": 0.50,
  "bossBaseHp": 250.0,
  "bossHpPerNearbyPlayer": 100.0,
  "mythicBossBaseHp": 450.0,
  "mythicBossHpPerNearbyPlayer": 150.0,
  "bossMaxNearbyScalingPlayers": 6,
  "bossMaxHitDamage": 55.0,
  "bossEntityIds": [
    "graveyard:nightmare",
    "graveyard:corrupted_vindicator",
    "graveyard:revenant",
    "graveyard:reaper",
    "mutantmonsters:mutant_zombie",
    "mutantmonsters:mutant_skeleton",
    "mutantmonsters:mutant_creeper"
  ],
  "mythicBossEntityIds": [
    "graveyard:lich",
    "mutantmonsters:mutant_enderman"
  ],
  "builderMaxBlocks": 64,
  "builderMaxFillBlocks": 512,
  "builderReach": 8.0,
  "kothCaptureSeconds": 90,
  "kothRadius": 4,
  "kothDecayGraceSeconds": 5,
  "kothDecayRatePercent": 50,
  "bountyDurationMinutes": 10,
  "bountyPingIntervalSeconds": 90,
  "useStructureArenas": true,
  "arenaStructures": [
    "relicbound:pvp_arena/fire",
    "relicbound:pvp_arena/ice",
    "relicbound:pvp_arena/plains",
    "relicbound:pvp_arena/water"
  ],
  "arenaX": 1600,
  "arenaZ": -1600,
  "arenaY": 230,
  "useStructureParkour": true,
  "parkourCourses": [],
  "parkourStructure": "",
  "parkourX": -1600,
  "parkourZ": -1600,
  "parkourY": 230,
  "parkourSpawn": "",
  "parkourCheckpoints": [],
  "parkourFinish": "",
  "useStructureBuildPlots": true,
  "buildPlotStructure": "relicbound:build_plot/single_plot",
  "buildPlotSpacing": 28,
  "buildPlotSlots": 20,
  "enableClientModCheck": true,
  "strictWhitelistMode": false,
  "requireCoreJarIntegrity": true,
  "requiredCoreModIds": ["relicbound", "bettercombat", "xaerominimap", "xaeroworldmap", "openpartiesandclaims"],
  "parkourDurationMinutes": 10,
  "enforceXaeroFairPlay": true,
  "blockedModIds": ["freecam", "xray", "meteor-client", "baritone", "wurst", "aristois", "liquidbounce", "chestesp", "seedcracker", "killaura", "..."],
  "allowedModIds": ["...159 Fabric mod IDs..."],
  "allowedJarHashes": ["...78 SHA-256 hashes..."],
  "allowedOptionalModIds": []
}
```

The generated file also carries duel, event-weighting, boss-HP, and optimization flags
(`duelsEnabled`, `bossBaseHp`, `mythicBossBaseHp`, `commonWeight` / `highStakesWeight` /
`mythicWeight`, and other tuning keys). The default **Option A** profile
(`strictWhitelistMode: false` + `requireCoreJarIntegrity: true`) enforces the required
core mods and pins every core JAR hash while allowing extra non-core client mods.
Accepted additions are logged as
`[ModCheck] AUDIT <player> joined with extra client mods (...)` and reported to online
OPs, so staff can spot a modified client without kicking a Lunar/ReplayMod user. To
enforce an exact client modpack for a competitive event, set `strictWhitelistMode` to
`true` and keep `allowedModIds` / `allowedJarHashes` populated with the official pack
values. Leaving both lists empty keeps only the blacklist and core-integrity layers
active. The check only runs on dedicated servers; local integrated/LAN worlds are
skipped. `allowedOptionalModIds` is the narrow trusted-optional escape hatch: a mod's
JAR hash may be unpinned, but required core IDs, protected loader IDs and every
`blockedModIds` entry can never be waived. Keep it empty for a uniform launch.

Lunar Client and manual Fabric users can generate the flat drop-in zip with
`python3 pack/export_client_mods_zip.py`; it verifies the 77 Modrinth client JARs
against `modrinth.index.json` SHA-512, adds the Relicbound override, and writes
`dist/PESU-MC-S4-26.2-client-mods.zip` (78 JARs at the zip root) for copying straight
into `mods/`. `enforceXaeroFairPlay` makes the server request Xaero Fair-Play mode,
hiding the global player radar and cave maps while leaving OPAC party/mutual-ally
markers shared through the claim/party system.

`useStructureParkour` defaults to `true`, so the Parkour event rotates across the
preloaded `relicbound:parkour` courses `line` (Parkour Line) and `spiral` (Tryzz's
Parkour Spiral); set it to `false` to use the gap-free procedural **Sky Gauntlet**
fallback instead. `useStructureBuildPlots` defaults to `true`: tournament Build
Challenges paste the bundled `build_plot/single_plot` structure; set it to `false` to
use the framed 19×19 procedural grass plot fallback (stone-brick border + corner
glowstone pillars) instead. `useStructureArenas` defaults to `true` for the Fire/Ice/Plains/Water
structure arenas and can be set to `false` for the procedural octagonal colosseum.
See [`docs/REFERENCES.md`](REFERENCES.md) and
[`docs/DEVELOPMENT.md`](DEVELOPMENT.md) for map/course sources and layout details.

Current `config/relicbound.json` balance defaults: `relicShardCraftCost=10`,
`bossTotemShardCost=8`, `relicInactivityReclaimDays=10`, `relicGracePeriodHours=72`,
`minPlayersForAutoEvent=5`, `kothCaptureSeconds=90`, `kothDecayGraceSeconds=5` (clamped
0–60), `kothDecayRatePercent=50` (clamped 10–100; 50 = 0.5 capture-sec/s), and
`zephyrMaceBonusMultiplier=0.75` (Zephyr Boots mace smash cap). KOTH uses a shared hill meter
that continues across holder changes/relays and can be finished by any uncontested player or
group, pauses while contested, and after an empty-ring grace decays slowly to a 0.0 floor
(resetting the holder to neutral). `/relics` is the sole Relicbound command root.
`config/relicbound/relics.json` defines `zephyr_boots.zephyr.mace_bonus_multiplier: 0.75`,
and its cooldown keys agree across `ability2_cooldown_seconds` and the weapon-specific
paths (`shadow_blink.*`, `vault.*`, `piercer.*`, `sunspire.*`, `r.*`, `cooldown_seconds`).

## 5. EasyAuth — the two supported deployment modes

See `server/config/EasyAuth/README.md` for the pinned artifact and config details.

EasyAuth is server-side only, requires Fabric API, and writes `config/EasyAuth/main.conf`,
`extended.conf`, and its SQLite database at **`EasyAuth/easyauth.db`** (server root) on first
boot. Pick one of the two modes below deliberately:

### Shipped S3 hardening (applies to both modes)

The bundle ships clean `main.conf` / `extended.conf` overlays; EasyAuth fills any missing
keys from its own defaults on first boot.

```hocon
# main.conf
premium-auto-login = false
offline-by-default = false
floodgate-auto-login = false
session-timeout = 0             # no persistent auto-login session (shared-PC safety)
max-login-tries = 5
kick-timeout = 120              # EasyAuth login window; ModCheck times out at 150s
hide-player-coords = false       # enable only after world-spawn is verified
world-spawn {
    dimension = "minecraft:overworld"
    x = 80.5                     # block centre of the verified S4 spawn
    y = 73.0                     # feet on top of grass_block at y=72
    z = -111.5
    yaw = 0.0
    pitch = 0.0
}
```

```hocon
# extended.conf
allow-custom-packets = false
allow-custom-packets-for-non-op = false
allowed-custom-packets = ["relicbound:mod_check"]
allow-all-packets = false
player-invulnerable = true
player-ignored = true
hide-inventory = true
teleportation-timeout-ms = 500
prevent-another-location-kick = true
min-password-length = 8
allow-case-insensitive-username = false
prevent-offline-players-with-online-usernames = true
check-offline-players-with-online-usernames = true
ip-limit {
    enabled = true
    max-accounts-per-ip = 250
    block-excess-registration = true
    notify-admins = true
    cache-expiry-seconds = 300
    max-concurrent-sessions-per-ip = 110
    exempt-ips = ["127.0.0.1", "localhost"]
    exempt-online-players = true   # only applies when premium-auto-login = true
}
```

`hide-player-coords` is deliberately **false** in the template. Turning it on teleports
unauthenticated players to `world-spawn`; only enable it after verifying that coordinate is
solid ground in the generated world (or run `/easyauth setspawn` in-game, which updates the
config and turns the flag on). Never leave EasyAuth on its built-in `(0,64,0)` default:
on this world that is a lava lake. The S4 reference spawn `(80, 72, -112)` is verified in
`world/dimensions/minecraft/overworld/region/r.0.-1.mca` (`grass_block`, with
`short_grass` + air at `y=73..74`); `x/z` are block centres and `y=73` puts feet on top of
the grass.

`allowed-custom-packets` is an **allowlist**, not a blanket switch. EasyAuth first checks
`allow-custom-packets` (false here), then still permits any payload whose identifier is in
`allowed-custom-packets`. This lets the first pre-auth `relicbound:mod_check` through
while every other custom payload from an unauthenticated client is dropped. Never replace
this with `allow-all-packets=true`.

### Mode A — premium-only (`online-mode=true`; optional alternative)

```properties
online-mode=true
enforce-secure-profile=true
white-list=false
enforce-whitelist=false
```

* Mojang is the authentication authority; only premium accounts can join.
* EasyAuth is optional in this mode: premium players are auto-logged in, so `/register` +
  `/login` are not part of the normal flow. It is safe to remove the jar.
* Whitelist is off by default; if enabled, entries are Mojang usernames/UUIDs managed by admins.

### Mode B — mixed / college clients (`online-mode=false` + EasyAuth)

```properties
online-mode=false
enforce-secure-profile=false
white-list=false
enforce-whitelist=false
```

* Mojang authentication is off, so **EasyAuth becomes the password gate**: every player
  must run `/register <password> <password>` once, then `/login <password>` on each join.
* The whitelist ships off (`white-list=false`, `enforce-whitelist=false`); EasyAuth is
  the admission gate by default. If invite-only admission is desired, enable and curate
  the whitelist by username (no Mojang UUID check).
* The shipped overlays set `max-login-tries=5`, `kick-timeout=120`,
  `reset-login-attempts-timeout=120`, `session-timeout=0`,
  `min-password-length=8`, `allow-case-insensitive-username=false`, and
  `prevent/check-offline-players-with-online-usernames=true`. The `ip-limit` block is
  NAT-safe for campus/hostel Wi-Fi (250 registrations per IP per 5 minutes, 110
  concurrent sessions per IP — 110 leaves headroom above `max-players=100`); tighten it
  only when players have unique public IPs.
* EasyAuth is the password gate; back up `EasyAuth/easyauth.db` and
  `mods/luckperms/` (LuckPerms storage) with the world. `server/backup.sh` includes both
  when present.
* **Mode B username-squatting mitigation:** coordinate whitelist admission with Discord
  IGN verification and give newly admitted players an immediate `/register` window before
  adding the next batch, so nobody can claim an unregistered student's username.
* Never run Mode B without EasyAuth (or another auth plugin): unauthenticated clients would
  otherwise be able to join under any username.
* See `server/config/EasyAuth/README.md` for the full Mode B checklist and the exact
  EasyAuth 3.5.2 class/field schema proof.

EasyAuth is optional in Mode A: stop the server, remove `easyauth-mc26.2-3.5.2.jar`, and
restart. No client change is needed in either mode.

## 6. Simple Discord Link (server-side chat bridge, shipped disabled)

Pinned artifacts (Modrinth v2 API, `game_versions=["26.2"]`, `loaders=["fabric"]`):

| Field | Value |
| --- | --- |
| Jar | `SimpleDiscordLink-Universal-3.4.5.jar` |
| Modrinth project | [`sdlink`](https://modrinth.com/mod/sdlink) (`Sh0YauEf`) |
| Version | `3.4.5` (version id `gRJBLNWh`) |
| Required dependency | `CraterLib-Fabric-26.2-3.1.3.jar` (Modrinth `Nn8Wasaq`, version `dHUgonju`) |
| Minecraft / loader | `26.2` / Fabric |
| Config | `server/config/simple-discord-link/simple-discord-link.toml` |
| Shipped state | **disabled** — blank token, blank webhooks, blank channel IDs, no bot login, no webhook calls |

Simple Discord Link and CraterLib are **server-side only** (`client_side = unsupported`).
They are intentionally absent from `server/config/relicbound.json`
(`allowedModIds` / `allowedJarHashes`) and from `server/client-allowlist-sha256.tsv`;
clients never load them. The old `dcintegration` jar and its
`config/Discord-Integration.toml` were removed.

### Why it ships disabled

The committed config is a full, zero-secret template. **Keep every table present**, even
when disabled: Simple Discord Link deserializes the TOML into `SDLinkConfig` and its
`ServerEvents.playerJoinEvent` reads `chatConfig`, `messageFormatting` and
`messageDestinations` unconditionally. A hand-trimmed file that omits those tables leaves
the fields `null` and throws
`NullPointerException: Cannot read field "formatting" because
"SDLinkConfig.INSTANCE.chatConfig" is null` on every join — even while
`general.enabled = false`. The shipped template is the complete layout, not a minimal one.

```toml
[general]
enabled = false

[botConfig]
botToken = ""

[channelsAndWebhooks.channels]
chatChannelID = ""
eventsChannelID = ""
consoleChannelID = ""

[channelsAndWebhooks.webhooks]
enabled = false
chatWebhook = ""
eventsWebhook = ""
consoleWebhook = ""

[accessControl]
enabled = false
requireDiscordMembership = false
requiredRoles = []
deniedRoles = []

[chatConfig]
playerJoin = false
playerLeave = false
playerMessages = false
discordMessages = false
formatting = false
allowMentionsFromChat = false

[messageFormatting]
playerJoined = "%player% joined the game"
playerLeft = "%player% left the game"

[minecraftCommands]
enabled = false
```

With `general.enabled = false` the bot never logs in, and with
`channelsAndWebhooks.webhooks.enabled = false` no webhook URL is used even if one is later
pasted in. `accessControl.enabled = false` means no verification gate, role checks, or
Discord membership calls. The template keeps `chatConfig.playerJoin = false` as well, so
even a mistakenly enabled bot does not announce joins until an operator opts in.

### Opt-in setup (fresh S4 credentials only)

1. Create a **new** Discord application/bot for S4 at
   <https://discord.com/developers/applications>. Do not reuse S3 tokens, webhooks, channel
   IDs, guild IDs, role IDs, or invite links.
2. Fill `botConfig.botToken` and the three IDs under
   `channelsAndWebhooks.channels` (chat is required; events/console are optional). Channel
   IDs are right-click → Copy ID with Developer Mode enabled.
3. Alternatively, leave the bot token blank and set `channelsAndWebhooks.webhooks.enabled =
   true` with fresh webhook URLs for chat/events/console. Webhooks post messages but do not
   read chat; the bot token is still required for two-way chat.
4. Set `general.enabled = true`, restart, and verify the bot is online and a chat line
   round-trips.
5. Keep the file out of shared backups/logs; it now contains a credential. Restrict the
   bot to the minimum channel permissions and do not grant Administrator.
6. If Discord is not used, leave the file as shipped (`enabled = false`). No jar removal is
   required and no client change is needed.

The config key names are Simple Discord Link's own (`botConfig`, `channelsAndWebhooks`,
`minecraftCommands`, etc.). Do not rename sections to the old `dcintegration` schema.

### Relicbound built-in Discord event webhook (opt-in, no extra plugins)

Separate from Simple Discord Link, Relicbound ships a tiny **outgoing event webhook** in
`config/relicbound.json`. It needs no Discord bot, plugin or extra mod and is **strictly
inactive by default**:

```json
{
  "discordEventWebhookEnabled": false,
  "discordEventWebhookUrl": ""
}
```

Older config copies without the keys load with these defaults (the mod adds them on its next
config save). `DiscordEventWebhook.isActive()` requires **both** `discordEventWebhookEnabled ==
true` **and** a non-blank `https://` URL, so no network request is made while either is unset.
When active, requests run fire-and-forget on a daemon thread (`relicbound-discord-webhook`)
with a 5-second timeout; failures are swallowed and never stall server ticks.

Events posted:

* **Boss Raid:** 5-minute Mythic warning (`postBossWarning`), boss spawn with coordinates
  (`postBossSpawn`), and defeat with MVP name (`postBossDefeated`).
* **Blood Moon:** start and end (`postBloodMoon`, including Mythic Blood Moon).
* **Tournaments:** match start (`postTournamentStart`) and winner + metric
  (`postTournamentWinner`).
* **Mythic holder changes:** when a Mythic Boss drops a 1-of-1 Mythic relic
  (`postMythicHolderChange`).

Enable on the live host only:

1. Create a fresh Discord channel webhook for S4 (never reuse S3 URLs).
2. Stop or edit the server only, then set both keys in the live
   `/srv/minecraft/pesu-mc-s4/config/relicbound.json` — `"discordEventWebhookEnabled": true`
   and the real `https://` Discord webhook endpoint URL.
3. Restrict file permissions (`chmod 600` on the live config) and keep it out of commits,
   screenshots and shared backups. Never commit the URL to git; the repo copy must keep the
   webhook disabled/blank.
4. Restart, trigger one event (e.g. `/relics start boss_raid`) and confirm one message lands.
   Disable by setting the flag back to `false` (or clearing the URL) and restarting.

## 7. GrimAC — status and fallback

**Confirmed: a Fabric 26.2 build exists.** Modrinth's `grimac` project publishes
`grimac-fabric-2.3.75-078259b.jar` for MC 26.2 / Fabric, built from the upstream
GrimAnticheat repository. The older "GrimAC is Paper-only" assumption is outdated.

* Jar: `server/mods/grimac-fabric-2.3.75-078259b.jar`
* SHA-512: `488df0a952787d17d43191a4dfc728d1a08077fc6c3495b5b9b033ebafd646d98fa42423f8cbdd45d77ae8c1e983408527fafa451c6edd1c0aecf30a67a4ac1d`
* URL: <https://cdn.modrinth.com/data/LJNGWSvH/versions/lRibClVX/grimac-fabric-2.3.75-078259b.jar>
* Install: already in `server/mods/`; it is **server-side only** and must not be in the
  client pack.

**GrimAC stays enabled with modded items.** The parallel source work adds a PacketEvents
guard that recognises Relicbound's custom/modded item payloads before Grim's packet
checks see them, so `/relics testkit` and relic items do not produce false kicks/flags. The
shipped `config/GrimAC/database.yml` still has `database.enabled: false` (see below); the
guard is independent of the datastore. If the guard is ever reverted, keep GrimAC in
alert-only mode until the custom payloads are exempted again.

The shipped `config/GrimAC/config.yml` matches the 2.3.75 default except
`alerts.print-to-console: false` and `check-for-updates: false`. First boot generates the
rest of `config/GrimAC/` (messages/localisation). Tune with `/grim`, `/grim reload`,
`/grim verbose`, `/grim alerts`. Start with alerts/defaults, test on real clients, and
raise `max-transaction-time` (default 60) if high-ping players time out. Keep
`experimental-checks: false` initially. Detailed tolerance guidance and the fallback
procedure are in `server/config/GrimAC/README.md`.

### SQLite / v2 datastore warning (static inspection, no server boot)

GrimAC 2.3.75's datastore lives in `config/GrimAC/database.yml` (upstream default is
embedded in the jar under `database/en.yml`). The Fabric artifact does **not** bundle the
`org.sqlite.JDBC` driver, so the default `routing` (violation/session/player-identity →
`sqlite`) logs:

```text
[grim-datastore] SQLite JDBC driver missing: org.sqlite.JDBC
[grim-datastore] no v2 routes installed
```

The warning comes from `SqliteBackendV2` (`org.sqlite.JDBC` / `jdbc:sqlite:`) failing to
create the V2 backend; no routes are then registered. The routed backend file is
`config/GrimAC/databases/sqlite.yml` (`sqlite.path: data/history.v1.db`). **Live checks,
alerts, verbose output and exemptions are unaffected** — only persistent violation history
is lost.

The shipped fix is `server/config/GrimAC/database.yml` with:

```yaml
database:
  enabled: false
```

`DataStoreLifecycle` then logs `[grim-datastore] disabled in database.yml - skipping
storage init` and never touches SQLite. The display-only `server-name` is
`PESU-MC-S4`. Persistent violation history and legacy history/migration commands are
unavailable by design; live `/grim alerts`, `/grim verbose`, and all checks keep
working. Staff investigate flags with live `/grim alerts`,
`grep -i grim logs/latest.log`, and Ledger rollback/audit — do not instruct staff to
run history/migration commands. To re-enable history later, install a matching
`sqlite-jdbc` jar or route to a networked backend, set `enabled: true`, and restart.
Full key notes are in `server/config/GrimAC/README.md`.

**Day-1 punishment behavior:** only `BadPackets` kicks (at `80:40`); `Simulation`, `Reach`,
`Hitboxes`, and `Misc` are alert/log-only with deduplicated log intervals, and no group
auto-bans. Review `/grim alerts`, `grep -i grim logs/latest.log`, and Ledger before acting.

**Fallback:** stop, remove the GrimAC jar, restart. The Relicbound handshake, Mode B whitelist +
EasyAuth gate, and log/rollback tooling remain. GrimAC is deliberately not a hard
dependency.

No additional Fabric anticheat is hard-depended on. If GrimAC proves too noisy, the
Relicbound handshake plus vanilla whitelist is the baseline; other server-side Fabric
options exist (e.g. the SS Anti-Cheat Stack) but are not installed.

## 8. Chunky pre-generation and world border

**#1 launch-night stability gate:** complete Chunky pre-generation of the inner launch hub
and apply `worldborder set 20000` **before** public opening for 100 players at
`simulation-distance=12`. Opening early without the pre-gen/border in place is the most
common cause of launch-night tick spikes and chunk-generation lag.

The shipped `server.properties` has `max-world-size=29999984` (vanilla max). In Minecraft
this value is a **radius cap**, so `worldborder set 20000` (**20,000 blocks across**,
±10,000 radius) and any future expansion are never clipped at 5,000 as they would be with
the old `max-world-size=5000`.

**Chunky is server-only** (`Chunky-Fabric-1.5.116.jar`, Modrinth project `chunky`,
version `4TTPJJVn`). It is not in the client `.mrpack`, `server/config/relicbound.json`,
or `server/client-allowlist-sha256.tsv`. Never add it to the client allowlist.

Set the border explicitly after first boot (console/op); it is persistent in `level.dat`:

```text
worldborder center 0 0
worldborder set 20000
worldborder get
```

| Phase | Command | Border width | Radius from center |
| --- | --- | --- | --- |
| Launch (initial) | `worldborder set 20000` | 20,000 blocks | ±10,000 blocks |
| Optional later expansion | `worldborder set <diameter> 600` (e.g. `30000 600`) | 30,000 blocks | ±15,000 blocks |

`worldborder set <diameter> <seconds>` animates the change over that many seconds, so a
later expansion grows smoothly over 10 minutes instead of snapping. Because
`max-world-size=29999984` is the vanilla max radius cap, both the 20,000 initial border and
future expansions are valid without restarting the server.

All eight default `DuelArenaPool` sky slots (up to radius ~3,000 around spawn) fit
comfortably inside the ±10,000 initial border and are protected by the Architect's Scepter
sky-zone guard.

If spawn is not at `0,0`, center the border on spawn instead of `0 0`.

### Pre-gen radii vs. the initial border

The **initial border is 20,000 blocks across (±10,000 radius)**, but do **not** pre-generate
that whole area up front on a **100 GB total disk** server with `KEEP=3` backups: a full
±10,000 pre-gen is ~16× the area of the default 2,500-radius hub (roughly 400M blocks),
would take far too long, and could exhaust the disk. Pre-generate only an inner
**launch-hub radius of 2,500–3,500** around spawn before opening (default `2500`; raise
toward `3500` only if pre-gen time and `df -h` have ample headroom). Players can still
explore the full ±10,000 border; chunks outside the pre-gen hub generate on demand.

The Nether is 8:1 and the End is mostly main-island early on, so they need less radius than
the Overworld:

| Dimension | `chunky radius` | Why |
| --- | --- | --- |
| Overworld | **2500–3500** (default 2500) | inner launch hub inside the 20,000-block border; keeps the default 25M-block pre-gen modest for the 100 GB disk |
| Nether | **1250** | 8:1 mapping; covers the early play area and most of the ±10,000 Overworld radius |
| End | **1500** | main island + first outer islands; raise to 2500 if disk allows |

```text
# Overworld — inner launch hub (2,500 radius; up to 3,500 if time/disk allow)
chunky world minecraft:overworld
chunky center 0 0
chunky radius 2500
chunky start
chunky progress

# Nether
chunky world minecraft:the_nether
chunky center 0 0
chunky radius 1250
chunky start
chunky progress

# End
chunky world minecraft:the_end
chunky center 0 0
chunky radius 1500
chunky start
chunky progress
```

When extending the pre-gen hub or expanding the border later, pre-generate only the new
ring in the background rather than the whole area again. Example for extending the
Overworld hub to 3,500:

```text
chunky world minecraft:overworld
chunky center 0 0
chunky radius 3500
chunky start
chunky progress
```

Controls:

```text
chunky pause
chunky continue
chunky cancel
chunky progress
```

`chunky pause` / `chunky continue` / `chunky cancel` control a run. Expect several hours
and multiple GB of world data for 25M blocks (2,500 radius); a 3,500 radius is ~2× the
area, and a full ±10,000 border is ~16× the area of the 2,500 hub — do not pre-generate
the whole 20,000-block border up front on the 100 GB disk. Watch `chunky progress` and free
disk (keep ≥ 10 GB free after pre-gen; backups default to `KEEP=3` with a 5 GB floor).
Pre-generate **before** each expansion, and avoid running a full pre-gen during a live
event. If disk pressure starts, `chunky pause` (instead of cancel) and move older backups
off-host.

See [`docs/LAUNCH_CHECKLIST.md`](LAUNCH_CHECKLIST.md) §1.8–1.9 for the launch-day
pre-gen/border sequence.

## 9. Backups and restore

`server/backup.sh` is POSIX `sh`, cron-friendly, and idempotent, right-sized for the
production host's **100 GB total disk storage**:

* Archives the world directory (following `level-name`), `config/`, `server.properties`,
  whitelist/ops/ban files, `usercache.json`, `eula.txt`, `mods-manifest.tsv`,
  `EasyAuth/easyauth.db`, and `mods/luckperms/luckperms-h2-v2.mv.db` when present.
* Writes `backups/relicbound-<UTC timestamp>.tar.gz` via a temp file + rename, so a failed tar
  never leaves a truncated archive.
* Verifies the temp archive with `tar -tzf` and requires `server.properties` plus the
  `level-name` world directory entry before publishing it.
* Writes a standard `<archive>.sha256` sidecar (`<hash>  <basename>`); rotation removes
  the sidecar with its archive.
* Keeps the newest **3** archives by default (`KEEP=3`); logs to `backups/backup.log`.
* Enforces **`MIN_FREE_MB=5120`** (5 GB free-space floor): below the floor it rotates old
  archives down to the newest one, re-checks, and skips the run if space is still low, so
  backups can never exhaust the 100 GB disk.
* Uses a `mkdir` lock so overlapping cron runs skip instead of corrupting each other.
* `umask 077` keeps player data private; `SERVER_DIR` can override the bundle root.

**RCON is disabled** (`enable-rcon=false` in `server.properties`), so never use RCON to
quiesce. For a consistent live backup use `server/quiesce-backup.sh`, which always resumes
via an EXIT trap even when the backup fails:

```bash
# Default: systemctl stop pesu-mc-s4 -> backup.sh -> systemctl start pesu-mc-s4
sh server/quiesce-backup.sh

# Console-FIFO mode: save-off -> save-all flush -> wait 3s -> backup -> save-on
CONSOLE_FIFO=/run/pesu-mc-s4/console.fifo sh server/quiesce-backup.sh

# Custom Crafty/console hooks (both required)
QUIESCE_CMD='crafty stop mc' RESUME_CMD='crafty start mc' sh server/quiesce-backup.sh
```

For a stopped-server backup, stop the service and run `server/backup.sh` directly.

Cron (every 8 hours with `KEEP=3` — or use the daily `15 4 * * *` schedule — plus a
daily off-host copy; use absolute paths):

```cron
# 8-hourly local rotation via quiesce-backup.sh: ~24h history kept in 3 archives
15 */8 * * * cd /srv/minecraft/pesu-mc-s4 && KEEP=3 nice -n 19 ./quiesce-backup.sh >> backups/cron.log 2>&1
# Daily off-host copy (rsync/S3/restic)
30 3 * * *   rsync -a --delete /srv/minecraft/pesu-mc-s4/backups/ backup@backup.example.org:/srv/backups/pesu-mc-s4/
```

**Restore drill:** `server/restore-drill.sh` validates a backup without touching the live
server. It checks the optional `.sha256` sidecar, tests `tar -tzf`, rejects absolute/`..`
paths and links/special files, extracts into an isolated scratch directory, and verifies
`server.properties` + the world directory:

```bash
sh server/restore-drill.sh backups/relicbound-YYYYMMDDTHHMMSSZ.tar.gz
# optional explicit scratch dir / keep scratch:
sh server/restore-drill.sh backups/relicbound-YYYYMMDDTHHMMSSZ.tar.gz /srv/restore-check --keep
```

**Launch preflight:** `server/preflight-world.sh [world-dir]` checks the static bundle
(`server.properties` preset/distances/`max-players`/border cap/whitelist/RCON off/
`op-permission-level=2`, OPAC sharing flags, parkour archive + installed regions, sky-arena
coords, optional `worldborder.dat`) and exits nonzero on any `FAIL`.

Restore:

```bash
cd /srv/minecraft/pesu-mc-s4
sh server/restore-drill.sh backups/relicbound-YYYYMMDDTHHMMSSZ.tar.gz   # verifies sidecar/archive + scratch extract
sha256sum -c backups/relicbound-YYYYMMDDTHHMMSSZ.tar.gz.sha256           # sidecar check from backups/
# stop the server first (sudo systemctl stop pesu-mc-s4)
mv world world.broken.$(date -u +%Y%m%dT%H%M%SZ)
tar -xzf backups/relicbound-YYYYMMDDTHHMMSSZ.tar.gz -C .
chown -R minecraft:minecraft world config EasyAuth mods/luckperms server.properties whitelist.json ops.json
# start the server and verify with /seed, /worldborder get, and a login test
```

Copy archives (+ `.sha256` sidecars) off-host daily (rsync/S3/restic) — a backup on the
same disk is not disaster recovery. Local `KEEP=3` is short on purpose for the 100 GB disk,
so the off-host copy is the long-term recovery point.

## 10. Verification commands

Run from the repository root:

```bash
sh -n server/backup.sh server/quiesce-backup.sh server/restore-drill.sh \
  server/preflight-world.sh server/sync-mods.sh server/install-parkour-dimension.sh
bash -n server/backup.sh
find server/config -name '*.json' -print0 | xargs -0 -n1 python3 -m json.tool > /dev/null
sh server/preflight-world.sh         # static bundle checks (add a world path for world checks)
python3 pack/verify_pack.py --ci     # offline: build/libs vs dist JAR, 78 hashes vs allowlist TSV, mrpack
ls -l server/mods ready-mods
cd server && sh sync-mods.sh          # re-verifies every SHA-512 and is a no-op when complete
```

Expected:

* Both syntax checks exit 0.
* Every `server/config/**/*.json` parses — including `relicbound.json`,
  `relicbound/relics.json`, `relicbound/loot.json`, `toms_storage.json`, and
  `entity-view-distance.json`.
* `server/config/servercore/{config,optimizations}.yml`, `server/config/GrimAC/config.yml`,
  `server/config/ledger.toml`, `server/config/openpartiesandclaims-server.toml`,
  `server/config/travelersbackpack-server.toml`, and `server/config/recipecooldown.toml`
  parse as YAML/TOML; `server.properties` contains `simulation-distance=12`,
  `view-distance=12`, `sync-chunk-writes=false`, `region-file-compression=lz4`,
  `max-players=100`, `max-chained-neighbor-updates=1000000`, and keeps
  `pause-when-empty-seconds=60` and `level-type=wover\:normal`.
* `relicbound.json` has `strictWhitelistMode=false` (intentionally kept for extra
  student client mods), `requireCoreJarIntegrity=true`,
  `enforceXaeroFairPlay=true`, `useStructureBuildPlots=true`, `parkourDurationMinutes=10`,
  159 allowed IDs and 78 hashes; the Discord event webhook stays disabled/blank by default
  (`discordEventWebhookEnabled=false`, `discordEventWebhookUrl=""`).
* `server.properties` has `op-permission-level=2`; `server/EasyAuth/extended.conf` has
  `min-password-length = 8`; `GrimAC/database.yml` has `database.enabled: false` and
  `server-name: "PESU-MC-S4"`; `luckperms/setup-groups.txt` does not grant a
  Ledger purge node.
* `server/mods` contains **97** jars (88 base + 9 S4 server-only additions); `ready-mods`
  contains the extras/cache.
* `sync-mods.sh` ends with `Server mods are complete.`

Quick consistency checks:

```bash
# Every server jar matches the manifest:
cd server && while IFS="$(printf '\t')" read -r f s h src url; do
  case "$f" in ''|'#'*) continue;; esac
  [ "$(sha512sum "mods/$f" | cut -d' ' -f1)" = "$h" ] || echo "BAD $f"
done < mods-manifest.tsv

# Every allowlisted hash is present in the audit TSV:
python3 - <<'PY'
import json
cfg=json.load(open('server/config/relicbound.json'))
tsv={l.rstrip('\n').split('\t')[1] for l in open('server/client-allowlist-sha256.tsv')
     if '\t' in l and not l.startswith('#')}
print('config==audit:', set(cfg['allowedJarHashes'])==tsv)
PY
```

Zero-secret audit (must print `none`):

```bash
grep -rniE 'discord\.com/api/webhooks|discord\.gg/|api\.pesumc\.top|FabricProxy-Lite|25566' server/config
grep -rniE '(botToken|webhook|apiKey|api_key|token|secret|password)\s*[=:]\s*"[^"]+"' server/config
grep -rniE '(channelID|channel_id|guildID|guild_id|roleID|role_id)\s*[=:]\s*[0-9]{5,}' server/config
```

`server/config/**/*.json5` and `*.toml` are not covered by `python3 -m json.tool`; the
shipped `neruina.json5`, `sparsestructures.json5`, `simple-discord-link.toml`,
`recipecooldown.toml`, `ledger.toml`, `openpartiesandclaims-server.toml`, and
`travelersbackpack-server.toml` are valid syntax and are re-read by their mods on startup.
The servercore/GrimAC YAML files can be checked with `python3 -c 'import yaml; ...'` and
the TOML files with `python3 -c 'import tomllib; ...'`.

## 11. Manual checklist before opening

- [ ] Java 25 and Fabric loader 0.20.1 installed.
- [ ] `server/` copied to the production directory; `sync-mods.sh` reports complete.
- [ ] EULA accepted.
- [ ] Whitelist populated with Mode B username-squatting mitigation (Discord IGN
  verification + immediate `/register` window); `ops.json` curated with explicit levels
  (moderators/event staff 2, admins 3, owner 4) and at least one staff member opped.
- [ ] `server.properties op-permission-level=2` present; `server/ops.json` has no
  accidental owner level.
- [ ] `sh server/preflight-world.sh world` exits 0.
- [ ] Shared sky arena zone around `(1600, 230, -1600)` reserved with OPAC admin claims;
  Architect's Scepter blocks stray building there.
- [ ] `player-idle-timeout=0` in `server.properties` (AFK farms preserved; `20` only as an
  optional emergency lever near 95–100 players).
- [ ] Launch mode is **Mode B**: `online-mode=false`, `enforce-secure-profile=false`,
  `white-list=false`, `enforce-whitelist=false`; EasyAuth `/register`/`/login` tested.
- [ ] `worldborder center 0 0` then `worldborder set 20000` applied (20,000 blocks across,
  ±10,000 radius); any later expansion command scheduled if planned.
- [ ] **#1 launch-night stability gate:** Chunky inner launch-hub pre-gen (Overworld radius
  2,500–3,500, Nether 1,250, End 1,500) finished at 100% and `worldborder set 20000`
  applied before public opening for 100 players at `simulation-distance=12`; full 20k
  border is not bulk-pregen'd, so disk stays under the 100 GB cap with `KEEP=3` backups.
  Chunky `1.5.116` is server-only and absent from the client allowlist.
- [ ] `server/config/relicbound.json` allowlists match `pack/extracted/modrinth.index.json` (and the rebuilt mrpack).
- [ ] `config/relicbound/relics.json` / `loot.json` reviewed; `/relics reload` tested.
- [ ] Simple Discord Link left disabled (blank token/webhooks/channel IDs) or freshly
  configured for S4; no S3 Discord credentials in the repo.
- [ ] Relicbound Discord event webhook left disabled (`discordEventWebhookEnabled=false`,
  blank URL) or freshly enabled on the live host only; no webhook URL committed.
- [ ] `config/EasyAuth/{main,extended}.conf` reviewed (`session-timeout=0`,
  5 tries, `kick-timeout=120`, `min-password-length=8`, `teleportation-timeout-ms=500`,
  verified `world-spawn`, `allowed-custom-packets=["relicbound:mod_check"]`, NAT-safe
  `ip-limit` with `max-accounts-per-ip=250` and
  `max-concurrent-sessions-per-ip=110`).
- [ ] World created with `level-type=wover\:normal` (BetterEnd/BetterNether biomes enabled).
- [ ] `easyauth.db` (`EasyAuth/`) and `mods/luckperms/` included in backups and restore tests.
- [ ] `config/luckperms/setup-groups.txt` imported; `default`/`mod`/`admin` groups verified
  (`mod` has explicit Ledger nodes but **no Ledger purge node**).
- [ ] Option A rationale confirmed: `strictWhitelistMode=false` is intentionally kept for
  student-added client mods; core JAR integrity, `blockedModIds`, EasyAuth, whitelist,
  GrimAC and Ledger remain. `AmbientSounds` stays in the base pack.
- [ ] `config/GrimAC/punishments.yml` reviewed (Day-1 alert-heavy, no auto-ban); staff have
  `grim.alerts`. `database.enabled: false` + `server-name: PESU-MC-S4` confirmed; staff use
  live `/grim alerts`, logs and Ledger (persistent `/grim history` unavailable).
- [ ] `server/pesu-mc-s4.service` (or the Crafty Controller execution command above)
  installed, enabled, and tested for a clean stop/start (Java 25 Generational ZGC, equal
  `-Xms16G -Xmx16G`, `-XX:SoftMaxHeapSize=14G`, `-XX:+UseZGC`,
  `-XX:+UseCompactObjectHeaders`, `-XX:+AlwaysPreTouch`, `-XX:+UseTransparentHugePages`,
  `-XX:ConcGCThreads=2`, `MALLOC_ARENA_MAX=2`; no `-XX:+ZGenerational`).
- [ ] `<world>/noportals.json` left at defaults (portals enabled) unless a portal-lock
  phase is intentional.
- [ ] `config/servercore/{config,optimizations}.yml` (parity-focused defaults:
  villager lobotomy / breeding-cap / activation-range `enabled: false` with boss
  exclusions kept ready, `fast-biome-lookups: false`, `reduce-sync-loads: true`,
  `cache-ticking-chunks: true`, `autosave-interval-seconds: 300`, `dynamic.enabled: false`
  with `default-values.CHUNK_TICK_DISTANCE: 12` and `MOBCAP_PERCENTAGE: 100`; accepted
  minor trade-offs include XP/item merge radii and Clumps/Let Me Despawn/Ksyxis/RecipeCooldown),
  `config/entity-view-distance.json` (`mode: "disabled"`),
  `config/recipecooldown.toml`, `config/neruina.json5`, `config/vmp.properties`,
  `config/sparsestructures.json5`, `config/invrestore/config.json`,
  `config/skinrestorer/config.json` reviewed.
- [ ] `config/ledger.toml` (`batchSize = 4000`, `batchDelay = 40`, `autoPurgeDays = 30`,
  parkour world + ambient source blacklists), `config/toms_storage.json`
  (`invConnectorScanRange = 16`, `onlyTrims = false`, `runMultithreaded = false`,
  `basicHopperCooldown = 10`), `config/travelersbackpack-server.toml` (magnet 10 / refill
  5 tick rates), `config/relicbound.json` (`optimizePathfindingBackoff = false`,
  `optimizeThirdPartyTickHogs = false`, 11 parity-safe flags `true`),
  `config/GrimAC/config.yml` (console alerts + update check off), and
  `config/openpartiesandclaims-server.toml` (`autosaveInterval = 20`) reviewed; baseline
  `/spark health --memory --network` captured.
- [ ] Public address `pesumc.top` ("PESU MC S4") stamped into both
  `pack/PESU-MC-S4-26.2.mrpack` and `dist/PESU-MC-S4-26.2.mrpack` by
  `tools/set-pack-server.py`; clients instructed to import the exact `.mrpack` and reimport
  after an address change.
- [ ] GrimAC tested with alerts; punishments/rollback policy agreed.
- [ ] Right-sized backup cron installed for the 100 GB disk (8-hourly `15 */8 * * *` or
  daily `15 4 * * *` with default `KEEP=3`, `MIN_FREE_MB=5120` floor, and
  `quiesce-backup.sh` for live runs); one restore checked with
  `sh server/restore-drill.sh <archive>` (PASS) and one real restore drill tested.
- [ ] Off-site backup target configured.
- [ ] Firewall exposes only 25565/tcp (and UDP 24454 for Simple Voice Chat if used).
- [ ] `docs/LAUNCH_CHECKLIST.md` Day-0/Day-1 items completed.

## 12. Troubleshooting

| Symptom | Cause / fix |
| --- | --- |
| `Mod not in server whitelist: <id>` / `Blocked mod` | Option A audits extra non-core mods unless blocked; a blocked mod or strict-mode mismatch requires removing it / reimporting the exact mrpack. Do not disable the core-integrity or blacklist layers. |
| `Modified core JAR` / `Missing required mod` | Core pack JAR tampered or missing. Reimport the official pack; core integrity runs even with `strictWhitelistMode=false`. |
| `Modified or unapproved mod JAR detected` | Client jar hash mismatch. Re-download the pack; if the pack was rebuilt, regenerate `allowedJarHashes` and `client-allowlist-sha256.tsv`. |
| `Missing official PESU MC S4 client modpack` | Client handshake never arrived within the 150s server timeout (2s retry cadence). Ensure `relicbound` is in the client `mods/` and `enableClientModCheck=true`. If EasyAuth is enabled, see the note below. |
| Duplicate mod / crash on boot | Two copies of one jar in `mods/`. Keep exactly the manifest set. |
| `Unsupported class file major version` | Wrong Java. Use Java 25. |
| GrimAC false positives | Remove the GrimAC jar (fallback) or tune `max-transaction-time`; test before punishments. If `/relics testkit` flags appear, confirm the PacketEvents modded-item guard is present (see §7). |
| `SQLite JDBC driver missing` / `no v2 routes installed` | Expected with the shipped `config/GrimAC/database.yml` (`database.enabled: false`, `server-name: PESU-MC-S4`). The Fabric jar has no sqlite-jdbc; live checks still run, only persistent `/grim history` is unavailable. Use live `/grim alerts`, `grep -i grim logs/latest.log`, and Ledger rollback/audit; do not tell staff to run history/migrate commands. |
| `preflight-world.sh` fails | Fix the reported `FAIL` line before opening (commonly `level-type`, distances, `max-world-size`, OPAC sharing flags, parkour regions, or sky-arena coords). `WARN` items are optional/missing world-state notes. |
| Discord bot offline / no messages | This is expected while `general.enabled = false` in `config/simple-discord-link/simple-discord-link.toml`. To opt in, add fresh S4 credentials and set `enabled = true`; see §6. |
| Relicbound event webhook silent | Expected unless `discordEventWebhookEnabled: true` AND `discordEventWebhookUrl` is a non-blank `https://` URL in `config/relicbound.json`. Check the live config and server log for `[DiscordWebhook]` debug lines; see §6. |
| Simple Discord Link config ignored / migrated | The file must stay under `config/simple-discord-link/` with the `[general]`/`[botConfig]`/`[channelsAndWebhooks]`/`[accessControl]`/`[minecraftCommands]` sections. Do not use the old `dcintegration` schema. |
| Portals still work (or are locked) unexpectedly | `no-portals` reads `<world>/noportals.json`, not `config/`. Check `/noportals option <nether|end|endGateway>`; defaults are `false` (portals enabled). |
| A ticking entity is quarantined | Neruina logged and isolated a repeatedly-throwing ticking object. Inspect the log, fix/remove the source, then restart; `auto_kill_ticking_entities` and `kill_players_instead` ship `false`. |
| Waystones/Traveler's Backpack missing on server | Run `sync-mods.sh`; these are in the manifest. |
| Backup fails / tar-list verification fails / low-disk skip | Check `backups/backup.log`; for live servers run `server/quiesce-backup.sh` (systemd stop/backup/start, paired `QUIESCE_CMD`/`RESUME_CMD`, or `CONSOLE_FIFO` save-off/save-all/save-on — never RCON, it is disabled). Bad temp archives are deleted, not published. |
| Need to test a backup | `sh server/restore-drill.sh backups/<archive>.tar.gz` verifies the `.sha256` sidecar, tar integrity/unsafe paths and extracts into isolated scratch (checks `server.properties` + world dir). |

## 13. Launch docs, tools and service files

| File | Purpose |
| --- | --- |
| [`docs/LAUNCH_CHECKLIST.md`](LAUNCH_CHECKLIST.md) | Day-0/Day-1 public launch runbook: Mode B auth, whitelist + username-squatting mitigation, LuckPerms import, Chunky pre-gen, 20,000 initial border, pack stamper, systemd, right-sized 100 GB backups, rollback plan. |
| [`docs/PLAYER_GUIDE.md`](PLAYER_GUIDE.md) | Student guide: SKLauncher/Prism/Modrinth App install, cracked `/register` + `/login`, anti-cheat rules, 1C+1U Relics, Quest Book, duels/queues/kits/parties/spec/tourneys, Simple Voice Chat. |
| [`tools/set-pack-server.py`](../tools/set-pack-server.py) | Writes MC 26.2 raw-NBT `servers.dat` (`0a 00`, not gzip) and repacks `pack/PESU-MC-S4-26.2.mrpack` from `pack/extracted/`. |
| [`server/pesu-mc-s4.service`](../server/pesu-mc-s4.service) | systemd unit: Java 25 Generational ZGC sized for `pesumc.top` (`-Xms16G -Xmx16G -XX:SoftMaxHeapSize=14G`, `-XX:+UseZGC`, `-XX:+UseCompactObjectHeaders`, `-XX:+UseTransparentHugePages`, `-XX:ConcGCThreads=2`), `MALLOC_ARENA_MAX=2`, `User=minecraft`, journald, graceful SIGINT stop, Crafty Controller command and G1GC fallback in header. |
| [`server/config/luckperms/setup-groups.txt`](../server/config/luckperms/setup-groups.txt) | Paste-ready `default`/`mod`/`admin` LuckPerms groups, including `grim.alerts`, explicit Ledger nodes (**no Ledger purge node**), `invrestore.*`, `chunky.command`, EasyAuth and voice-chat nodes; staff also need vanilla OP level 2 (admins 3, owner 4 explicit in `ops.json`). |
| [`server/quiesce-backup.sh`](../server/quiesce-backup.sh) / [`server/restore-drill.sh`](../server/restore-drill.sh) | Live-safe backup wrapper (systemd/`QUIESCE_CMD`+`RESUME_CMD`/`CONSOLE_FIFO`, exit-trap resume) and isolated restore verification drill. |
| [`server/preflight-world.sh`](../server/preflight-world.sh) | Static bundle + optional world launch-readiness checks; exits nonzero on `FAIL`. |
| [`server/config/GrimAC/punishments.yml`](../server/config/GrimAC/punishments.yml) | Day-1 alert-heavy punishment template: no auto-ban; only `BadPackets` kicks at `80:40`; `Simulation`/`Reach`/`Hitboxes`/`Misc` are alert/log-only with deduplicated log intervals. |

Quick verification:

```bash
# manifest and jars agree (expect 97 / 97)
awk 'NF && $0 !~ /^#/' server/mods-manifest.tsv | wc -l
ls server/mods/*.jar | wc -l

# Chunky is server-only
grep -rni chunky server/client-allowlist-sha256.tsv server/config/relicbound.json pack/extracted || echo "chunky absent from client files (good)"

# Server icon is a 64x64 RGBA PNG
python3 - <<'PY'
from PIL import Image
im = Image.open('server/server-icon.png')
assert im.size == (64, 64) and im.mode == 'RGBA' and im.format == 'PNG'
print('server-icon OK', im.size, im.mode)
PY

# YAML/JSON syntax
python3 - <<'PY'
import json, yaml
json.load(open('server/config/relicbound.json'))
yaml.safe_load(open('server/config/GrimAC/punishments.yml'))
print('configs parse OK')
PY
```

## 14. Relicbound raid phases, leaderboards and weapon mechanics

### Telegraphed Boss Raid phases

`EventManager` tracks per-boss state for both normal and Mythic raids and resets it at event
start/finish. Phase thresholds are pure helpers (`EventManager.bossPhaseForHealthFraction`):
`> 0.50` = phase **0** (normal), `<= 0.50` = phase **1**, `<= 0.25` = phase **2**.

* **Phase 1 (HP ≤ 50%):** broadcasts `⚠ Mythic Boss gathers destructive energy — move back!`
  with a wither/beacon sound, then schedules a **40-tick (2.0s) expanding 6.0b warning ring**
  pulsing every 4t. On impact it resolves a **jumpable 6.0b shockwave** (±2.0y vertical
  envelope, **5.0 damage** + knockback, line-of-sight checked) and spawns **3 thematic
  minions** nearby (tracked as event guards and cleaned up with the event).
* **Phase 2 (HP ≤ 25%):** broadcasts `🔥 Mythic Boss is ENRAGED!`, applies Strength II/Speed II,
  emits red/glowing dust pulses every **8t**, and every **12s (240t)** starts a **20t
  warning ring** followed by a **4.5b ground hazard blast** (line-of-sight checked). Pending
  telegraphs clear on boss death/event end.
* **Boss scaling and hit cap:** `bossMaxNearbyScalingPlayers` (default **6**) caps HP scaling
  to the eligible Survival players within 64 blocks of the boss's current position; health is
  rescaled once per second while preserving the health fraction. `bossMaxHitDamage` (default
  **55** raw, after difficulty scaling, before armor; 0 disables) clamps direct hits from the
  active boss, preventing the Graveyard Lich's 70-damage hunting hit from one-shotting full
  Prot IV netherite.
* **Boss death:** `bossDamageByPlayer` (`Map<UUID, Double>`) determines the **MVP** (top
  damage contributor). The kill is recorded with `RelicboundMod.STATE.recordBossKill(uuid,
  name)` and MVP with `recordBossMvp(uuid, name)`, announced in chat, and posted to the
  opt-in Discord hook (`postBossDefeated`). Mythic drops also call `postMythicHolderChange`.

### Leaderboard hooks (`/relics leaderboard`)

`TournamentManager` persists parkour best times and tournament wins in
`world/data/relicbound_tournament_stats.json` and exposes read-only helpers for the command
layer:

```java
public List<Map.Entry<String, Double>> topParkourBestSeconds(String courseId, int limit)
public List<Map.Entry<String, Integer>> topTournamentWins(int limit)
```

`topParkourBestSeconds` returns `(playerName, seconds)` sorted fastest/ascending (`line`,
`spiral`, or `sky_gauntlet` fallback course ids); `topTournamentWins` returns
`(playerName, wins)` sorted descending. UUIDs resolve through online player cache,
persisted leaderboard names, then `RelicboundState.displayName`. Solo parkour practice
(`/relics parkour`) is timed practice only and does **not** write to the persistent
leaderboard; official tournament runs record leaderboard times, and only completed
tournament wins count for win totals.

### Simplified 5-Second Rule weapon summary

All seven combat relics are **Two-Handed (no offhand)**; melee passives require a ≥85%
full-charge swing and share an 8-tick per-attacker gate. `R` is Ability 2.

* **Arcanite Reaper:** Storm Charge 0→3 (Mythic 0→4); full charge → 120° Arcing Cleave
  (4.0b/4.5b, +3.0/+3.5); `R` (9s/8s) → 2t 10b Chain Tempest, 3 targets (Mythic 4),
  no Slowness; Mythic 3s Afterstorm.
* **Phantom Blade:** rear / post-Blink Shadow Strike +3.5 (+4.0 Mythic); `R` (8s/7s) →
  4t Shadow Blink behind target (9b/6.5b; Mythic 10.0b/7.5b), 4s Snapback; kill grants
  2.5s Speed I + 40% refund (Mythic 3.5s/60%, 2.5s floor); Mythic Judgement Slash + Cut Scar.
* **Blackhand:** 3 hits (3 Mythic) light Cinder (0.3s fuse 4.0/4.5 in 2.8b/3.2b); `R`
  (13s/11s) → Molten Vault into 4.5b/5.0b Seismic Slam for 4.0/5.0 (1.8b vertical,
  3b headroom), shield halves, ceilings refund; fireless Fissure.
* **Soulreaper Bow:** full draw applies 1 Soul Mark (6s/8s); 2nd mark detonates 2.5 AP
  (3.5 Mythic) + bounces 1.25/1.75; `R` (14s/12s) → 6t Soul Piercer (28b/34b,
  5.0/6.0 + 2.0/2.5 per mark, 0.55× per wall max 2, obsidian stops, shield blocks 60%);
  close Repulse; Mythic Licht Regen.
* **Dawnbreaker:** every 3rd hit Radiant Strike (+2.5 + 2.5 burst, ally heal 4.0/self 1.5);
  `R` (18s) → 8s 4.5b Sunspire (ramping Sunburn, ally buffs, recall 35%, 3-hit shatter).
* **Whisperwind:** Tailwind 0→3 (+0.6 dmg / +3% speed per stack); `R` (10s) → 3t
  Skyward Javelin (18b) pins 2s entity/2.5s terrain, `R` again to zip (step-assist),
  3.5 armor-piercing impale refunds 35%.
* **Blight Scythe:** ≥2.0b tip Blight (max 3), Execute 25%→37%
  (2.5/3.5/4.5/5.5, 7.0 boss cap); `R` (10s) → boomerang (2.5 out / 1.0 apex / 3.5 AP
  return), return-only heal (cap 4.0), 25% catch refund.
* **Utility/tool (3):** Forgeheart (tree felling up to 32 logs + auto-smelt, sneak normal,
  mines 10% slower than netherite), Zephyr Boots (Speed I, no fall damage, Wind Dash
  double-jump, `Shift+R` Updraft; Mace smash bonus ×0.75 while worn), and Architect's
  Scepter (free Chapter 1 — Nether Pioneer reward, exempt from the 1C+1U slot, build GUI/undo).

The player-facing quick sheet is [`docs/PLAYER_GUIDE.md`](PLAYER_GUIDE.md). Anvil-renaming
relics hides cosmetic Easter eggs; do not document the secret reskin names in player docs.
