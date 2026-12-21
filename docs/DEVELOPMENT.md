# Relicbound — Development Guide

Developer guide for building, testing, packaging, and maintaining the Relicbound
Fabric mod for **Minecraft 26.2 / Fabric / Java 25**.

Related documents:

- [`README.md`](../README.md) — project landing page and essential commands.
- [`docs/PLAYER_GUIDE.md`](PLAYER_GUIDE.md) — player install, relics, quests, events.
- [`docs/SERVER_OPS.md`](SERVER_OPS.md) — server architecture, mods, config, backups.
- [`docs/LAUNCH_CHECKLIST.md`](LAUNCH_CHECKLIST.md) — Day-0/Day-1 launch runbook.
- [`docs/C1_REAL_CLIENT.md`](C1_REAL_CLIENT.md) — real-client verification runbook.
- [`docs/REFERENCES.md`](REFERENCES.md) — design references and asset attributions.
- [`dist/PACK_NOTES.md`](../dist/PACK_NOTES.md) — pack contents, hashes, and verification.

## Repository structure

A rough map of the top-level layout:

```text
chaos-protocol-26.2/
├── src/
│   ├── main/java/com/relicbound/   mod source (packages below)
│   ├── main/resources/                assets, data, shipped defaults
│   ├── test/                          JUnit 5 unit tests
│   └── gametest/                      Fabric in-world GameTests
├── server/                            live server config + ops scripts
├── pack/                              unpacked pack source + .mrpack
├── dist/                              built release artifacts
├── ready-mods/                        legacy staged mod JARs
├── tools/                             authoring / packaging / playtest scripts
├── docs/                              operator, player, and developer documentation
├── .github/                           CI workflow
└── build.gradle, settings.gradle, gradle.properties, gradlew, gradle/
```

### `src/main/java/com/relicbound/`

Mod entrypoints (`RelicboundMod`, `RelicboundClientMod`,
`RelicboundCommands`) plus feature packages:

- `relic/` — relic roster, items, player state, weapon ability engine.
- `duel/` — 1v1 duels, queues, parties, arenas, kits, wagers, stats.
- `event/` — hourly world event scheduler and event logic.
- `tournament/` — tournament manager, brackets, parkour courses, crash-safe
  vault.
- `quest/` — quest book screen, quest manager and progress.
- `client/` — client-side state and screens (e.g. Architect GUI).
- `net/` — custom payloads for mod check, HUD, quests, Architect sync, Zephyr.
- `mixin/` + `compat/` — mixins and compatibility guards (Waystones, GrimAC,
  PacketEvents, damage/explosion hooks).
- `config/` — config model backing `config/relicbound.json`.
- `util/` — tuning, mod whitelist, loot injection, sounds, save queue,
  loadout/backpack rules and other shared helpers.

### `src/main/resources/`

- `assets/relicbound/` — item models, textures, `lang`, `sounds.json` and
  synthesized `sounds/weapon/` cues.
- `data/relicbound/weapon_attributes/` — Better Combat reach/preset files.
- `data/relicbound/structure/` — bundled `.nbt` structures for
  `parkour/`, `pvp_arena/` and `build_plot/`.
- `data/minecraft/tags/item/` — enchantability tags for the relic roster.
- `relicbound/relics.json` — shipped default weapon tuning (overlaid by the
  server copy when present).
- `fabric.mod.json` and `relicbound.mixins.json` — mod metadata and mixin
  config.

### `src/test/` and `src/gametest/`

- `src/test/java` — JUnit 5 unit tests, run by `./gradlew test`, `cleanTest test`,
  and `build`.
- `src/gametest/java` — Fabric in-world GameTests, run by
  `./gradlew runGameTest` and wired into `build`.

### `server/`

Deployment-ready server files:

- `mods-manifest.tsv` — pinned mod list used by `sync-mods.sh`.
- `sync-mods.sh` — idempotent SHA-512-verified mod downloader.
- `backup.sh` — right-sized backup helper (default `KEEP=3`, `MIN_FREE_MB=5120`
  floor); verifies the tar listing before publishing and writes a `.sha256` sidecar.
- `quiesce-backup.sh` — live-safe backup wrapper: systemd stop/backup/start by
  default, or `QUIESCE_CMD`/`RESUME_CMD` hooks, or a console FIFO sending
  `save-off` / `save-all flush` / `save-on` (RCON is disabled).
- `restore-drill.sh` — verifies a backup archive + `.sha256` sidecar and test-extracts
  it into an isolated scratch directory without touching the live server.
- `preflight-world.sh` — static bundle + optional world readiness check
  (`server.properties`, OPAC defaults, parkour regions, sky-arena coords, border).
- `install-parkour-dimension.sh` — installs the preloaded parkour dimension regions.
- `server.properties`, `ops.json`, `whitelist.json`, `client-allowlist-sha256.tsv`.
- `pesu-mc-s4.service` — systemd unit for the live server.
- `config/` — per-mod config for Relicbound, EasyAuth, GrimAC, LuckPerms,
  ServerCore, VMP, SimpleDiscordLink, InvRestore, SkinRestorer, Neruina,
  SparseStructures and related plugins.
- `server/mods/` and `server/backups/` are **git-ignored** (regenerated locally).

### `pack/`, `dist/` and `ready-mods/`

- `pack/extracted/` — unpacked pack source (`modrinth.index.json` +
  `overrides/`); git-ignored and regenerated.
- `pack/PESU-MC-S4-26.2.mrpack` — the packed Modrinth modpack;
  `pack/verify_pack.py` and `pack/verification.json` check it.
- `dist/` — release outputs: `relicbound-1.0.0.jar`, the `.mrpack`, notes,
  pack verification and the generated `PESU-MC-S4-26.2-client-mods.zip`
  (78 flat JARs for Lunar/manual Fabric; git-ignored).
- `ready-mods/` — legacy staging folder of downloaded mod JARs.

### `tools/`

Authoring and packaging helpers:

- `set-pack-server.py` — stamp raw-NBT `servers.dat` and sync both `pack/` and
  `dist/` `.mrpack` archives.
- `build_parkour_courses.py` — parkour structure generation.
- `import_weapon_models.py` — weapon model/texture importer.
- `validate_assets.py` — asset JSON/PNG validation used by CI.
- `playtest-staging/` and `playtest-client-bridge/` — **dev-only** headless
  playtest harnesses (build output and logs are git-ignored).

### `docs/`

- `PLAYER_GUIDE.md` — player-facing controls and features.
- `SERVER_OPS.md` — server operations runbook.
- `DEVELOPMENT.md` — this developer guide.
- `LAUNCH_CHECKLIST.md` — go-live steps.
- `C1_REAL_CLIENT.md` — real-client test notes.
- `REFERENCES.md` — design references and adopted features.

### `.github/` and Gradle files

- `.github/workflows/build.yml` — CI with commit-SHA-pinned actions: runs
  `./gradlew build` (JUnit 5 + 46 required Fabric GameTests), asset validation,
  `pack/verify_pack.py --ci`, and a `release-gate` job that extracts the
  tracked `.mrpack`, exports the client zip, runs full `verify_pack.py`, and
  reruns tests with the real ZIP so no checks are skipped.
- `build.gradle`, `settings.gradle`, `gradle.properties`, `gradlew`,
  `gradlew.bat`, `gradle/` — the Gradle build and wrapper (wrapper pins
  `distributionSha256Sum`).

### Git-ignored local folders

Generated at build/run time and not committed: `.gradle/`, `build/`, `run/`,
`logs/`, `server/mods/`, `server/backups/`, `pack/extracted/` and `pack/cache/`.

## Build and tests

```bash
./gradlew build
```

`build` compiles the mod, runs the JUnit 5 suite and Fabric GameTests, and
assembles the jar at `build/libs/relicbound-1.0.0.jar`. The jar works on both
client and dedicated server; the client entrypoint provides the HUD, Architect
GUI, ghost preview, double-jump input, quest book, and visual Relic Codex screen.

JUnit 5 unit tests only:

```bash
./gradlew cleanTest test
```

Focused GameTest run (uses the same `build/gametest` server cache):

```bash
./gradlew runGameTest
```

The GameTest source set lives in `src/gametest/java`; JUnit tests live in
`src/test/java`. The current suite includes **46 required GameTests**; a
failing test fails `./gradlew build` and CI.

### Current verified status

As of commit `686b3e9`:

- **471 JUnit** tests passing (`./gradlew cleanTest test`).
- **46 Fabric GameTests** passing (`./gradlew runGameTest` and `build`).
- **Pack verification:** `pack/verify_pack.py` 86/86 + 7/7 passed.
- **CI:** 8/8 checks passed.
- Asset validation: 54 JSON + 33 PNG, 0 errors, 0 warnings.

## CI and verification

- `.github/workflows/build.yml` pins every GitHub Action to a commit SHA, and
  the Gradle wrapper pins `distributionSha256Sum`.
- The `build` job runs `./gradlew build` (JUnit 5 + 46 Fabric GameTests),
  `python3 tools/validate_assets.py`, `python3 pack/verify_pack.py --ci`, and
  shell syntax checks for `server/*.sh`.
- `pack/verify_pack.py --ci` checks `build/libs/relicbound-1.0.0.jar` against
  `dist/relicbound-1.0.0.jar`, verifies all 78 `allowedJarHashes` match
  `server/client-allowlist-sha256.tsv`, and validates the tracked `.mrpack` and
  manifest rows offline.
- The `release-gate` job extracts the tracked `.mrpack`, exports the client
  mods zip, runs full `pack/verify_pack.py`, and reruns the tests with the real
  exported ZIP present so ZIP-dependent checks do not skip.

Real-client acceptance testing (two clients, relic movesets, Better Combat
attributes, GrimAC, Waystones, loot injection, TPS) is documented in
[`docs/C1_REAL_CLIENT.md`](C1_REAL_CLIENT.md). Production ops and configuration
live in [`docs/SERVER_OPS.md`](SERVER_OPS.md) and
[`docs/LAUNCH_CHECKLIST.md`](LAUNCH_CHECKLIST.md).

## Release, pack, and hash sync workflow

### Pack and artifact layout

- `pack/extracted/` — unpacked Modrinth pack source (`modrinth.index.json` +
  `overrides/`), regenerated locally and git-ignored.
- `pack/PESU-MC-S4-26.2.mrpack` — packed Modrinth modpack tracked in git.
- `dist/` — release outputs:
  - `relicbound-1.0.0.jar` — built mod jar copy.
  - `PESU-MC-S4-26.2.mrpack` — release pack copy, kept byte-identical to `pack/`.
  - `PESU-MC-S4-26.2-client-mods.zip` — git-ignored flat drop-in zip (78 JARs at
    the zip root) for Lunar Client and manual Fabric installs.
  - `pack-verification.json` — machine-readable verification summary.
  - `PACK_NOTES.md` — packaging notes, replacements, client additions, hashes.
- `ready-mods/` — legacy download/cache staging folder for server extras and
  pack dependencies.

### Packaging scripts

- `python3 pack/verify_pack.py` — full verification: downloads/caches client
  JARs and checks all sha1, sha512, and byte sizes against `modrinth.index.json`
  (86/86 passed + 7/7 archive/allowlist checks), reporting to
  `dist/pack-verification.json` / `pack/verification.json`.
- `python3 pack/verify_pack.py --ci` — offline CI mode: compares
  `build/libs/relicbound-1.0.0.jar` with `dist/relicbound-1.0.0.jar`, checks all
  78 `allowedJarHashes` against `server/client-allowlist-sha256.tsv`, and
  validates the tracked `.mrpack` and manifest rows without network access.
- `python3 pack/export_client_mods_zip.py` — verifies the 77 Modrinth client JARs
  against `modrinth.index.json` SHA-512, adds the Relicbound override, and
  writes `dist/PESU-MC-S4-26.2-client-mods.zip` (78 flat JARs).
- `python3 tools/set-pack-server.py "PESU MC S4" "pesumc.top"` — writes
  raw-NBT `pack/extracted/overrides/servers.dat`, repacks
  `pack/PESU-MC-S4-26.2.mrpack`, and syncs the identical stamped archive to
  `dist/PESU-MC-S4-26.2.mrpack`. Run with `--dry-run` first when changing the
  address; never commit secrets or private IPs.
- `python3 tools/import_weapon_models.py` — imports and recolors 3D Blockbench
  weapon models/textures into the `relicbound` namespace.
- `python3 tools/build_parkour_courses.py` — parkour structure generation.

### After a code or mod-pack change

1. Run `./gradlew build` and the verification gates.
2. Copy `build/libs/relicbound-1.0.0.jar` to
   `pack/extracted/overrides/mods/relicbound-1.0.0.jar` (and `dist/`).
3. Refresh hashes in `dist/pack-verification.json`,
   `pack/verification.json`, `server/mods-manifest.tsv`,
   `server/client-allowlist-sha256.tsv`, and `server/config/relicbound.json`
   (`allowedJarHashes` / `client-allowlist-sha256.tsv` stay in sync).
4. Repack `pack/PESU-MC-S4-26.2.mrpack`, sync `dist/PESU-MC-S4-26.2.mrpack`,
   and regenerate `dist/PESU-MC-S4-26.2-client-mods.zip`.
5. Re-run `python3 pack/verify_pack.py`, `python3 pack/verify_pack.py --ci`,
   `python3 tools/validate_assets.py`, and update `dist/PACK_NOTES.md`.
6. Never commit Discord tokens, webhooks, private IPs, or runtime databases.

## Developer architecture notes

### Better Combat attributes

When **Better Combat** is installed, combat feel comes from
`data/relicbound/weapon_attributes/<item>.json`. Every weapon relic and its
Mythic variant has a parent preset and a tuned reach bonus:

| Item | Better Combat parent | Range bonus |
| --- | --- | --- |
| `stormcaller_axe` | `double_axe` | +0.15 |
| `mythic_arcanite_reaper` | `double_axe` | +0.20 |
| `phantom_blade` | `katana` | +0.05 |
| `mythic_phantom_blade` | `katana` | +0.10 |
| `bloodfang_mace` | `hammer` | +0.12 |
| `mythic_blackhand` | `hammer` | +0.15 |
| `dawnbreaker` | `claymore` | +0.25 |
| `whisperwind` | `spear` | +0.55 |
| `blight_scythe` | `scythe` | +0.55 |
| `soulreaper_bow` | `bow_two_handed_heavy` | inherited |
| `mythic_soulreaper_bow` | `bow_two_handed_heavy` | inherited |

These files are inert without Better Combat, so the mod has no hard dependency.
The item attack-speed modifiers themselves stay in `RelicboundItems` (the parent
file only controls reach, hitbox shape, and swing animation).

`betterCombatOnlyRelicWeapons=true` (the default in `config/relicbound.json`)
whitelists Better Combat weapon attributes to `relicbound:*` items only. Vanilla
swords/axes/tridents/bows/maces and other modded weapons resolve `null` weapon
attributes and fall through to vanilla animations, reach, cooldowns and hitboxes.
Set it to `false` on both sides to restore the old all-weapon Better Combat
behavior. The filter is applied in `BetterCombatWeaponWhitelistMixin` and skips
non-Relicbound registration/sync as well as item lookup.

### Weapon models and combat implementation

All relic weapons use 3D Blockbench item models (not flat sprites), including
dedicated pull models for the Mythic Soulreaper Bow. Models and textures are
imported and recolored from **Zerotekz's Blades of War 2** via
`tools/import_weapon_models.py`; texture namespaces are rewritten to
`relicbound` so the pack is self-contained. See
[`docs/REFERENCES.md`](REFERENCES.md) for attribution and sound cues.

**Weapon Rework v2:** every combat weapon is rebuilt around a clean full-charge
swing. Melee passives only fire at **≥85% attack charge** with an internal
**8-tick per-attacker gate**, so spam-clicking cannot stack passive hits. Bonus
damage lands first, then the vanilla swing resolves; a proc only clears
invulnerability when it actually dealt damage. All seven combat weapons are
**Two-Handed (no offhand)**; shared 1.5s displacement lockout covers Zephyr
dash/updraft, Blink/Snapback, Javelin zip, and Vault; Updraft cancels an armed
Vault for a 50% refund. Relic AoE abilities are ally-safe and line-of-sight
checked; the Soul Piercer beam is the deliberate exception (55% per wall, two
walls max, stops at obsidian, 60% blocked by a facing shield). Tuning defaults
live in `relicbound/relics.json` and are overlaid by
`config/relicbound/relics.json`; see [`docs/SERVER_OPS.md`](SERVER_OPS.md) for
the config workflow.

### Arena maps, parkour, and build plots

The PvP tournament places one of four themed `.nbt` arena maps at `arenaX,
arenaY, arenaZ`: **Fire**, **Ice**, **Plains**, and **Water**. They are imported
from the MIT-licensed [PVP Arena](https://modrinth.com/mod/pvp-arena) datapack
and bundled under `data/relicbound/structure/pvp_arena/`. The map is pasted
during the signup phase (so the paste does not stall the live match) and cleared
after the match, restoring any pre-existing blocks. Set `useStructureArenas` to
`false` to use the procedural octagonal colosseum instead. See
`THIRD_PARTY_NOTICES.md` for the MIT attribution.

The **Parkour** event runs in the preloaded, permanently mob-free
**`relicbound:parkour`** void dimension (Option 1) with two full courses and a
**10:00** race timer: **`line`** (*Parkour Line*, CurseForge `1384111`) and
**`spiral`** (*Tryzz's Parkour Spiral*, CurseForge `1262775`). Natural spawns
are blocked by `ParkourMobBlockMixin`, and any mob saved in an old region file
is discarded on chunk load. The dimension region files ship in
`server/parkour-world/parkour-regions.tar.gz`; install them with
`sh server/install-parkour-dimension.sh <world_dir>` so
`<world>/dimensions/relicbound/parkour/region/*.mca` exist alongside a normal
`sh server/sync-mods.sh` run. The script never writes to the Overworld
`<world>/dimensions/minecraft/overworld/region/`. A random course is picked each
event by default; list ids in `parkourCourses` to limit the rotation, or preview
one explicitly with `/relics parkour line` / `/relics parkour spiral`.
`data/relicbound/parkour/courses.json` retains an emergency `.nbt` fallback if
the dimension regions are missing; set `useStructureParkour = false` for the
procedural **Sky Gauntlet** fallback (four themed stages, three checkpoint pads,
finish gate, finish timer). The optional `parkour/jump_orion.nbt` TF2-style
wind-charge/mace course remains available by pointing `parkourStructure` at
`relicbound:parkour/jump_orion`.

The **Build Challenge** uses one 26×27×26 plot cropped from the **Build Battle
Arena** datapack, placed once per player. Explosions cannot destroy blocks
during a Build match, and players cannot edit another player's plot.

### Tournament crash-safe vault

Before a match clears any inventory, the full player state (items, armor,
offhand, XP, health, food, effects, selected slot, dimension, position) is
written to `world/data/relicbound_tournament_snapshots.json`. If the server
crashes, the file survives and is restored on the next server start (online
players) or when each pending player joins. Normal match end/cancel also
restores and deletes the entry. This is the primary crash-recovery path; no
physical vault room is needed.

### Player state and profile saves

Quest progress is stored per player in `world/relicbound_quests.json`; existing
quest IDs and saves remain compatible, and legacy Architect's Scepter claims are
migrated once on login. Tournament and parkour leaderboard stats persist in
`world/data/relicbound_tournament_stats.json`.
