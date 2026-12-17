# PESU MC S4 — Public Launch Checklist (Mode B)

Day-0 and Day-1 runbook for the **Minecraft 26.2 / Fabric / Java 25** public launch.
Mode B means **cracked / SKLauncher clients are allowed**, so the security model is:

> **Whitelist = admission. EasyAuth = password. GrimAC + Ledger = detection and rollback.**

This checklist assumes the server bundle in `server/` is copied to
`/srv/minecraft/pesu-mc-s4`. Replace `/srv/minecraft/pesu-mc-s4`, `play.example.org`,
and `<name>` with your real host/path/domain. **Never commit a real public IP,
Discord token, webhook, channel ID, or password to this repository.**

Related docs:

* [`docs/SERVER_OPS.md`](SERVER_OPS.md) — architecture, mod list, config schema notes.
* [`docs/PLAYER_GUIDE.md`](PLAYER_GUIDE.md) — student install/auth/gameplay guide.
* [`server/config/EasyAuth/README.md`](../server/config/EasyAuth/README.md) — Mode B auth details.
* [`server/config/GrimAC/README.md`](../server/config/GrimAC/README.md) — anticheat tolerance/fallback.
* [`server/config/luckperms/setup-groups.txt`](../server/config/luckperms/setup-groups.txt) — paste-ready groups.
* [`server/pesu-mc-s4.service`](../server/pesu-mc-s4.service) — systemd unit template.
* [`tools/set-pack-server.py`](../tools/set-pack-server.py) — pack address stamper.

---

## 0. Freeze and back up before changing anything

- [ ] Announce a config freeze; no one edits `server/`, `pack/`, or the live world during launch prep.
- [ ] `git status` is clean for the files you are deploying; record the commit SHA.
- [ ] Copy the **previous** working `.mrpack`, `server/mods-manifest.tsv`, and a world backup
      off-host. You need a known-good rollback artifact.
- [ ] Confirm you are **not** editing `pack/extracted/overrides/servers.dat` in git. The
      committed placeholder must stay `play.example.invalid`.

---

## 1. Day-0 — host and prerequisites (T-72h to T-2h)

### 1.1 Host

- [ ] Ubuntu/Debian VPS or bare metal with **Java 25**:
      `java -version` reports `25.x`.
- [ ] Dedicated non-root user:
      `sudo useradd -r -m -d /srv/minecraft -s /bin/bash minecraft`.
- [ ] Directory layout: `/srv/minecraft/pesu-mc-s4/{world,config,mods,backups,EasyAuth}` owned by
      `minecraft:minecraft` (`mods/luckperms/` is created at runtime).
- [ ] DNS `A`/`AAAA` record for `play.example.org` points at the host.
- [ ] Firewall:
      - `25565/tcp` — Minecraft.
      - `24454/udp` — Simple Voice Chat **only if** you enable it for the event.
      - SSH restricted to your admin IPs.
      - Do **not** expose RCON/query (`enable-rcon=false`, `enable-query=false` as shipped).
- [ ] Enough disk for world + pre-gen + backups: start with **≥ 30 GB free**; watch `df -h`.

### 1.2 Server bundle

```bash
# On the build host (repo root):
rsync -av --delete server/ minecraft@play.example.org:/srv/minecraft/pesu-mc-s4/

# On the server:
cd /srv/minecraft/pesu-mc-s4
echo "eula=true" > eula.txt          # read the EULA first
sh sync-mods.sh                      # downloads + SHA-512-verifies every manifest row
ls mods/*.jar | wc -l                # expect 88 (Chunky 1.5.116 is one of them)
# After world/ exists (first boot or pre-created), install the preloaded
# relicbound:parkour dimension regions. This never writes to
# world/dimensions/minecraft/overworld/region/.
sh install-parkour-dimension.sh world
```

- [ ] `sync-mods.sh` ends with `Server mods are complete.`
- [ ] `server/mods/Chunky-Fabric-1.5.116.jar` is present and SHA-512 matches the manifest.
- [ ] `server/mods/` has **no** duplicate mod IDs (Fabric aborts on duplicates).
- [ ] `server/server.properties` has `level-type=wover\:normal` so BetterEnd/BetterNether biomes generate (a `minecraft\:normal` world will not).
- [ ] `config/relicbound.json` has `strictWhitelistMode=false`, `requireCoreJarIntegrity=true`, `requiredCoreModIds` (relicbound/bettercombat/xaerominimap/xaeroworldmap/openpartiesandclaims), expanded `blockedModIds`, `parkourDurationMinutes=10`, `enforceXaeroFairPlay=true`, `useStructureBuildPlots=true`, `relicShardCraftCost=10`, `bossTotemShardCost=8`, `relicInactivityReclaimDays=10`, `relicGracePeriodHours=72`, `minPlayersForAutoEvent=5`, 158 allowed IDs and the 78 client JAR hashes.
- [ ] **Chunky is not in the client allowlist** and not in `pack/`. Chunky is server-only.
- [ ] `install-parkour-dimension.sh` installed `r.0.-1.mca`, `r.0.0.mca`, `r.1.1.mca`, `r.1.2.mca` under `world/dimensions/relicbound/parkour/region/`; `world/dimensions/minecraft/overworld/region/` is untouched.
- [ ] The parkour dimension is mob-free (no saved `entities/*.mca` mobs) and races use the full Line/Spiral courses with the **10:00** timer.
- [ ] `python3 pack/export_client_mods_zip.py` wrote `dist/PESU-MC-S4-26.2-client-mods.zip`; `unzip -tq` passes and it contains **78** `.jar` files flat at the zip root (Lunar/manual Fabric installs).
- [ ] `/relics selftest` (legacy alias `/relic selftest`) reports `[Relicbound] Self-test PASSED` and confirms `relicbound:parkour` plus the `line` and `spiral` courses are present.

### 1.3 Mode B `server.properties`

```properties
online-mode=false
enforce-secure-profile=false
white-list=true
enforce-whitelist=true
difficulty=hard
allow-flight=true
max-players=100
max-world-size=5000
spawn-protection=16
server-ip=
server-port=25565
view-distance=12
simulation-distance=12
pause-when-empty-seconds=60
level-type=wover\:normal
```

- [ ] Keep both `white-list=true` **and** `enforce-whitelist=true`. With Mojang auth off,
      the whitelist is the only admission gate.
- [ ] `level-type=wover\:normal` (WorldWeaver preset) is required for BetterEnd/BetterNether
      biomes; plain `minecraft\:normal` disables them.
- [ ] Keep `server-ip=` blank and bind all interfaces; the firewall/reverse proxy decides
      the public address. Never put a private/public IP in the committed template.
- [ ] `max-world-size=5000` is a **radius** cap (10,000 blocks across), enough for the
      Week 1→3 border schedule without a restart.
- [ ] `difficulty=hard` is the season setting; `allow-flight=true` prevents Hang Glider
      false kicks; `max-players=100` matches the `pesumc.top` production capacity;
      `view-distance=12` / `simulation-distance=12` keep zero-gameplay-compromise world
      visibility.

### 1.4 Whitelist and ops

```text
whitelist add <student1>
whitelist add <student2>
whitelist list
op <admin>
```

- [ ] Every admitted cracked/SKLauncher username is in `whitelist.json`.
- [ ] `ops.json` contains only event leads/admins (OP level **2** — the
      `COMMANDS_GAMEMASTER` tier that `/relics` (legacy alias `/relic`),
      `/duels` and `/tourney` require; level 4 only for the owner). See the
      LuckPerms note in §1.5.
- [ ] Test `whitelist reload` and a removed player is kicked.
- [ ] Keep `whitelist.json`/`ops.json` in backups; they are small and critical.

### 1.5 EasyAuth Mode B hardening

The shipped `server/config/EasyAuth/main.conf` and `extended.conf` are already hardened
for Mode B. Verify the values (do not invent new keys — EasyAuth ignores unknown keys):

```hocon
# main.conf
premium-auto-login = false
offline-by-default = false
floodgate-auto-login = false
session-timeout = 0
max-login-tries = 5
kick-timeout = 120
reset-login-attempts-timeout = 120
hide-player-coords = false      # set true only after world-spawn is verified
vanish-until-auth = true
```

```hocon
# extended.conf
allow-chat = false
allow-commands = false
allow-movement = false
allow-custom-packets = false
allow-all-packets = false
allowed-custom-packets = ["relicbound:mod_check"]
teleportation-timeout-ms = 500
min-password-length = 6
allow-case-insensitive-username = false
prevent-offline-players-with-online-usernames = true
check-offline-players-with-online-usernames = true
ip-limit {
    enabled = true
    max-accounts-per-ip = 250
    block-excess-registration = true
    notify-admins = true
    exempt-ips = ["127.0.0.1", "localhost"]
    cache-expiry-seconds = 300
    max-concurrent-sessions-per-ip = 110
    exempt-online-players = true
}
```

- [ ] `allowed-custom-packets` contains exactly `relicbound:mod_check`; all other
      pre-auth custom payloads stay blocked.
- [ ] `ip-limit` is NAT-safe for campus/hostel Wi-Fi (250 registrations per IP / 5 min,
      110 concurrent sessions per IP — headroom above `max-players=100`). If your venue
      gives every player a unique public IP, tighten it to 3–5.
- [ ] On a **fresh world**, verify `world-spawn` is solid ground before setting
      `hide-player-coords=true`. The S4 reference spawn is `(80, 72, -112)`; the live
      world has been verified.
- [ ] Back up `EasyAuth/easyauth.db` and `mods/luckperms/luckperms-h2-v2.mv.db` with the
      world. They contain password hashes and permissions data. Never commit them to git.

### 1.6 LuckPerms groups

Start the server once so LuckPerms creates its storage under **`mods/luckperms/`**, then
paste `server/config/luckperms/setup-groups.txt` into the console, in order. It defines:

| Group | Purpose | Key nodes |
| --- | --- | --- |
| `default` | every whitelisted student | `easyauth.commands.register/login/logout`, `voicechat.listen/speak/groups`, `relicbound.duel` |
| `mod` | Day-1 staff | `grim.alerts`, `grim.history`, `ledger.*` (explicit), `invrestore.*`, `chunky.command`, `voicechat.admin` |
| `admin` | event leads/owner | parent `mod` + `luckperms.*`, `relicbound.admin`, `grim.reload`, `grim.history.migrate`, `invrestore.reload` |

- [ ] `lp group default permission list`, `lp group mod permission list`,
      `lp group admin permission list` look correct.
- [ ] Assign players: `lp user <name> parent set default`.
- [ ] Assign staff: `lp user <name> parent add mod` (and `admin` for leads).
- [ ] **Also op staff at level 2** for `/relics` (legacy alias `/relic`), `/tourney`, and other
      vanilla command-level commands (`COMMANDS_GAMEMASTER`). LuckPerms string
      nodes cannot raise MC 26.2 command levels. Use `deop` when a moderator
      leaves the team.

### 1.7 GrimAC Day-1 posture

- [ ] First boot generates `config/GrimAC/config.yml`; keep `database.enabled: false`
      from the shipped `database.yml` unless you install a SQLite JDBC driver.
- [ ] Keep `experimental-checks: false`.
- [ ] If high-ping players get transaction-timeout kicks, set
      `max-transaction-time: 120` in `config/GrimAC/config.yml`, then `/grim reload`.
- [ ] The shipped `config/GrimAC/punishments.yml` is **alert-heavy, no auto-ban**, and
      kicks only on sustained high-VL. Review it with staff before launch.
- [ ] `/grim alerts` is on for staff; test with a staff client.

### 1.8 Chunky pre-generation (before opening)

Run from the console. Pre-generate **before** the border expands and avoid a full
pre-gen during a live event.

```text
# Overworld — Week 1 border radius
chunky world minecraft:overworld
chunky center 0 0
chunky radius 2500
chunky start
chunky progress

# Nether — half radius is enough for the 8:1 coordinate mapping
chunky world minecraft:the_nether
chunky center 0 0
chunky radius 1250
chunky start
chunky progress

# End — main island + nearby outer islands
chunky world minecraft:the_end
chunky center 0 0
chunky radius 1500
chunky start
chunky progress
```

Recommended radii:

| Dimension | Week 1 radius | Why |
| --- | --- | --- |
| Overworld | **2500** | matches `worldborder set 5000` (radius 2500) |
| Nether | **1250** | 8:1 mapping; players rarely need the full coordinate radius early |
| End | **1500** | main island + first outer islands; raise to 2500 if disk allows |

Controls:

```text
chunky pause
chunky continue
chunky cancel
chunky progress
```

- [ ] `chunky progress` reaches 100% for Overworld before launch.
- [ ] Nether/End pre-gen finished, or intentionally deferred with staff aware.
- [ ] `df -h` still has ≥ 10 GB free after pre-gen.
- [ ] If an expansion starts later, pre-gen the new ring in the background rather than
      the whole area again; see `docs/SERVER_OPS.md` §8.

### 1.9 Progressive world border

Set this once after first boot; it persists in `level.dat`:

```text
worldborder center 0 0
worldborder set 5000
worldborder get
```

| Phase | Command | Border width | Radius |
| --- | --- | --- | --- |
| Week 1 (launch) | `worldborder set 5000` | 5,000 | 2,500 |
| Week 2 | `worldborder set 7500 600` | 7,500 | 3,750 |
| Week 3 | `worldborder set 10000 600` | 10,000 | 5,000 |

- [ ] Week 1 border applied **after** pre-gen and before players join.
- [ ] Week 2/3 commands calendared; animate over 600 s, do not snap.

### 1.10 Stamp the public server address into the pack

Run this **only after** the DNS/IP is final. The tool writes raw uncompressed NBT
(`0a 00`, not gzip `1f 8b`) and repacks `pack/PESU-MC-S4-26.2.mrpack` from
`pack/extracted/`.

```bash
# 1. Dry run: no repo changes
python3 tools/set-pack-server.py "PESU MC S4" "play.example.org:25565" --dry-run

# 2. Test write outside the repo and inspect the magic
python3 tools/set-pack-server.py "PESU MC S4" "play.example.org:25565" \
    --out-dat /tmp/opencode/servers.dat --no-repack
xxd -l 2 -p /tmp/opencode/servers.dat          # must print 0a00

# 3. Real run: writes pack/extracted/overrides/servers.dat + repacks pack/
python3 tools/set-pack-server.py "PESU MC S4" "play.example.org:25565"

# 4. Review and distribute (the shipped artifact lives in dist/)
cp pack/PESU-MC-S4-26.2.mrpack dist/PESU-MC-S4-26.2.mrpack
unzip -tq dist/PESU-MC-S4-26.2.mrpack          # No errors detected
```

- [ ] Dry run leaves `git status` unchanged.
- [ ] Test `.dat` starts with `0a 00` and parses with MC 26.2 (the tool's header and the
      `NbtIo.read` self-test in the PR/repo notes).
- [ ] The stamped `.mrpack` is distributed privately (Drive/Discord attachment), **not**
      committed with a real IP.
- [ ] Players are told to **reimport the exact pack**; do not hand-edit `servers.dat`.
- [ ] Keep the placeholder `play.example.invalid` in the git-tracked extracted copy until
      the distribution step is deliberately run; never commit the real address.

### 1.11 systemd

The production host (`pesumc.top`, Google Cloud C4D `c4d-highmem-8`, 8 vCPUs /
64 GB RAM) is managed through **Crafty Controller**; paste the ready-to-use Java 25
Generational ZGC execution command from `docs/SERVER_OPS.md` → **`pesumc.top`
Production Profile & Crafty Controller Command** there. The systemd unit below is
the equivalent template (`-Xms16G -Xmx16G -XX:SoftMaxHeapSize=14G`, `-XX:+UseZGC`,
`-XX:+UseCompactObjectHeaders`, `-XX:ConcGCThreads=2`, `MALLOC_ARENA_MAX=2`):

```bash
sudo install -m 0644 server/pesu-mc-s4.service /etc/systemd/system/pesu-mc-s4.service
# edit WorkingDirectory / memory / JAVA_HOME if your layout differs
sudo systemctl daemon-reload
sudo systemctl enable --now pesu-mc-s4
journalctl -u pesu-mc-s4 -f
```

- [ ] `systemctl status pesu-mc-s4` is `active (running)` (or Crafty shows the server
      `Running` with the production ZGC command).
- [ ] Server log shows the world loaded, all mods initialized, no missing dependencies.
- [ ] `systemctl stop pesu-mc-s4` saves and exits within `TimeoutStopSec=180`.
- [ ] `systemctl start` brings it back with the same world/border.
- [ ] If you use tmux/screen/FIFO instead of SIGINT, update `ExecStop` per the comments in
      the unit file.

### 1.12 Hourly backups + off-host copy

`server/backup.sh` is POSIX `sh`, lock-protected, and keeps `KEEP` newest archives.
For hourly backups, keep 48 (two days) and copy one archive off-host daily:

```cron
# /etc/cron.d/pesu-mc-s4-backup
SHELL=/bin/sh
PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin
15 * * * * minecraft cd /srv/minecraft/pesu-mc-s4 && KEEP=48 nice -n 19 ./backup.sh >> backups/cron.log 2>&1
30 3 * * *  minecraft rsync -a --delete /srv/minecraft/pesu-mc-s4/backups/ backup@backup.example.org:/srv/backups/pesu-mc-s4/
```

- [ ] `backups/backup.log` shows a new archive each hour (includes world, `config/`, `EasyAuth/easyauth.db`, and `mods/luckperms/`).
- [ ] `KEEP=48` keeps 48 hourly archives; adjust for disk.
- [ ] One restore has been tested into a scratch directory.
- [ ] Off-host copy works (rsync/S3/restic). A backup on the same disk is not disaster recovery.
- [ ] For a consistent live backup, quiesce first: `save-off`, `save-all flush`, wait for
      `Saved the game`, run `backup.sh`, then `save-on`. Or stop the service first.

### 1.13 Optional Simple Discord Link (no secrets in git)

Only if you want Discord chat/events. Use **fresh S4 credentials**, never S3 tokens:

- [ ] Create a new Discord application/bot for S4.
- [ ] Paste the bot token / webhook URLs / channel IDs directly into
      `/srv/minecraft/pesu-mc-s4/config/simple-discord-link/simple-discord-link.toml`
      **on the server only**.
- [ ] Set `[general] enabled = true` and restart.
- [ ] Never commit the filled file; keep it out of shared backups/logs.
- [ ] Verify the bot is online and one chat line round-trips.
- [ ] If Discord is not used, leave the shipped file disabled (`enabled = false`,
      blank token/webhooks/IDs).

---

## 2. Day-1 — launch window

### T-60 minutes

- [ ] `systemctl status pesu-mc-s4` healthy; `journalctl` has no new warnings/errors.
- [ ] `whitelist list` has every expected student; `ops.json` has only staff.
- [ ] `worldborder get` shows 5000; `chunky progress` is 100% for Overworld.
- [ ] `df -h` has ≥ 10 GB free; `free -h` shows headroom.
- [ ] `grim alerts` is on for staff; `punishments.yml` is the Day-1 file.
- [ ] Backups ran within the last hour.
- [ ] The distribution `.mrpack` and `servers.dat` point at the live address.
- [ ] **Zero-secret audit** passes (no real token/webhook/private IP in repo files):

```bash
grep -rniE 'discord\.com/api/webhooks|discord\.gg/|botToken|webhook|apiKey|token|secret|password' server/config docs | grep -v '""' | head
```

### T-15 minutes

- [ ] Staff client joins with the exact `.mrpack`; `/register` + `/login` works.
- [ ] Wrong password 6× triggers the 120-second EasyAuth cool-down.
- [ ] A whitelisted alt can join; a non-whitelisted name cannot.
- [ ] `/duel`, `/queue`, `/party`, `/kit list`, `/kit edit <kit>`, `/kit cancel`,
      `/kit reset`, `/spec`, `/tourney join`, `/quests`, `/sit` and Simple Voice
      Chat work for a normal player.
- [ ] `/grim alerts` shows a test flag if staff deliberately trigger one.
- [ ] `/relics status` works; events are not already running unless intended.

### Launch

- [ ] Post the exact `.mrpack`, the server address, and the Player Guide to the cohort.
- [ ] Tell students: **do not add, remove, or update mods**; reimport the pack if the client
      shows a mod mismatch.
- [ ] Watch in the first 30 minutes:
      - `journalctl -u pesu-mc-s4 -f` for kicks/errors.
      - TPS/MSPT (`/spark tps`, `/spark health`).
      - GrimAC alerts and false-positive patterns (campus Wi-Fi jitter).
      - EasyAuth `/login` failures and registration floods.
      - Disk and RAM.
- [ ] If a player is falsely kicked, capture the log line, `/grim history <player>`, and
      tell them to reconnect; do not disable the whitelist or auth gate.
- [ ] If EasyAuth is down/unusable, **do not** set `online-mode=true` or `white-list=false`
      as a quick fix. Stop the server, restore the config/DB, and use the rescue commands
      in the EasyAuth README.

### Day-1 rule for staff

**No auto-bans.** The shipped GrimAC template never bans. Review alerts with
`/grim history` + Ledger, talk to the player, and only then use a manual kick/ban. A
first-day false ban is worse than a missed cheat.

---

## 3. Week-1 operations

- [ ] Check backups and disk daily; rotate/copy off-host.
- [ ] Review GrimAC alerts daily; tune `punishments.yml` only after seeing real data.
- [ ] Apply Week 2 border at the scheduled time (`worldborder set 7500 600`).
- [ ] Pre-generate the new ring before/while the border expands; pause during events.
- [ ] Update `docs/SERVER_OPS.md` if the mod set, config, or commands change.
- [ ] Rotate any staff who leave (`deop`, `lp user <name> parent remove mod/admin`).
- [ ] Keep the previous `.mrpack` and server bundle available for rollback.

---

## 4. 30-Minute Multi-Player Dress Rehearsal Checklist

Run this on the production host **before** opening whitelist admission to the whole cohort.
Use **5–10 friends** (including **1 Lunar Fabric user** with the exported client-mods zip and
**1 low-end laptop** with 6 GB RAM / integrated graphics). The whole rehearsal fits in 30
minutes; keep the server log (`journalctl`) and `/spark` open in a second terminal.

### 4.1 Pre-flight (0–5 min)

- [ ] **Whitelist verification:** every rehearsal username (exact cracked/SKLauncher spelling) is
      in `server/whitelist.json`; `whitelist list` matches the participant list; a
      non-whitelisted test name is rejected; `whitelist reload` removes a kicked name and
      re-adds it cleanly.
- [ ] **Chunky 5,000-block pre-gen verified:** Week 1 border is `worldborder set 5000` (5,000
      blocks across / radius 2,500) and `chunky world minecraft:overworld; chunky center 0 0;
      chunky radius 2500; chunky start` reaches **100%** (`chunky progress`); Nether/End pre-gen
      matches §1.8; `worldborder get` reports 5000 and `df -h` still has ≥ 10 GB free.
- [ ] All 5–10 players complete EasyAuth `/register` + `/login`; wrong-password lockout tested
      once; Lunar user joins through the official `dist/PESU-MC-S4-26.2-client-mods.zip` with
      no `Mod not in server whitelist` / `Modified or unapproved mod JAR` error (expected
      `[ModCheck] AUDIT` is fine for non-core mods).
- [ ] Low-end laptop joins with the pack defaults (8-chunk render / 6-chunk simulation /
      60 FPS, Fresh Animations off), reports playable FPS, and can open **`J`** (Quest Book),
      **`M`** (Xaero map/claims), **`V`** (voice menu), **`R`** and **`Shift+R`** (relic
      abilities), plus the remapped keys (`Home` party, `F8` Tom's Storage, `=` sort).
- [ ] `/relics guide` lists the controls; `/relics info phantom_blade` works for an example
      weapon (legacy alias `/relic info phantom_blade` also works); `/relics leaderboard`
      renders without errors; `/duel` opens the safe practice menu and one 2-round practice
      duel completes with inventories restored.
- [ ] Backups ran within the last hour; `server/config/relicbound.json` still has
      `discordEventWebhookEnabled=false` and blank URL unless you are deliberately testing the
      opt-in webhook on the live host.
- [ ] Staff ops have `/grim alerts` on and `/spark` available; `/relics selftest` reports
      `[Relicbound] Self-test PASSED` including the `relicbound:parkour` `line` and `spiral`
      courses.

### 4.2 Back-to-back gameplay run (5–25 min)

Run the events **back-to-back** with 5–10 players so state transitions and cleanup overlap:

1. **Boss Raid (5–11 min)** — `/relics start boss_raid` (and optionally a Mythic raid if time
   allows):
   - [ ] Boss spawns at announced coords; boss bar/title/sound fire.
   - [ ] **Phase 1 at ≤50% HP:** chat warning `⚠ Mythic Boss gathers destructive energy — move
         back!` + sound; 40t expanding 6.0b warning ring pulses; moving/jumping over the
         resulting shockwave avoids the 5.0 damage + knockback while grounded players inside
         the ring are hit; 3 thematic minions spawn nearby.
   - [ ] **Phase 2 at ≤25% HP:** chat warning `🔥 Mythic Boss is ENRAGED!`; red/glowing pulses
         every 8t; every 12s a 4.5b ground hazard blast shows a 20t warning ring first and
         damages players who stay inside.
   - [ ] On kill: top-3 damage and **MVP** are announced; killer/assisters receive rewards and
         quest credit; `bossKills`/`bossMvps` increment and appear on `/relics leaderboard`.
         If the opt-in Discord event webhook is enabled for this test, verify the defeat post
         includes the MVP name (otherwise confirm no outbound request was sent).
2. **Tournament (11–17 min)** — `/relics start tourney_pvp` or `tourney_bracket`:
   - [ ] Signup countdown, `/tourney join`, arena paste, and 5-second freeze countdown work.
   - [ ] PvP elimination/forfeit restores exact pre-match inventories, XP, effects and position
         (including worn backpack contents); winner is rewarded and `topTournamentWins` /
         `/relics leaderboard` increments.
   - [ ] With webhook enabled, `Tournament started` and `Tournament winner` posts arrive with
         the mode/metric; otherwise no network traffic.
3. **Parkour (17–21 min)** — `/relics start tourney_parkour`:
   - [ ] Both **Parkour Line** and **Tryzz's Parkour Spiral** load from
         `relicbound:parkour` with the 10:00 timer (run one, or preview the other with
         `/relics parkour line|spiral` after stopping).
   - [ ] Checkpoints save, void/lava/magma/red-concrete resets return to the last checkpoint,
         elytra/glider is blocked, finish pad completes the race, and the time appears on
         `/relics leaderboard` via `topParkourBestSeconds`.
4. **Build Challenge (21–25 min)** — `/relics start tourney_build`:
   - [ ] Each builder gets a protected plot; other players cannot edit it; explosions are
         suppressed; build timer ends into voting (`/tourney vote <player> <1-5>`); scores
         choose the winner and the plot volume + arena marker are cleaned up after return.

### 4.3 Performance, anticheat and cleanup checks (25–30 min)

- [ ] **spark MSPT/TPS:** run `/spark health` and `/spark tps` during the boss phases and the
      Build paste/teardown with 5–10 players; record tick times. Target **TPS ≥ 19.5** and no
      sustained **MSPT > 50 ms** (investigate spikes with `/spark profiler start` / `stop` if
      needed). Watch `journalctl -u pesu-mc-s4 -f` for exceptions, watchdog warnings or chunk
      errors.
- [ ] **GrimAC alerts:** review `/grim alerts` and `/grim history <player>` for all players,
      especially the Lunar Fabric user, the low-end laptop and relic movement bursts
      (Phantom Blink/Whisperwind zip/Zephyr dash). No false kicks or auto-bans; false flags get
      logged with timestamp/client/network notes and tuning deferred to `punishments.yml`
      review.
- [ ] Confirm `/relics stop` ends any active event/tournament, restores terrain (KOTH/Meteor/
      arena/build plots), returns previewers to their saved spots, and removes arena marker
      files. Re-check `whitelist list`, backups (`backups/backup.log`), disk space and that no
      leftover event entities or scoreboard teams remain.
- [ ] Record rehearsal results (players, MSPT/TPS, GrimAC flags, any bugs) and fix blockers
      before Day-1 launch.

---

## 5. Rollback plan

### 4.1 Bad pack / address / client mismatch

1. Stop distributing the new `.mrpack`.
2. Restore the previous known-good `.mrpack` to `dist/` and re-upload it.
3. Tell players to delete the imported instance and reimport the previous pack.
4. Do not change server mods to match a broken client; fix the pack first.

### 4.2 Bad server config change

1. `sudo systemctl stop pesu-mc-s4`.
2. Restore the affected file from the last backup (or `git checkout` the committed
   template, then re-apply private values).
3. `sudo systemctl start pesu-mc-s4`; verify login + world load.

### 4.3 Bad world / chunk corruption

1. Stop the service.
2. Move the current world aside: `mv world world.broken.$(date -u +%Y%m%dT%H%M%SZ)`.
3. Extract the chosen backup into the server directory.
4. `chown -R minecraft:minecraft world config EasyAuth mods/luckperms ...`.
5. Start; verify `/seed`, `worldborder get`, spawn, and a player login.
6. Keep the broken world until you have confirmed the restore.

### 4.4 Anticheat false positives

1. Do **not** disable the whitelist/EasyAuth.
2. Switch `punishments.yml` to alert-only (remove `kick` lines) and `/grim reload`.
3. If needed, stop the server, move `mods/grimac-fabric-2.3.75-078259b.jar` to
   `mods-disabled/`, restart. The Relicbound handshake + whitelist remain.
4. Fix thresholds/config, then re-enable.

### 4.5 EasyAuth / auth outage

1. Stop the server.
2. Restore `config/EasyAuth/`, `EasyAuth/easyauth.db`, and `mods/luckperms/` from backup.
3. Start; test `/register`/`/login` with a staff account.
4. Use `/easyauth` rescue commands only for a locked-out admin; never bypass the gate for
   everyone.

### 4.6 Border/pre-gen mistake

- `worldborder set <previous>` restores the border.
- `chunky cancel` stops a runaway pre-gen; `chunky pause`/`continue` resume it.
- If a bad pre-gen filled the disk, stop the server, remove only the new region files
  (with a backup first), and restart; do not delete the world root.

---

## 6. Links and quick reference

| Need | File |
| --- | --- |
| Server architecture, mod list, config schema | [`docs/SERVER_OPS.md`](SERVER_OPS.md) |
| Student install/auth/gameplay | [`docs/PLAYER_GUIDE.md`](PLAYER_GUIDE.md) |
| EasyAuth Mode B details | [`server/config/EasyAuth/README.md`](../server/config/EasyAuth/README.md) |
| GrimAC tolerance/fallback | [`server/config/GrimAC/README.md`](../server/config/GrimAC/README.md) |
| LuckPerms groups | [`server/config/luckperms/setup-groups.txt`](../server/config/luckperms/setup-groups.txt) |
| systemd unit / Crafty command | [`server/pesu-mc-s4.service`](../server/pesu-mc-s4.service) (`pesumc.top` ZGC command in [`SERVER_OPS.md`](SERVER_OPS.md)) |
| Pack address stamper | [`tools/set-pack-server.py`](../tools/set-pack-server.py) |
| Backup script | [`server/backup.sh`](../server/backup.sh) |
| Mod manifest | [`server/mods-manifest.tsv`](../server/mods-manifest.tsv) |

**Golden rule:** the committed repo always keeps the placeholder `play.example.invalid`
and zero secrets. Real addresses/credentials are applied only on the deployment host or
inside the privately distributed `.mrpack`.
