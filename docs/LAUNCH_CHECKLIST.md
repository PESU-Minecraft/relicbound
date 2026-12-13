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
- [ ] Directory layout: `/srv/minecraft/pesu-mc-s4/{world,config,mods,backups}` owned by
      `minecraft:minecraft`.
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
# relicbound:parkour dimension regions. This never writes to world/region/.
sh install-parkour-dimension.sh world
```

- [ ] `sync-mods.sh` ends with `Server mods are complete.`
- [ ] `server/mods/Chunky-Fabric-1.5.116.jar` is present and SHA-512 matches the manifest.
- [ ] `server/mods/` has **no** duplicate mod IDs (Fabric aborts on duplicates).
- [ ] `config/relicbound.json` has `strictWhitelistMode=false`, `requireCoreJarIntegrity=true`, `requiredCoreModIds` (relicbound/bettercombat/xaerominimap/xaeroworldmap/openpartiesandclaims), expanded `blockedModIds`, `parkourDurationMinutes=10`, `enforceXaeroFairPlay=true`, `useStructureBuildPlots=true`, 158 allowed IDs and the 78 client JAR hashes.
- [ ] **Chunky is not in the client allowlist** and not in `pack/`. Chunky is server-only.
- [ ] `install-parkour-dimension.sh` installed `r.0.-1.mca`, `r.0.0.mca`, `r.1.1.mca`, `r.1.2.mca` under `world/dimensions/relicbound/parkour/region/`; `world/region/` is untouched.
- [ ] The parkour dimension is mob-free (no saved `entities/*.mca` mobs) and races use the full Line/Spiral courses with the **10:00** timer.
- [ ] `python3 pack/export_client_mods_zip.py` wrote `dist/PESU-MC-S4-26.2-client-mods.zip`; `unzip -tq` passes and it contains **78** `.jar` files flat at the zip root (Lunar/manual Fabric installs).
- [ ] `relic selftest` reports `[Relicbound] Self-test PASSED` and confirms `relicbound:parkour` plus the `line` and `spiral` courses are present.

### 1.3 Mode B `server.properties`

```properties
online-mode=false
enforce-secure-profile=false
white-list=true
enforce-whitelist=true
difficulty=hard
allow-flight=true
max-players=50
max-world-size=5000
spawn-protection=16
server-ip=
server-port=25565
view-distance=10
simulation-distance=10
pause-when-empty-seconds=60
```

- [ ] Keep both `white-list=true` **and** `enforce-whitelist=true`. With Mojang auth off,
      the whitelist is the only admission gate.
- [ ] Keep `server-ip=` blank and bind all interfaces; the firewall/reverse proxy decides
      the public address. Never put a private/public IP in the committed template.
- [ ] `max-world-size=5000` is a **radius** cap (10,000 blocks across), enough for the
      Week 1→3 border schedule without a restart.
- [ ] `difficulty=hard` is the season setting; `allow-flight=true` prevents Hang Glider
      false kicks; `max-players=50` is the public-launch cap.

### 1.4 Whitelist and ops

```text
whitelist add <student1>
whitelist add <student2>
whitelist list
op <admin>
```

- [ ] Every admitted cracked/SKLauncher username is in `whitelist.json`.
- [ ] `ops.json` contains only event leads/admins (OP level **2** — the
      `COMMANDS_GAMEMASTER` tier that `/relic`, `/relics`, `/duels` and
      `/tourney` require; level 4 only for the owner). See the LuckPerms note
      in §1.5.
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
session-timeout = 86400
max-login-tries = 5
kick-timeout = 60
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
    max-accounts-per-ip = 100
    block-excess-registration = true
    notify-admins = true
    exempt-ips = ["127.0.0.1", "localhost"]
    cache-expiry-seconds = 300
    max-concurrent-sessions-per-ip = 20
    exempt-online-players = true
}
```

- [ ] `allowed-custom-packets` contains exactly `relicbound:mod_check`; all other
      pre-auth custom payloads stay blocked.
- [ ] `ip-limit` is NAT-safe for campus/hostel Wi-Fi (100 registrations per IP / 5 min).
      If your venue gives every player a unique public IP, tighten it to 3–5.
- [ ] On a **fresh world**, verify `world-spawn` is solid ground before setting
      `hide-player-coords=true`. The S4 reference spawn is `(80, 72, -112)`; the live
      world has been verified.
- [ ] Back up `config/EasyAuth/easyauth.db` with the world. It contains password hashes.
      Never commit it to git.

### 1.6 LuckPerms groups

Start the server once so LuckPerms creates its storage, then paste
`server/config/luckperms/setup-groups.txt` into the console, in order. It defines:

| Group | Purpose | Key nodes |
| --- | --- | --- |
| `default` | every whitelisted student | `easyauth.commands.register/login/logout`, `voicechat.listen/speak/groups`, `relicbound.duel` |
| `mod` | Day-1 staff | `grim.alerts`, `grim.history`, `ledger.*` (explicit), `invrestore.*`, `chunky.command`, `voicechat.admin` |
| `admin` | event leads/owner | parent `mod` + `luckperms.*`, `relicbound.admin`, `grim.reload`, `grim.history.migrate`, `invrestore.reload` |

- [ ] `lp group default permission list`, `lp group mod permission list`,
      `lp group admin permission list` look correct.
- [ ] Assign players: `lp user <name> parent set default`.
- [ ] Assign staff: `lp user <name> parent add mod` (and `admin` for leads).
- [ ] **Also op staff at level 2** for `/relic`, `/relics`, `/tourney`, and other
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

```bash
sudo install -m 0644 server/pesu-mc-s4.service /etc/systemd/system/pesu-mc-s4.service
# edit WorkingDirectory / memory / JAVA_HOME if your layout differs
sudo systemctl daemon-reload
sudo systemctl enable --now pesu-mc-s4
journalctl -u pesu-mc-s4 -f
```

- [ ] `systemctl status pesu-mc-s4` is `active (running)`.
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

- [ ] `backups/backup.log` shows a new archive each hour.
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
- [ ] Wrong password 6× triggers the EasyAuth cool-down.
- [ ] A whitelisted alt can join; a non-whitelisted name cannot.
- [ ] `/duel`, `/queue`, `/party`, `/kit list`, `/kit edit <kit>`, `/kit cancel`,
      `/kit reset`, `/spec`, `/tourney join`, `/quests`, `/sit` and Simple Voice
      Chat work for a normal player.
- [ ] `/grim alerts` shows a test flag if staff deliberately trigger one.
- [ ] `/relic status` works; events are not already running unless intended.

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

## 4. Rollback plan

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
4. `chown -R minecraft:minecraft world config ...`.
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
2. Restore `config/EasyAuth/` and `easyauth.db` from backup.
3. Start; test `/register`/`/login` with a staff account.
4. Use `/easyauth` rescue commands only for a locked-out admin; never bypass the gate for
   everyone.

### 4.6 Border/pre-gen mistake

- `worldborder set <previous>` restores the border.
- `chunky cancel` stops a runaway pre-gen; `chunky pause`/`continue` resume it.
- If a bad pre-gen filled the disk, stop the server, remove only the new region files
  (with a backup first), and restart; do not delete the world root.

---

## 5. Links and quick reference

| Need | File |
| --- | --- |
| Server architecture, mod list, config schema | [`docs/SERVER_OPS.md`](SERVER_OPS.md) |
| Student install/auth/gameplay | [`docs/PLAYER_GUIDE.md`](PLAYER_GUIDE.md) |
| EasyAuth Mode B details | [`server/config/EasyAuth/README.md`](../server/config/EasyAuth/README.md) |
| GrimAC tolerance/fallback | [`server/config/GrimAC/README.md`](../server/config/GrimAC/README.md) |
| LuckPerms groups | [`server/config/luckperms/setup-groups.txt`](../server/config/luckperms/setup-groups.txt) |
| systemd unit | [`server/pesu-mc-s4.service`](../server/pesu-mc-s4.service) |
| Pack address stamper | [`tools/set-pack-server.py`](../tools/set-pack-server.py) |
| Backup script | [`server/backup.sh`](../server/backup.sh) |
| Mod manifest | [`server/mods-manifest.tsv`](../server/mods-manifest.tsv) |

**Golden rule:** the committed repo always keeps the placeholder `play.example.invalid`
and zero secrets. Real addresses/credentials are applied only on the deployment host or
inside the privately distributed `.mrpack`.
