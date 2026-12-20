# EasyAuth on the Relicbound Fabric server

**Status: installed, server-side only, required for Mode B.** EasyAuth provides
`/register` and `/login` for cracked/offline accounts (SKLauncher, Prism offline mode,
etc.) and auto-login for premium accounts. The shipped template targets Mode B
(`online-mode=false`) for the public PESU MC S4 launch; EasyAuth becomes the password gate
and the vanilla whitelist remains the admission gate. It is still optional in Mode A
(`online-mode=true`): premium players auto-login and the jar can be removed.

## Pinned artifact

| Field | Value |
| --- | --- |
| Jar | `easyauth-mc26.2-3.5.2.jar` |
| Modrinth project | [`easyauth`](https://modrinth.com/mod/easyauth) (`aZj58GfX`) |
| Version | `3.5.2` |
| Minecraft | `26.2` |
| Loader | Fabric (requires Fabric API) |
| Download | <https://cdn.modrinth.com/data/aZj58GfX/versions/fzv64U0w/easyauth-mc26.2-3.5.2.jar> |
| SHA-512 | `2254881bdd056f72cd400511c07951db27077c35065869c2d339d125d3bc6e6610be27f68a49351f6bd9908af69d536eea76b613ac467c1819dbe9c73b1a7af7` |

## Configuration

EasyAuth writes its config on first start:

* `config/EasyAuth/main.conf` — HOCON main settings (auth, sessions, spawn).
* `config/EasyAuth/extended.conf` — extended/client-companion settings.
* `config/EasyAuth/storage.conf` — database type/path (`sqlite` →
  `EasyAuth/easyauth.db`) plus unused MySQL/MongoDB/PostgreSQL defaults.
* `config/EasyAuth/technical.conf` — technical settings.
* `config/EasyAuth/translation.conf` — server-side translation message defaults.
* `EasyAuth/easyauth.db` — SQLite database at the **server root** (not under `config/`),
  matching EasyAuth's default `EasyAuth/easyauth.db` `sqlitePath`.

EasyAuth 3.5.2 refuses to start with "`storage.conf was not found`" when a
pre-seeded `main.conf` exists without the companion configs, so the S4 bundle
ships **all five** config files. `main.conf` and `extended.conf` are hardened
overlays (`session-timeout=0`, `max-login-tries=5`, `kick-timeout=120`,
`reset-login-attempts-timeout=120`, `min-password-length=8` (minimum 8
characters), `hide-player-coords=false`,
`allowed-custom-packets=["relicbound:mod_check"]`, and a NAT-safe `ip-limit`
block); `storage.conf`, `technical.conf`, and `translation.conf` are the matching
generated defaults. Do not commit player databases; let the first boot create
them, then edit the generated files.

Every key in the shipped template was checked against EasyAuth `3.5.2` before writing:

| Config file | Source class (jar) | Fields used |
| --- | --- | --- |
| `main.conf` | `xyz.nikitacartes.easyauth.config.MainConfigV1` | `premiumAutoLogin`, `offlineByDefault`, `floodgateAutoLogin`, `sessionTimeout`, `maxLoginTries`, `kickTimeout`, `resetLoginAttemptsTimeout`, `enableGlobalPassword`, `singleUseGlobalPassword`, `hidePlayerCoords`, `vanishUntilAuth`, `worldSpawn`, `debug`, `configVersion` |
| `extended.conf` | `xyz.nikitacartes.easyauth.config.ExtendedConfigV1` | `allow*`, `allowedCustomPackets`, `teleportationTimeoutMs`, `minPasswordLength`, `maxPasswordLength`, `usernameRegexp`, `allowCaseInsensitiveUsername`, `preventOfflinePlayersWithOnlineUsernames`, `checkOfflinePlayersWithOnlineUsernames`, `ipLimit` |
| `extended.conf` (`ip-limit`) | `ExtendedConfigV1$IpLimitSettings` | `enabled`, `maxAccountsPerIp`, `blockExcessRegistration`, `notifyAdmins`, `exemptIps`, `cacheExpirySeconds`, `maxConcurrentSessionsPerIp`, `exemptOnlinePlayers` |
| `storage.conf` | `xyz.nikitacartes.easyauth.config.StorageConfigV1` | `database-type`, `sqlite.*`, `mysql.*`, `mongodb.*`, `postgresql.*` (SQLite default `EasyAuth/easyauth.db`) |
| `technical.conf` / `translation.conf` | EasyAuth 3.5.2 generated defaults | server-side translation on (`en_us`) with empty `text` overrides |

The class field names are serialised by EasyAuth's Configurate/HOCON layer as
lower-case-dashed keys, so `teleportationTimeoutMs` → `teleportation-timeout-ms`,
`minPasswordLength` → `min-password-length`, `ipLimit` → `ip-limit`, and so on. Do not
invent keys: unknown keys are ignored by the loader and give a false sense of hardening.

### Pre-auth spawn safety (required)

EasyAuth's built-in `world-spawn` default is `(0, 64, 0)`, which is a lava lake on the S4
world. Leave `hide-player-coords = false` unless `world-spawn` has been verified. The
shipped S4 reference spawn is:

```hocon
hide-player-coords = false   # set true only after verifying world-spawn
world-spawn {
    dimension = "minecraft:overworld"
    x = 80.5
    y = 73.0
    z = -111.5
    yaw = 0.0
    pitch = 0.0
}
```

`(80, 72, -112)` is a `grass_block`; `y=73..74` are `short_grass` + air. The `x/z` values
are block centres and `y=73` puts the player's feet on top of the grass. On a fresh world
re-verify the column (or run `/easyauth setspawn` in-game before enabling the flag).

Also keep `teleportation-timeout-ms = 500` (not the old 20 ms) so the first
movement/teleport-confirm round-trip is not re-teleported on almost every packet, and
`session-timeout = 0` — this expires sessions immediately (it does **not** mean "never
expire") and disables persistent auto-login across reconnects, so players must run `/login`
on every join and `/logout` on shared or lab PCs. `kick-timeout = 120` covers the 150-second
Relicbound ModCheck window and `max-concurrent-sessions-per-ip = 110` leaves headroom above
`max-players=100` on campus NAT.

## Deployment modes (choose one deliberately)

### Mode A — `online-mode=true` (premium accounts only; optional alternative)

```properties
online-mode=true
enforce-secure-profile=true
white-list=false
enforce-whitelist=false
```

* Mojang authentication is enforced; only premium accounts can join.
* EasyAuth is **optional**. Premium players are auto-logged in, so `/register` and `/login`
  are not part of the normal flow. Removing the jar is safe.
* The whitelist is off by default; if enabled, it holds Mojang names/UUIDs.

### Mode B — `online-mode=false` + EasyAuth (mixed / college clients)

```properties
online-mode=false
enforce-secure-profile=false
white-list=false
enforce-whitelist=false
```

* Mojang auth is off, so **EasyAuth is the password gate**: first join requires
  `/register <password> <password>`, then `/login <password>` each session.
* The whitelist ships off (`white-list=false`, `enforce-whitelist=false`). EasyAuth is
  the primary admission gate; if you enable the whitelist for invite-only play, curate it
  by username because there is no Mojang UUID check.
* **Account-squatting mitigation:** because there is no Mojang UUID check, anyone could
  join with a whitelisted username that has not yet run `/register` and claim it with their
  own password. Coordinate whitelist onboarding and verify each student's IGN via Discord
  before adding them (or run a supervised pre-registration window), so another student
  cannot squat an unregistered whitelisted username with `/register`.
* Harden `config/EasyAuth/main.conf` (password rules, session persistence, login timeout)
  and back up the EasyAuth SQLite database (`EasyAuth/easyauth.db`) plus LuckPerms storage
  (`mods/luckperms/`) together with the world.
* EasyAuth cancels serverbound custom payloads from unauthenticated players. The Relicbound
  client retries `relicbound:mod_check` every 2s until the server acks, so this is not
  fatal; the shipped `config/EasyAuth/extended.conf` also exempts the very first packet:

  ```hocon
  allowed-custom-packets = ["relicbound:mod_check"]
  allow-all-packets = false
  ```

  Only the mod-check channel is exempted; all other custom payloads still require auth.
  Never replace this with `allow-all-packets=true`.
* Never run Mode B without EasyAuth or another auth plugin — unauthenticated clients could
  otherwise join under any username.

### Mode B production checklist (cracked / SKLauncher + whitelist)

Apply in this order; every item is verifiable from the shipped config or a console command.

- [ ] `server.properties` has `online-mode=false`, `enforce-secure-profile=false`,
      `white-list=false`, `enforce-whitelist=false` (default).
- [ ] `whitelist.json` contains every admitted username; `whitelist reload` then
      `whitelist list` shows them. Remove players with `whitelist remove <name>`.
- [ ] `main.conf`: `premium-auto-login=false`, `offline-by-default=false`,
      `session-timeout=0`, `max-login-tries=5`, `kick-timeout=120`,
      `reset-login-attempts-timeout=120`.
- [ ] `extended.conf`: `min-password-length=8` (minimum 8 characters),
      `max-password-length=-1`,
      `allow-case-insensitive-username=false`,
      `prevent-offline-players-with-online-usernames=true`,
      `check-offline-players-with-online-usernames=true`.
- [ ] `extended.conf`: `allow-custom-packets=false`, `allow-all-packets=false`,
      `allowed-custom-packets=["relicbound:mod_check"]`.
- [ ] `extended.conf`: `teleportation-timeout-ms=500`, `player-invulnerable=true`,
      `player-ignored=true`, `hide-inventory=true`.
- [ ] `ip-limit` reviewed for the venue's NAT. Shipped values (`enabled=true`,
      `max-accounts-per-ip=250`, `block-excess-registration=true`,
      `max-concurrent-sessions-per-ip=110`) are a flood guard for a 100-player
      campus/hostel server where many students share one egress IP
      (`max-players=100`, so 110 leaves headroom above a fully packed NAT). If launch-day
      registrations exceed the cap, raise it or set `enabled=false`; do not lower it to
      2-3 on a NAT network.
      Note `exempt-online-players` only applies when `premium-auto-login = true` (it has
      no effect in Mode B).
- [ ] `hide-player-coords=false` until `world-spawn` is re-verified in this world (or
      `/easyauth setspawn` was run). Then set it `true` to hide unauthenticated coords.
- [ ] The EasyAuth SQLite DB (`EasyAuth/easyauth.db` at the server root) and LuckPerms
      storage (`mods/luckperms/luckperms-h2-v2.mv.db`) are included in `server/backup.sh`
      and any off-host backup/restore. Never commit either to git.
- [ ] First-run test with a fresh cracked client: join → `/register passphrase passphrase` →
      disconnect → rejoin → `/login passphrase`; then enter 5 wrong passwords and confirm the
      120-second kick triggers on the next attempt (and test `/logout` on a shared PC).
- [ ] Do not run `/easyauth` admin commands (`markAsOnline`, `markAsOffline`, `clearUuid`)
      to bypass the password gate in production; they are rescue tools only.

See `docs/SERVER_OPS.md` §5 and `docs/LAUNCH_CHECKLIST.md` for the full launch sequence.

## Removal

EasyAuth is optional. Stop the server, remove
`mods/easyauth-mc26.2-3.5.2.jar`, and restart. No client-side change is required (the
client pack does not include EasyAuth).
