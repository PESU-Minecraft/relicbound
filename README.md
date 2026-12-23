# Relicbound

Relicbound for Minecraft 26.2 (Fabric) — a survival SMP season layer with relic
hunting, tiered world events, boss raids, tournaments, and a Quest Book. Built for
the **PESU MC S4** season, usable on any Fabric 26.2 server.

## What it is

Relicbound adds tiered world events, boss raids, ten custom relics, a multi-block
builder tool, and an in-game Quest Book to a Minecraft 26.2 Fabric server. Relics,
weapons, and events are data-driven and reloadable in game, the client gets custom
HUDs, screens, and weapon models, and the server bundle ships hardened for a public
campus SMP. The mod runs on both client and dedicated server; the client-mod check
runs only on dedicated servers.

- **Tiered events & Mythic variants** — hourly Common, High-Stakes, and Mythic events
  (Blood Moon, Blackout, Supply Drop, Scavenger Rush, Structure Hunt, King of the Hill,
  Bounty Hunt, Meteor Shower, Boss Raids) with week-scaled rewards.
- **10 relics + 4 Mythic relics** — seven Two-Handed Better Combat weapons, Forgeheart,
  Zephyr Boots, and the Architect's Scepter, with full-charge movesets, reproducible
  tuning overrides, and a visual Relic Codex.
- **3D boss raids & assists** — telegraphed 50% / 25% HP phases, MVP and assist rewards,
  boss leaderboards, Mythic 1-of-1 drops, and an opt-in Boss Summon Totem.
- **PvP, Parkour, and Build tournaments** — four themed PvP arenas, preloaded Parkour
  Line / Spiral courses, protected build plots, and crash-safe inventory snapshots.
- **Quest Book + daily quests** — seven tabs, chapter progression, End-eye hints, a
  rotating 21-quest daily pool, pack-content objectives, and daily streak rewards.
- **Anti-cheat, hardening & QoL** — Option A client mod check, GrimAC + Ledger, Mode B
  EasyAuth + whitelist, backups/restore drills, and a laptop-friendly modpack.
- **Fair-play maps & claims** — Xaero's Minimap / World Map in Fair-Play mode with Open
  Parties and Claims party/claim sharing and `/party` groups.

## At a glance

| Item | Value |
| --- | --- |
| Platform | Minecraft **26.2**, Fabric Loader 0.20.1 |
| Runtime | **Java 25** on client and server |
| Mod | `relicbound-1.0.0.jar` (client + dedicated server) |
| Server address | `pesumc.top` ("PESU MC S4") |
| Client pack | `dist/PESU-MC-S4-26.2.mrpack` / `dist/PESU-MC-S4-26.2-client-mods.zip` |
| License | MIT (third-party assets listed in `THIRD_PARTY_NOTICES.md`) |

## Quick start

### Players

1. Install **Java 25** and a **Minecraft 26.2** Fabric instance (Fabric Loader 0.20.1);
   import **`dist/PESU-MC-S4-26.2.mrpack`** in your launcher (SKLauncher, Prism, or
   Modrinth App).
2. Lunar Client / manual Fabric users can instead copy the flat JARs from
   **`dist/PESU-MC-S4-26.2-client-mods.zip`** into `mods/`. Keep the core mods exact and
   do not mix in your own copies.
3. Restart the client, connect to **`pesumc.top`** ("PESU MC S4"), and run
   `/register <password> <password>` on first join. Later joins use `/login <password>`;
   run `/logout` on shared or lab PCs.

Player install, controls, relic kits, quests, events, and fixes:
[`docs/PLAYER_GUIDE.md`](docs/PLAYER_GUIDE.md).

### Server

1. Install **Java 25**, then from `chaos-protocol-26.2/server/` run
   **`./setup-server.sh`**. It prompts for the bind IP, ports, voice-chat host and
   EULA, downloads/verifies Fabric 26.2 + all server mods, generates the first-boot
   world and preloaded parkour dimension, and runs preflight. For automation use
   `--non-interactive --accept-eula` (see [`server/README.md`](server/README.md)).
2. Start with `./start.sh` or install the bundled `pesu-mc-s4.service` systemd unit
   for `/srv/minecraft/pesu-mc-s4`. Configure whitelist/ops, auth, pre-generation,
   and backups before opening.

Server architecture, config, and operations:
[`docs/SERVER_OPS.md`](docs/SERVER_OPS.md). Day-0/Day-1 launch steps:
[`docs/LAUNCH_CHECKLIST.md`](docs/LAUNCH_CHECKLIST.md).

## Essential commands

`/relics` is the sole Relicbound command root.

| Command | What it does |
| --- | --- |
| `/relics` | View the Relic Codex plus your Shards and Tokens |
| `/relics guide` | Open the visual Relic Codex |
| `/relics info <relic_id>` | Open the Codex focused on one relic (for example `phantom_blade`) |
| `/relics test` | Enter your isolated weapon test range (`/relics test leave` exits) |
| `/relics status` | Show the active event and timer |
| `/relics submit` | Turn in Scavenger Rush items / claim a Structure Hunt |
| `/relics leaderboard` | Boss MVPs, parkour records, and tournament wins |
| `/tourney join` | Join an active opt-in tournament |
| `/party` | Party management (or press `Home` for the OPAC party screen) |
| `/quests` | Open the Quest Book (also `J`) |
| `/relics selftest` | Staff: run the live vault/structure/relics self-test |
| `/relics blocktest [report\|undo]` | Admin (permission level 3+): build/restore a modded shape test lane and audit proxy shape matching |

More player and staff commands, configuration, and rules live in the docs below.

## Controls at a glance

| Input | Action |
| --- | --- |
| `R` | Use the held relic's ability; with the Scepter, open the build GUI |
| `Shift + R` | Zephyr Boots Updraft (even while holding a Combat Relic) |
| `J` | Open the Quest Book |
| `M` | Open Xaero's World Map; drag to claim chunks where allowed |
| `Home` / `'` | OPAC party screen / OPAC main menu |
| `C` | Hold to zoom (Zoomify) |
| `F8` | Tom's Simple Storage terminal |
| `/relicbound hud <corner>` | Move or hide the relic/event HUD (`bottom_right`, `bottom_left`, `top_right`, `top_left`, `off`) |

## Documentation

| Document | Purpose |
| --- | --- |
| [`docs/PLAYER_GUIDE.md`](docs/PLAYER_GUIDE.md) | Player install, controls, relics, quests, events, and troubleshooting |
| [`docs/SERVER_OPS.md`](docs/SERVER_OPS.md) | Server architecture, mods, config, backups, security, and staff commands |
| [`docs/DEVELOPMENT.md`](docs/DEVELOPMENT.md) | Repository structure, build/CI, tests, packaging, and release/hash sync |
| [`docs/LAUNCH_CHECKLIST.md`](docs/LAUNCH_CHECKLIST.md) | Day-0/Day-1 launch runbook, pre-gen, border, backups, and rollback |
| [`docs/C1_REAL_CLIENT.md`](docs/C1_REAL_CLIENT.md) | Real-client verification runbook and test matrix |
| [`docs/REFERENCES.md`](docs/REFERENCES.md) | Design references, asset credits, and adopted features |
| [`dist/PACK_NOTES.md`](dist/PACK_NOTES.md) | Pack contents, client additions, hashes, and verification notes |

## Need help?

- Player install, controls, relic kits, and Day-1 fixes:
  [`docs/PLAYER_GUIDE.md`](docs/PLAYER_GUIDE.md#day-1-quick-fixes)
- Launch, pre-generation, backups, and rollback:
  [`docs/LAUNCH_CHECKLIST.md`](docs/LAUNCH_CHECKLIST.md)
- Server config, mod check, security, and troubleshooting:
  [`docs/SERVER_OPS.md`](docs/SERVER_OPS.md)
- Real-client verification runbook:
  [`docs/C1_REAL_CLIENT.md`](docs/C1_REAL_CLIENT.md)

## Build & verify

```bash
./gradlew cleanTest test          # JUnit 5 unit tests
./gradlew build                   # compile, JUnit, Fabric GameTests, assemble jar
./gradlew runGameTest             # focused Fabric GameTest run
python3 tools/validate_assets.py  # asset JSON/PNG validation
python3 pack/verify_pack.py --ci  # offline pack/JAR/allowlist checks
```

See [`docs/DEVELOPMENT.md`](docs/DEVELOPMENT.md) for JUnit/GameTests details, pack
scripts (`verify_pack.py`, `export_client_mods_zip.py`, `set-pack-server.py`), the
release/hash sync workflow, and current verified counts (471 JUnit, 46 GameTests,
86/86 + 7/7 pack, 8/8 CI as of `686b3e9`).

## License & credits

MIT — see [`LICENSE`](LICENSE). Third-party asset attributions are in
[`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md); design references and adopted
features are in [`docs/REFERENCES.md`](docs/REFERENCES.md).
