# Relicbound

A Fabric mod for **Minecraft 26.2** that adds tiered world events, boss raids,
relic hunting, a multi-block builder tool, and an in-game quest book to a
survival SMP.

Built for the **PESU MC S4** season, but usable on any Fabric 26.2 server.

## Repository Structure

A rough map of the top-level layout:

```text
relicbound-26.2/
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
├── docs/                              operator and player documentation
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

- `src/test/java` — JUnit 5 unit tests, run by `./gradlew test` and `build`.
- `src/gametest/java` — Fabric in-world GameTests, run by
  `./gradlew runGameTest` and wired into `build`.

### `server/`

Deployment-ready server files:

- `mods-manifest.tsv` — pinned mod list used by `sync-mods.sh`.
- `sync-mods.sh` — idempotent SHA-512-verified mod downloader.
- `backup.sh` — right-sized backup helper (default `KEEP=3`, `MIN_FREE_MB=5120` floor); verifies the tar listing before publishing and writes a `.sha256` sidecar.
- `quiesce-backup.sh` — live-safe backup wrapper: systemd stop/backup/start by default, or `QUIESCE_CMD`/`RESUME_CMD` hooks, or a console FIFO sending `save-off` / `save-all flush` / `save-on` (RCON is disabled).
- `restore-drill.sh` — verifies a backup archive + `.sha256` sidecar and test-extracts it into an isolated scratch directory without touching the live server.
- `preflight-world.sh` — static bundle + optional world readiness check (`server.properties`, OPAC defaults, parkour regions, sky-arena coords, border).
- `server.properties`, `ops.json`, `whitelist.json`,
  `client-allowlist-sha256.tsv`.
- `pesu-mc-s4.service` — systemd unit for the live server.
- `config/` — per-mod config for Relicbound, EasyAuth, GrimAC, LuckPerms,
  ServerCore, VMP, SimpleDiscordLink, InvRestore, SkinRestorer, Neruina,
  SparseStructures and related plugins.
- `server/mods/` and `server/backups/` are **git-ignored** (regenerated
  locally).

### `pack/`, `dist/` and `ready-mods/`

- `pack/extracted/` — unpacked pack source (`modrinth.index.json` +
  `overrides/`); git-ignored and regenerated.
- `pack/PESU-MC-S4-26.2.mrpack` — the packed Modrinth modpack; `verify_pack.py`
  and `verification.json` check it.
- `dist/` — release outputs: `relicbound-1.0.0.jar`, the `.mrpack`, notes,
  pack verification and the generated `PESU-MC-S4-26.2-client-mods.zip`
  (78 flat JARs for Lunar/manual Fabric; git-ignored).
- `ready-mods/` — legacy staging folder of downloaded mod JARs.

### `tools/`

Authoring and packaging helpers:

- `set-pack-server.py` — stamp raw-NBT `servers.dat` and sync both `pack/` and `dist/` `.mrpack` archives.
- `build_parkour_courses.py` — parkour structure generation.
- `import_weapon_models.py` — weapon model/texture importer.
- `playtest-staging/` and `playtest-client-bridge/` — **dev-only** headless
  playtest harnesses (build output and logs are git-ignored).

### `docs/`

- `LAUNCH_CHECKLIST.md` — go-live steps.
- `PLAYER_GUIDE.md` — player-facing controls and features.
- `SERVER_OPS.md` — server operations runbook.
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

## Features

### Relicbound events
- Hourly world events with Common, High-Stakes, and Mythic tiers, plus
  week-scaled rewards as the season progresses.
- Blood Moon, Blackout, Supply Drop, Scavenger Rush, Structure Hunt, King of
  the Hill, Bounty Hunt, Meteor Shower, Boss Raids, and opt-in PvP / Parkour /
  Building tournaments.
- **Structure Hunt** targets a real installed modded structure or biome
  (Moog's End Structures, Dungeons &amp; Taverns, Repurposed Structures, Better
  End, Better Nether, Biomes O' Plenty). Reach it and run `/relics submit` while
  standing inside to win 1 Relic Token + 2 Shards + 8 Diamonds. Missing mods
  are skipped at selection time; no hard dependency.
- Mythic variants with warnings, enrage phases, and better rewards.
- Server-wide boss bar, titles, countdowns, and atmospheric Blood Moon /
  Blackout screen vignettes.

### Boss raids & assists
- **Boss Summon Totem:** craft with `/relics craft totem` (**8 Relic Shards**)
  and right-click in the Overworld to start a Boss Raid on demand.
- **Telegraphed raid phases:** at **50% HP** the boss warns chat, plays a
  wither/beacon cue and paints a 40-tick expanding 6.0b warning ring (pulsing
  every 4t); impact unleashes a jumpable 6.0b shockwave (±2.0y, 5.0 damage +
  knockback, LOS-checked) and spawns 3 thematic minions. At **25% HP** the boss
  enrages (Strength/Speed), emits red/glowing pulses every 8t and every 12s
  telegraphs a 4.5b ground hazard blast with a 20t warning ring first.
- Boss damage is tracked on a leaderboard (`bossDamageByPlayer`); the **#1
  damage contributor (MVP)** claims the primary loot and the **1-of-1 Mythic
  roll**, and is announced/recorded as MVP (`recordBossKill` / `recordBossMvp`).
  The killing blow earns a separate bonus + kill credit (no kill-stealing), and
  assisting players (≥10% max HP) also receive Shards, Diamonds, and event
  rewards. View career stats with `/relics leaderboard`.
- Boss raids can drop uncollected **End Remastered** eyes: 5% per Normal Boss
  Raid and 50% per Mythic Boss Raid. **Eye hints are locked by default**;
  unlock one for **1 Relic Shard** with the **Hint** button in the Quest Book
  or `/quests unlockhint <eye_id>`. `/quests eyes` lists every missing eye,
  showing `[FOUND]`, `[HINT]`, or `[LOCKED]` status.
- **Boss roster:** The Graveyard (`lich`, `nightmare`, `corrupted_vindicator`,
  `revenant`, `reaper`) plus **Mutant Monsters** (`mutant_zombie`,
  `mutant_skeleton`, `mutant_creeper`, `mutant_enderman`). The Lich and the
  Mutant Enderman headline the Mythic pool; the other mutants join normal boss
  raids. All modded bosses are **immune to sunlight**, scaled by Relicbound,
  and get the single purple Mythic boss bar.

### Relics
Ten custom relics with active abilities, cooldowns, passives, and tradeoffs:

| Relic | Role | Signature |
| --- | --- | --- |
| Arcanite Reaper | Weapon | Two-Handed: Storm Charge (0–3, Mythic 0–4), 120° Arcing Cleave (4.0b/4.5b, +3.0/+3.5), 2t 10b Chain Tempest (3 targets / 4 Mythic, no Slowness), Mythic 3s Afterstorm |
| Phantom Blade | Weapon | Two-Handed: 4t Shadow Blink behind target (9b/6.5b; Mythic 10.0b/7.5b), Shadow Strike +3.5/+4.0, 4s Snapback, kill 2.5s Speed I + 40% refund (Mythic 3.5s/60%), Mythic Judgement Slash + Cut Scar |
| Blackhand | Weapon | Two-Handed: 3-hit Cinder (3 Mythic) 0.3s fuse 4.0/4.5 in 2.8b/3.2b, Molten Vault 13s/11s + Seismic Slam 4.0/5.0 in 4.5b/5.0b, 3b headroom, fireless Fissure |
| Soulreaper Bow | Weapon | Two-Handed bow: full-draw marks 6s/8s, 2nd mark detonates 2.5 AP (3.5 Mythic) + bounces 1.25/1.75, 6t Soul Piercer 14s/12s (28b/34b, 5.0/6.0 + 2.0/2.5 per mark, wall 0.55×, obsidian stop, 60% shield block), Repulse, Mythic Licht Regen |
| Dawnbreaker | Weapon | Two-Handed: 3rd-hit Radiant Strike (+2.5 + 2.5 burst, ally heal 4.0/self 1.5, Smite +4.0), 8s Sunspire 4.5b ramping Sunburn 1→3, recall 35%, 3-hit shatter +4s |
| Whisperwind | Weapon | Two-Handed: Tailwind 0–3 (+0.6/+3% per stack), 3t Skyward Javelin (18b, pin 2s/2.5s) + zip, 3.5 armor-piercing impale + 35% refund, 10s cooldown |
| Blight Scythe | Weapon | Two-Handed: ≥2.0b tip +1.5 Blight, Execute 25%→37% (2.5/3.5/4.5/5.5, 7.0 boss cap), 10s Reaping Boomerang (2.5 out / 1.0 apex / 3.5 AP return), return heal cap 4.0, 25% catch refund |
| Forgeheart | Utility | Fells up to 32 logs, auto-smelts iron/copper/gold (Silk/Fortune aware; mines 10% slower) |
| Architect's Scepter | Tool | Free Chapter 1 completion reward; rebuyable; no loadout slot |
| Zephyr Boots | Utility | Speed, no fall damage, double-jump, Updraft (Shift+R); Mace smash bonus ×0.75 while worn |

- **Two-handed combat ecosystem:** all seven reworked combat weapons are
  **Two-Handed (no offhand)**. Melee passives keep the full-charge gate (≥85%)
  and 8-tick per-attacker gate; R abilities are main-hand only, except the
  Soulreaper Bow which may fire R from the offhand when the main hand is not
  another reworked combat relic. Shared 1.5s displacement lockout covers Zephyr
  dash/updraft, Blink/Snapback, zip and Vault; Updraft cancels an armed Vault
  for a 50% refund.

- **Weapon Rework v2:** every weapon above was rebuilt around a clean
  full-charge swing. Melee passives only fire at **≥85% attack charge** with an
  internal **8-tick per-attacker gate**, so spam-clicking can no longer stack
  passive hits. Bonus damage lands first, then the vanilla swing is allowed to
  resolve; a proc only clears invulnerability when it actually dealt damage.
- **Custom weapon sounds:** ten synthesized cues ship in
  `assets/relicbound/sounds/weapon/` (`phantom_blink`,
  `whisperwind_throw`, `whisperwind_zip`, `scythe_boomerang`, `reaper_wave`,
  `reaper_chain`, `blackhand_vault`, `blackhand_slam`, `soul_piercer`,
  `dawnbreaker_sanctuary`). The Soul Piercer beam and Phantom Shadow Blink cues
  are styled after Bleach's **Cero** and **Sonido** respectively. Server and
  client both resolve them from the mod; no external sound pack is required.
- **Full vanilla enchantability:** every weapon (including Mythic variants,
  Blackhand, and Forgeheart) is `enchantable(15)` and joins the standard
  `minecraft:enchantable/*` item tags, so Sharpness, Smite, Fire Aspect,
  Looting, Knockback, Sweeping Edge, Power, Punch, Infinity, Fortune, Silk Touch,
  Mending and Unbreaking all work normally. Relic items are intentionally
  **excluded from Curse of Vanishing** so a server-unique relic cannot be
  permanently destroyed.
- **No curse tradeoffs:** the old negative max-health / armor / movement-speed
  curses were removed from the entire roster. Defensive stats are now clean and
  PvP balance comes from tuned attack speed and ability numbers instead.
- **Reconciled tuning defaults:** `relics.json` ships Arcanite Reaper 9s/8s,
  Phantom Blade 8s/7s, Blackhand 13s/11s, Soulreaper Bow 14s/12s, Dawnbreaker
  18s/18s, Whisperwind 10s/10s and Blight Scythe 10s/10s (base/Mythic ability
  cooldowns), with all damage, timing and range values data-driven and
  reloadable via `/relics reload`. Mythic Phantom Blade blink is 10.0b/7.5b
  with +4.0 Shadow Strike; Blackhand Cinder needs 3 hits on both variants;
  Zephyr Mace smash multiplier is 0.75; Forgeheart mines 10% slower.
- **1 Combat + 1 Utility** relic loadout; the Scepter is exempt.
- **Relic Codex & Weapon Test Range:** `/relics guide` opens the visual
  Relic Codex with icons, Base / Mythic
  toggle, exact stats, rules and leaderboard; `/relics info <relic_id>` (e.g.
  `/relics info phantom_blade`) opens it focused on one relic.
  `/relics test` snapshots your survival state and teleports you to a private
  isolated island in `relicbound:parkour` (1,024 blocks apart) with 3 training
  dummies, a protected-floor build pad, and test copies of every relic
  (Base/Mythic). Test items are stamped with `relicbound_test_item` and can
  never be dropped, picked up, stored, or carried back to survival; `/relics
  test leave` (or the Leave hotbar item) restores your exact pre-test
  inventory and position. Vanilla progression, quests and PvP/Parkour commands
  are paused while inside the test range.
- Relic AoE abilities are **ally-safe** and **line-of-sight checked**: they
  never damage party members, trusted players, or the wielder, and never reach
  through solid walls. The Soul Piercer beam is the deliberate exception: it
  attenuates to 55% per wall (two walls max), stops at obsidian-level blast
  resistance, and is 60% blocked by a facing shield.
- **Forgeheart** is the axe/pickaxe multitool: break a natural log to fell the
  connected tree (up to 32 logs, requires nearby leaves, 1 durability per extra
  log), or mine an iron/copper/gold ore to get the smelted drop. **Silk Touch**
  is always respected (the ore block drops intact instead of being smelted),
  and **Fortune** scales the smelted ingot count with vanilla ore bonus rolls.
  Hold sneak to mine normally. It counts as your Utility slot and mines **10%**
  slower than dedicated netherite tools.
- **Whisperwind** is a two-handed spear: Tailwind Momentum (0–3 stacks, +0.6
  damage and +3% speed per stack) powers melee without a dead zone. Press `R`
  (10s cooldown) for a 3-tick windup Skyward Javelin (18b) that pins entities
  2.0s or terrain 2.5s; press `R` again to zip to it with a 1-block
  step-assist, dealing 3.5 armor-piercing damage and refunding 35% cooldown on
  an entity impale (20% on combat terrain). Whiffs floor at 3s, and
  cobwebs/Slowness II or ≥4.0 damage interrupt the zip.
- **Zephyr Boots** trigger **Updraft on `Shift + R`** as well as `R`, even while
  a Combat Relic is in your main hand. While worn, vanilla Mace smash bonus
  damage is multiplied by **0.75**.
- Base relics are **personal** (`personalRelics = true`), so every player can
  earn their own. Set it to `false` to restore server-unique relics. The
  season-start relic grace period is **72 hours** and gates both `/relics craft`
  and `/relics choose` (Relic Tokens earned early can be saved and redeemed once
  relics unlock). Mythic relics return to the Mythic pool under the **10-day**
  reclaim rule: carry the Mythic or open its chest at least once every 10 days
  (the server sends a login reminder starting Day 7). The Architect's Scepter is
  always available via Chapter 1 — Nether Pioneer.
- Boss/event drops give **Relic Tokens**; players choose a relic with
  `/relics choose <relic>` once relics are unlocked.
- Relic Shards can be spent with `/relics craft <relic>` (**10 Shards** per
  forgeable relic); tokens with `/relics choose <relic>`. A Boss Summon Totem
  costs **8 Shards**. Both cost/choose any forgeable relic.
- The **Architect's Scepter** is the **Chapter 1 completion** reward (free). If it is
  lost or traded it can be rebought with **10 Shards** or a Token like any other relic;
  `/relics` and the craft menu label it "free in Chapter 1". Existing
  claims are migrated once on login.
- The Scepter is **soulbound** whether quest-granted or bought: death removes it
  before the inventory drops and returns it after respawn, so lava/void deaths
  cannot lock you out. It is not re-granted if you deliberately drop or trade
  it — use the rebuy instead.
- Relics cannot be stored in Ender Chests, including inside nested shulker boxes
  or bundles. Duplicate relic instance UIDs are confiscated across all online
  inventories, worn/placed Traveler's Backpack contents, and the loadout
  counter includes worn backpacks so they cannot hold a second combat/utility
  relic.

### Architect's Scepter
- Shapes: Plane, Wall, Line, Pillar, Cube, and Fill.
- Sizes: 1, 3, 5, 7.
- Modes: Place, Replace, Erase.
- **Plane on a side face** latches onto that edge and extends a horizontal
  floating surface outward, so floors and bridges can be built off existing
  edges. Clicking a top/bottom face still places a centered horizontal square.
- Real client GUI (press `R` with the Scepter) with a radial shape wheel.
- Ghost/wireframe preview while holding the Scepter.
- Undo/redo with block-entity NBT restoration and material refunds.
- Pulls building blocks from the offhand or inventory.
- Middle-click to pick the targeted block as the material.
- Server-side reach, block caps, blacklist, loaded-chunk, and plot-ownership checks.

### Quest book
- Press `J` or run `/quests`.
- Seven tabs: **Guide**, **Ch 1**, **Ch 2**, **Eyes**, **Boss**, **End**, and
  **Daily**.
- Guide tab explains controls, personal vs 1-of-1 Mythic relics, the Boss
  Summon Totem and assists, and tournaments/KOTH/Bounty/Meteor events.
- Rotating **21-quest daily pool** (6 combat, 6 mining/gathering, 9
  survival/adventure/exploration). Each day deterministically picks 3 fresh
  dailies, one from each category; pack-content dailies are filtered out when
  their mod is not installed.
- **Pack-content objectives:** Dungeon Delver (enter a Dungeons &amp; Taverns,
  Repurposed Structures or Moog's End structure), End Wanderer (Better End
  biome), All-Seeing (all 16 End Remastered eyes), plus the daily Ruin Delver,
  Off the Map (Better End / Better Nether / Biomes O' Plenty biome) and Lootr
  Run (3 unique Lootr containers).
- **Daily streaks:** claim a daily on consecutive days to earn the 3-Day
  (4 Diamonds + 2 Shards) and 7-Day (10 Diamonds + 5 Shards + 1 Golden Apple)
  milestones. A broken streak resets the milestone cycle.
- **Eyes tab:** the 4 Eye milestones followed by all 16 End Remastered eyes with
  live FOUND / HINT / LOCKED status. Locked hints show a **Hint (1S)** button
  that spends 1 Relic Shard to reveal the location.
- Scrollable list: mouse wheel or Up/Down buttons when a tab has more than four
  rows.
- Auto-tracked objectives and click-to-claim rewards.
- Per-player progress stored in `world/relicbound_quests.json`; existing quest IDs
  and saves remain compatible.

### Client anti-cheat
- On join, clients send their loaded Fabric mod IDs, SHA-256 JAR hashes, JAR
  owner mod IDs and JAR filenames.
- The default **Option A** handshake is a three-layer check:
  - **Core integrity** (`requireCoreJarIntegrity=true`): the core mods in
    `requiredCoreModIds` (`relicbound`, `bettercombat`, `xaerominimap`,
    `xaeroworldmap`, `openpartiesandclaims`) must all be loaded and every JAR
    owned by Relicbound or a required core mod must match a pinned SHA-256.
    Missing or modified core JARs are rejected with
    `missing required mod: <id>` / `modified core JAR` messages.
  - **Blacklist** (always enforced): `blockedModIds` plus built-in cheat tokens
    (Freecam, X-Ray, Meteor, Baritone, Wurst, Aristois, LiquidBounce,
    Seedcracker, ESP clients, KillAura, auto-clickers, …) are checked against
    every mod ID, JAR owner and lowercased JAR filename. A `Wurst-Client.jar`
    whose `fabric.mod.json` claims a harmless ID is still rejected.
  - **Audit** (`[ModCheck] AUDIT`): accepted clients that bring extra
    non-core mods/JARs (Lunar's bundled `sodium`/`iris`, ReplayMod, Litematica,
    BetterF3, …) are logged for online OPs instead of being kicked.
- The client retries the handshake every 2s until the server acknowledges it,
  then stops; this survives EasyAuth dropping custom payloads before `/login`.
  Unacknowledged clients are kicked after 150 seconds on dedicated servers
  (leaves 30s headroom for EasyAuth's 120s kick timeout and slow JAR hashing).
- Optional `strictWhitelistMode=true` restores the exact-pack mode: every
  non-optional mod ID must be in `allowedModIds` and every JAR hash in
  `allowedJarHashes`; a client that omits its JAR hashes is rejected. Keep both
  lists populated before enabling it. This is a deterrent, not a cryptographic
  attestation: a modified client controls the list and hashes it reports, so
  the server cannot prove a client's mods. Use a server-side anti-cheat
  (GrimAC is bundled server-side) for enforcement.
- `allowedOptionalModIds` remains a narrow escape hatch for an explicitly
  trusted optional mod with an unpinned JAR hash. Required core IDs, protected
  loader IDs and every `blockedModIds` entry can never be waived this way.

### Maps, claims and quality of life

The S4 client pack ships **Xaero's Minimap 26.6.3** and **Xaero's World Map
1.47.3** with **Open Parties and Claims 0.34.1**:

- **Fair-Play mode** hides the global player radar and cave maps while still
  showing party and mutual-ally markers shared through OPAC. Enable it with
  `enforceXaeroFairPlay=true` (default in `server/config/relicbound.json`).
- Press **`Home`** for the OPAC party screen (remapped from `G`; the main OPAC
  menu binds apostrophe **`'`**). Drag on the Xaero World Map (`M`) to claim
  chunks; the server syncs all claims (`claimsSynchronization = "ALL"`) so the
  map can draw the claim overlay.
- Party members and mutual allies stay visible on the minimap/world map through
  OPAC's location sharing. Defaults for a fresh world live in
  `server/defaultconfigs/openpartiesandclaims-default-player-config.toml`.
- **KOTH shared hill meter:** capture progress belongs to the hill, not a
  single player. It persists when the holder dies, disconnects, or walks off;
  an ally in the ring relays the lead and continues from the current value.
  Ring sharing works with OPAC parties, OPAC mutual allies, `/party` groups,
  and vanilla scoreboard teams (a group ring is uncontested). A hostile group
  can also finish the shared meter once it is uncontested on the hill
  (tradeoff: progress is not reset for the previous owner). Contested rings
  pause progress (no gain, no slow decay), and an empty hill holds progress
  for **5s** (`kothDecayGraceSeconds`) before decaying at **50%** of capture
  speed (`kothDecayRatePercent`, default 0.5 capture-sec/s) down to **0**,
  which resets the holder to neutral. Rewards are unchanged: winner 1 Relic
  Token + 2 Shards + 8 Diamonds; other ring players 1 Shard + 4 Diamonds.
- The shared sky arena zone around `(1600, 230, -1600)` is reserved with OPAC
  admin claims; the Architect's Scepter blocks stray building there. All
  `DuelArenaPool` sky slots (up to radius ~3,000) fit comfortably inside the
  20,000-block initial border (±10,000) and are protected by the Scepter
  sky-zone guard.

The pack also adds **Mouse Tweaks**, **Inventory Sorting** (`=` sort, `;`
config), **Zoomify** (`C`; trade cycling moved to `,`), **Better Advancements**,
**Chat Heads**, **Ping Wheel**, **Tom's Simple Storage** (`F8` terminal),
**Traveler's Backpack** (`F7` inventory / `F9` cycle tool), **Farmer's Delight**,
**Universal Shops** (server-side shop blocks), **Trade Cycling**, **Macaw's
Furniture**, and **Friends & Foes**. Client defaults are laptop-friendly
(8-chunk render, 6-chunk simulation, 60 FPS cap, Fresh Animations and FA+All
Extensions pack shipped but disabled by default, no shader selected) with
non-colliding keybinds (Iris reload `F12`, voice mute `F10`, and OPAC party
`Home`). These are modded content/QoL only; none grants an information
advantage beyond the server-approved map/claims setup.

## Installation

1. Install **Fabric Loader 0.20.1** for **Minecraft 26.2**.
2. Install **Fabric API**.
3. Drop `relicbound-1.0.0.jar` into your `mods/` folder.
4. Start the client or server.

The mod works on both the client and the dedicated server. The client entrypoint
provides the HUD, Architect GUI, ghost preview, double-jump input, quest book,
and the visual Relic Codex screen.

## Launching & Configuring the Server

The production bundle lives in `server/`. Boot it from a **dedicated runtime
folder outside the git checkout** so the world, logs and secrets never enter
version control (this guide uses `/srv/minecraft/pesu-mc-s4`).

```bash
# 1. Populate server/mods (97 jars, SHA-512-verified against the manifest)
sh server/sync-mods.sh

# 2. Copy the bundle to the runtime folder, outside the repo
rsync -av --delete server/ minecraft@pesumc.top:/srv/minecraft/pesu-mc-s4/

# 3. On the host: accept the EULA, verify the world preset, install the preloaded
#    parkour dimension (adds world/dimensions/relicbound/parkour/region;
#    world/dimensions/minecraft/overworld/region is never touched), confirm Java 25,
#    then start
cd /srv/minecraft/pesu-mc-s4
echo "eula=true" > eula.txt          # read the EULA first
grep '^level-type=' server.properties # must be level-type=wover\:normal
sh install-parkour-dimension.sh world
sh preflight-world.sh world          # static + world checks; must exit 0
java -version                        # must report 25.x
java -Xms6G -Xmx10G -jar fabric-server-launch.jar nogui
```

**World preset:** keep `level-type=wover\:normal` in `server/server.properties` so
BetterEnd and BetterNether biomes generate. A world created with `minecraft\:normal`
will not generate those modded biomes; create a fresh world with the correct preset
before launch.

For a long-running server, install the bundled unit instead of launching by
hand:

```bash
sudo install -m 0644 server/pesu-mc-s4.service /etc/systemd/system/
sudo systemctl daemon-reload
sudo systemctl enable --now pesu-mc-s4
journalctl -u pesu-mc-s4 -f          # logs
```

### Configure before public launch

| Area | File | What to set |
| --- | --- | --- |
| Admission | `server/server.properties` | Mode B offline (`online-mode=false`, `enforce-secure-profile=false`) **and** `white-list=true` + `enforce-whitelist=true`; `max-players=100`, `difficulty=hard`, `allow-flight=true` (Hang Glider), `player-idle-timeout=0` (AFK farms preserved; `20` only as an optional emergency lever near 95–100 players), `max-world-size=29999984` (vanilla max radius cap so `worldborder set 20000` and any future expansion are never clipped) and `spawn-protection=16`; keep `enable-rcon=false` / `enable-query=false`. Coordinate whitelist admission with Discord IGN verification + an immediate `/register` window to prevent username squatting. |
| World generation | `server/server.properties` | `level-type=wover\:normal` is required for BetterEnd/BetterNether biomes (plain `minecraft\:normal` disables them). |
| Maps / claims | `server/config/openpartiesandclaims-server.toml` + `server/defaultconfigs/openpartiesandclaims-default-player-config.toml` | Keep parties and claims enabled with `claimsSynchronization = "ALL"`, `claimableDimensionsListType = "ALL_BUT"` excluding `relicbound:parkour`, and `maxPlayerClaims = 100`; the default player config seeds party/mutual-ally location sharing so Xaero markers work under Fair-Play. |
| Auth | `server/config/EasyAuth/{main,extended}.conf` | Keep `relicbound:mod_check` in `allowed-custom-packets`, `min-password-length=8`, `session-timeout=0`, `kick-timeout=120`, `max-accounts-per-ip=250`, `max-concurrent-sessions-per-ip=110`, username-spoof protection, and only enable `hide-player-coords` after the world spawn is verified safe. |
| Permissions | `server/config/luckperms/setup-groups.txt` | Paste the `default` / `mod` / `admin` groups into the console. MC 26.2 OP levels are ALL=0, MODERATORS=1, GAMEMASTERS=2 (`COMMANDS_GAMEMASTER`), ADMINS=3, OWNERS=4; `server.properties` ships `op-permission-level=2` for moderators/event staff, and admins/owner get explicit `"level": 3` / `"level": 4` entries in the curated `ops.json`. Runtime LuckPerms storage lives in `mods/luckperms/`. |
| Anticheat | `server/config/GrimAC/punishments.yml` | Keep the Day-1 campus Wi-Fi rules alert-heavy (`[alert]`/`[log]`) with **no auto-ban**. Only `BadPackets` kicks (at `80:40`); `Simulation`, `Reach`, `Hitboxes`, and `Misc` are alert/log-only with deduplicated log intervals. `database.enabled: false` (Fabric jar lacks `sqlite-jdbc`) disables persistent violation history; `server-name` is `PESU-MC-S4`. Review live `/grim alerts`, `grep -i grim logs/latest.log`, and Ledger rollback/audit manually. |
| Mod config | `server/config/relicbound.json` | Option A defaults (`strictWhitelistMode=false`, `requireCoreJarIntegrity=true`, the 5 `requiredCoreModIds` + pinned core JAR hashes), expanded `blockedModIds`, 159 `allowedModIds` + 78 client JAR hashes for optional strict mode, remote sky coordinates (`arenaX/Y/Z = 1600/230/-1600`, `parkourX/Y/Z = -1600/230/-1600`), `parkourDurationMinutes=10`, `relicShardCraftCost=10`, `bossTotemShardCost=8`, `relicInactivityReclaimDays=10`, `relicGracePeriodHours=72`, `minPlayersForAutoEvent=5`, and the event cadence (`minEventIntervalMinutes` / `maxEventIntervalMinutes`). `strictWhitelistMode=false` is intentionally kept because students may add client mods; core JAR integrity, `blockedModIds`, EasyAuth, whitelist, GrimAC and Ledger remain enforced. Set `strictWhitelistMode=true` only for an exact-pack event. Reserve the shared sky arena zone around `(1600, 230, -1600)` with OPAC admin claims (the Architect's Scepter blocks stray building there). `AmbientSounds` stays in the base pack (client-optional; do not remove). |
| Discord | `server/config/simple-discord-link/simple-discord-link.toml` + `server/config/relicbound.json` | **MUST stay disabled/blank in git**: Simple Discord Link ships `enabled=false` with empty token/webhooks/IDs; add credentials only on the live host. Relicbound's built-in event webhook defaults to `discordEventWebhookEnabled: false` + `discordEventWebhookUrl: ""` (strictly no network traffic) — flip it on per-host to post Boss Raid warnings/spawns/defeats, tournaments, Blood Moons and Mythic holder changes without extra plugins. |
| Pre-generation | console | **#1 launch-night stability gate for 100 players at `simulation-distance=12`:** the initial border is **20,000 blocks across** (`worldborder set 20000`, ±10,000 radius) — apply it before opening. Pre-generate only an inner **launch-hub radius of 2,500–3,500** around spawn (`chunky world minecraft:overworld`, `chunky center <x> <z>`, `chunky radius 2500`, `chunky start`) to 100% before opening so pre-gen finishes in reasonable time and stays safely under the **100 GB total disk** cap with `KEEP=3` backups; players can then explore the full ±10,000 border with outer chunks generating on demand. Chunky is server-only and must not enter the client allowlist or pack. |
| Public address | `pack/extracted/overrides/servers.dat` + both `.mrpack` archives | `python3 tools/set-pack-server.py "PESU MC S4" "pesumc.top"` writes raw-NBT `servers.dat` and repacks `pack/PESU-MC-S4-26.2.mrpack`, then syncs the stamped archive to `dist/PESU-MC-S4-26.2.mrpack` automatically. Never commit Discord tokens, webhooks, or private IPs. |

Also populate `server/whitelist.json` and `server/ops.json` (both ship empty)
before opening the server (use explicit `"level": 3` for admins and `"level": 4`
for the owner only), and take a world backup once the first boot succeeds.
Runtime accounts live at `EasyAuth/easyauth.db` (server root, not
`config/EasyAuth/`) and `mods/luckperms/`; `server/backup.sh` archives both
alongside the world, `config/`, and whitelist/ops files when present.

**Optimization parity note:** the shipped config enables Relicbound's **11**
parity-safe optimization flags (`enableRecipeLookupCache`,
`enableVanillaMoveExemption`, `optimizeArmorStands`, `optimizeBrainSensors`,
`optimizeGroundedArrows`, `optimizeGoalSelector`, `optimizeEntityTracking`,
`optimizeEntityBlockEffects`, `coalesceNetworkFlushes`,
`optimizeBrainBehaviors`, `optimizeIdleEntityTick`) while keeping
`optimizePathfindingBackoff` and `optimizeThirdPartyTickHogs` off. ServerCore
AI/breeding/activation-range/dynamic MSPT trimming are also disabled. This is
**not** a no-trade-off configuration: bundled optimizations still make minor
behavior/startup trade-offs — Clumps merges XP orbs, Let Me Despawn
despawns item-carrying mobs, Ksyxis releases spawn chunks, ServerCore keeps
XP/item merge radii, `reduce-sync-loads`, `cache-ticking-chunks` and
`autosave-interval-seconds: 300`, RecipeCooldown rate-limits recipe-book
requests to 50 ms, and Get It Together Drops merges nearby item drops — plus
implementation-level performance mods such as Lithium, FerriteCore, C2ME
(alpha), Krypton, VMP, ScalableLux, RailOptimization and Structure Layout
Optimizer. See `docs/SERVER_OPS.md` for the full details.

### Backups (100 GB disk policy)

The production server has **100 GB total disk storage**, so local retention is
deliberately small: `server/backup.sh` defaults to **`KEEP=3`**, enforces
**`MIN_FREE_MB=5120`** (5 GB floor), verifies each new archive with `tar -tzf`
(including `server.properties` and the `level-name` world directory), and
writes a standard `<archive>.sha256` sidecar. `server/quiesce-backup.sh`
wraps a live backup: by default it stops/starts the `pesu-mc-s4` systemd unit,
or you can set paired `QUIESCE_CMD` / `RESUME_CMD` hooks, or `CONSOLE_FIFO` to
send `save-off` / `save-all flush` / `save-on` (RCON is disabled in
`server.properties`). `server/restore-drill.sh <archive> [scratch-dir]`
verifies the sidecar/archive and test-extracts into an isolated scratch
directory; `server/preflight-world.sh [world-dir]` checks the bundle and
optional world state before opening. Use an 8-hourly or daily cron rotation
and copy backups off-host daily:

```cron
# 8-hourly local rotation (KEEP=3 ≈ 24h history); daily alt: 15 4 * * * with KEEP=3
15 */8 * * * cd /srv/minecraft/pesu-mc-s4 && KEEP=3 nice -n 19 ./quiesce-backup.sh >> backups/cron.log 2>&1
# Manual restore drill after a backup (does not touch the live world)
sh ./restore-drill.sh backups/relicbound-YYYYMMDDTHHMMSSZ.tar.gz
# Daily off-host copy (rsync/S3/restic)
30 3 * * *   rsync -a --delete /srv/minecraft/pesu-mc-s4/backups/ backup@backup.example.org:/srv/backups/pesu-mc-s4/
```

### Go-live references

- [`docs/LAUNCH_CHECKLIST.md`](docs/LAUNCH_CHECKLIST.md) — Day-0/Day-1 runbook,
  host prep, firewall, whitelist, auth and pre-gen checklist.
- [`docs/SERVER_OPS.md`](docs/SERVER_OPS.md) — architecture, mod list, config
  schema notes, backups and systemd operation.
- [`docs/PLAYER_GUIDE.md`](docs/PLAYER_GUIDE.md) — student install, EasyAuth
  login, controls and gameplay guide.

## Weapon models

All relic weapons use 3D Blockbench item models (not flat sprites), including
dedicated pull models for the Mythic Soulreaper Bow. The weapon geometries and
textures are imported and recolored from
**Zerotekz's Blades of War 2** (private-server use). The importer is kept at
`tools/import_weapon_models.py`; it rewrites texture namespaces to
`relicbound` so the pack is self-contained and does not need to be installed
alongside the mod. See `docs/REFERENCES.md` for attribution.

### Better Combat attributes

When **Better Combat** is installed, the pack's combat feel comes from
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
The item attack-speed modifiers themselves stay in `RelicboundItems` (the parent file
only controls reach, hitbox shape and swing animation).

### Arena maps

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
is discarded on chunk load, so the dimension stays clean. The dimension region
files ship in `server/parkour-world/parkour-regions.tar.gz`; install them during
server setup with `sh server/install-parkour-dimension.sh <world_dir>` so
`<world>/dimensions/relicbound/parkour/region/*.mca` exist alongside a normal
`sh server/sync-mods.sh` run. The script never writes to the Overworld
`<world>/dimensions/minecraft/overworld/region/`. A random course is picked each event by
default; list ids in `parkourCourses` to limit the rotation, or preview one explicitly with
`/relics parkour line` / `/relics parkour spiral`. `data/relicbound/parkour/courses.json`
retains an emergency `.nbt` fallback if the dimension regions are missing; set
`useStructureParkour = false` for the procedural **Sky Gauntlet** fallback
(four themed stages, three checkpoint pads, finish gate, finish timer). The
optional `parkour/jump_orion.nbt` TF2-style wind-charge/mace course remains
available by pointing `parkourStructure` at
`relicbound:parkour/jump_orion`.

The **Build Challenge** uses one 26×27×26 plot cropped from the **Build Battle
Arena** datapack, placed once per player. Explosions cannot destroy blocks
during a Build match, and players cannot edit another player's plot.

### Tournament crash-safe vault

Before a match clears any inventory, the full player state (items, armor,
offhand, XP, health, food, effects, selected slot, dimension, position) is
written to `world/data/relicbound_tournament_snapshots.json`. If the server crashes,
the file survives and is restored on the next server start (online players) or
when each pending player joins. Normal match end/cancel also restores and
deletes the entry. This is the primary crash-recovery path; no physical vault
room is needed.

### Flat item sprites

`relic_shard` and `zephyr_boots` use 16× sprites derived from **Pixel
Perfection Legacy** (CC-BY-4.0) and recolored to the relic palette. See
`THIRD_PARTY_NOTICES.md`.

## Commands

`/relics` is the sole Relicbound command root.

### Players
```
/relics guide                Visual Relic Codex
/relics info <relic_id>      Open the Codex focused on one relic (e.g. phantom_blade)
/relics leaderboard          Boss MVPs, parkour records, tournament wins
/relics test                 Enter your isolated weapon test island
/relics test give <relic> [mythic]  Equip a test copy (no ownership claimed)
/relics test leave           Restore your survival inventory and position
/quests                      Open the quest book
/quests eyes                 Eye checklist: collected vs missing + hints
/quests unlockhint <eye_id>  Unlock one Eye hint for 1 Relic Shard
/relics status               Show the active event and timer
/relics submit               Turn in items during Scavenger Rush, or claim a
                             Structure Hunt while inside the target
/relics                      View relic codex plus your Shards + Tokens
/relics choose <relic>       Spend a Relic Token on a relic
/relics craft <relic>        Spend 10 Relic Shards to forge a relic
/relics craft totem          Forge a Boss Summon Totem (8 Relic Shards)
/tourney join                Join an active opt-in tournament
/tourney leave               Leave the tournament you are in
/tourney vote <player> <1-5> Vote for a Building Challenge competitor
/kit list                    List editable kit ids
/kit edit <kit>              Start editing a kit layout
/kit save                    Save the edited layout
/kit cancel | /kit exit      Exit the editor without saving (inventory restored)
/kit reset [kit]             Reset a kit layout (and exit the editor)
```

`/kit edit` teleports you into an isolated void chamber in `relicbound:parkour`.
While you are there, item drops, consumable/item use, relic abilities and
advancement/recipe/stat progress stay locked until `/kit save`, `/kit cancel`,
or `/kit reset`.

### Staff commands (OP level 2+)

MC 26.2 OP levels: ALL=0, MODERATORS=1, GAMEMASTERS=2 (`COMMANDS_GAMEMASTER`),
ADMINS=3, OWNERS=4. `server.properties` ships `op-permission-level=2` (the
default for moderators/event staff); admins and the owner use explicit
`"level": 3` / `"level": 4` entries in the curated `server/ops.json`.

```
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

## Configuration

`config/relicbound.json` is generated on first launch. Useful settings (the
Discord event webhook below is strictly inactive until both fields are set by
an admin):

```json
{
  "minEventIntervalMinutes": 60,
  "maxEventIntervalMinutes": 90,
  "minPlayersForAutoEvent": 5,
  "enableStructureHunt": true,
  "structureHuntDurationMinutes": 20,
  "structureHuntStructureIds": [
    "mes:enderkeep_courtyard",
    "nova_structures:lone_citadel",
    "repurposed_structures:city_nether"
  ],
  "structureHuntBiomeIds": [
    "betterend:shadow_forest",
    "betternether:nether_jungle",
    "biomesoplenty:mystic_grove"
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

The default **Option A** profile (`strictWhitelistMode: false` +
`requireCoreJarIntegrity: true`) enforces the required core mods and pins every
core JAR hash, while allowing extra non-core client mods. Accepted additions are
logged as `[ModCheck] AUDIT <player> joined with extra client mods (...)` and
reported to online OPs, so staff can spot a modified client without kicking a
Lunar/ReplayMod user. To enforce an exact client modpack for a competitive
event, set `strictWhitelistMode` to `true` and keep `allowedModIds` /
`allowedJarHashes` populated with the official pack values. Leaving both lists
empty keeps only the blacklist and core-integrity layers active. The check only
runs on dedicated servers; local integrated/LAN worlds are skipped.

`allowedOptionalModIds` is the narrow trusted-optional escape hatch: a mod's
JAR hash may be unpinned, but required core IDs, protected loader IDs and every
`blockedModIds` entry can never be waived. Keep it empty for a uniform launch.

Lunar Client and manual Fabric users can generate the flat drop-in zip with
`python3 pack/export_client_mods_zip.py`; it verifies the 77 Modrinth client
JARs against `modrinth.index.json` SHA-512, adds the Relicbound override, and
writes `dist/PESU-MC-S4-26.2-client-mods.zip` (78 JARs at the zip root) for
copying straight into `mods/`.

`enforceXaeroFairPlay` makes the server request Xaero Fair-Play mode, hiding the
global player radar and cave maps while leaving OPAC party/mutual-ally markers
shared through the claim/party system.

### Discord event webhook (built-in, off by default)

Relicbound can post world-event summaries straight to a Discord channel
webhook with **no extra plugin or bot**:

```json
{
  "discordEventWebhookEnabled": false,
  "discordEventWebhookUrl": ""
}
```

Both fields default to off/blank, so no HTTP request is ever made until an
admin deliberately opts in on the host. To enable, paste a fresh channel
webhook URL (the `https://` endpoint supplied by Discord) into
`config/relicbound.json` on the server only (never commit it), set
`discordEventWebhookEnabled: true`, and restart. Posts are fire-and-forget on a
daemon thread with a 5s timeout and every failure is swallowed. Hooks cover
Mythic Boss 5-minute warnings, boss spawns/defeats with MVP, tournament starts
and winners (with mode/metric), Blood Moon start/end, and Mythic relic holder
changes when a boss drops a Mythic. The shipped `server/config/relicbound.json`
keeps the webhook disabled.

`docs/SERVER_OPS.md` §6 documents the operational enable/disable flow and
secret-handling rules.

### Weapon tuning (`relics.json`)

Every damage, cooldown, range, radius, hit count and multiplier for the combat
relics lives in `config/relicbound/relics.json`. The mod ships the same file
as a resource default, so deleting the server copy restores the shipped values.

- Server overrides go in `config/relicbound/relics.json` (optional; the
  shipped default is used when the file is absent). The developer run directory
  ships a working copy at `run/config/relicbound/relics.json`.
- A server copy is not auto-written, so a mod update can improve defaults
  without an old full copy masking every new value. Add only the keys you want
  to change.
- The runtime file is overlaid on top of the shipped default; any omitted key
  keeps the shipped value.
- Apply edits live with `/relics reload`. No restart, world reload or rejoin is
  needed.
- Malformed JSON or a non-numeric value is rejected, logged, and the previously
  active values stay in memory. The file is never partially applied.
- Non-weapon settings (event timers, boss HP, builder limits, mod checks) stay
  in `config/relicbound.json` and are not part of this file.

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

### Modded loot injection (`loot.json`)

`config/relicbound/loot.json` adds **Relic Shards** to real modded structure
chest tables on the server. The file is generated on first launch and lists one
entry per table:

```json
{
  "loot_tables": [
    { "loot_table": "mes:end_rare", "chance": 0.12, "min": 1, "max": 2 },
    { "loot_table": "nova_structures:chests/lone_citadel/c_vault_boss", "chance": 0.18, "min": 1, "max": 2 }
  ]
}
```

- `chance` is the per-chest-open probability (`0..1`); `min`/`max` are the
  stack size.
- Only IDs listed in the file are touched. An unknown table (mod not installed)
  is a no-op, and duplicate table IDs keep the first entry.
- Defaults cover Moog's End Structures (`mes`), Dungeons &amp; Taverns
  (`nova_structures`) and Repurposed Structures. Better End / Better Nether do
  not ship chest loot tables; their content is used by quests and Structure Hunt
  instead.
- The injection uses Fabric `LootTableEvents.MODIFY` on the server. Restart the
  server after editing the file; the config is read once at mod init, then the
  loot tables are rebuilt during server startup.

`useStructureParkour` defaults to `true`, so the Parkour event rotates across
the preloaded `relicbound:parkour` courses `line` (Parkour Line) and `spiral`
(Tryzz's Parkour Spiral). Set it to `false` to use the gap-free procedural
**Sky Gauntlet** fallback instead.

`useStructureBuildPlots` defaults to `true`: tournament Build Challenges paste
the bundled `build_plot/single_plot` structure. Set it to `false` to use the
open, lighted procedural glass plots instead (competitors can see each other
while voting).

## Build

```bash
./gradlew build
```

`build` compiles the mod, runs the JUnit 5 suite and Fabric GameTests, and
assembles the jar. The jar is written to
`build/libs/relicbound-1.0.0.jar`.

Focused GameTest run (uses the same `build/gametest` server cache):

```bash
./gradlew runGameTest
```

The GameTest source set lives in `src/gametest/java`; JUnit tests live in
`src/test/java`. The current suite includes **46 required GameTests**; a
failing test fails `./gradlew build` and CI.

### CI and verification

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

## Reference notes

Design references and the features adopted from public builder/relics mods are
documented in [`docs/REFERENCES.md`](docs/REFERENCES.md).

## License

MIT. See [`LICENSE`](LICENSE). Third-party asset attributions are in
[`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md).
