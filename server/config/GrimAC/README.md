# GrimAC on the Relicbound Fabric server

**Status: Fabric build available for Minecraft 26.2. Installed as an optional server-side
mod.** The old assumption that GrimAC is Paper-only is no longer correct — Modrinth
publishes an official `grimac-fabric` artifact built from
<https://github.com/GrimAnticheat/Grim>.

## Pinned artifact

| Field | Value |
| --- | --- |
| Jar | `grimac-fabric-2.3.75-078259b.jar` |
| Modrinth project | [`grimac`](https://modrinth.com/mod/grimac) (`LJNGWSvH`) |
| Version | `2.3.75-078259b` (published 2026-12-09) |
| Minecraft | `26.2` (range `>=26.1.2 <26.5`) |
| Loader | Fabric |
| Download | <https://cdn.modrinth.com/data/LJNGWSvH/versions/lRibClVX/grimac-fabric-2.3.75-078259b.jar> |
| SHA-512 | `488df0a952787d17d43191a4dfc728d1a08077fc6c3495b5b9b033ebafd646d98fa42423f8cbdd45d77ae8c1e983408527fafa451c6edd1c0aecf30a67a4ac1d` |

GrimAC is **server-side only**. Do not add it to the client pack and do not add it to
`allowedModIds` — clients never load it, so the Relicbound strict client-mod check is
unaffected.

## Datastore / SQLite warning (static jar inspection)

This Fabric artifact does **not** bundle `sqlite-jdbc`, so with the upstream default
datastore routing the first boot logs:

```text
[grim-datastore] SQLite JDBC driver missing: org.sqlite.JDBC
[grim-datastore] no v2 routes installed
```

The relevant configuration is `config/GrimAC/database.yml`. Upstream defaults live in the
jar at `database/en.yml`; the routing keys that trigger SQLite are:

```yaml
database:
  enabled: true
  routing:
    violation: sqlite
    session: sqlite
    player-identity: sqlite
    setting: sqlite
    blob: none
```

The routed SQLite backend then reads `config/GrimAC/databases/sqlite.yml` (upstream default
in the jar at `databases/sqlite/en.yml`), whose key `sqlite.path: data/history.v1.db`
selects the file. Because `org.sqlite.JDBC` is not on the Fabric classpath, v2 backend
construction fails before that file is created.

Class-level confirmation (`unzip -Z1` / `unzip -p` + `strings`, no server boot):

* `ac/grim/grimac/internal/storage/backend/sqlite/v2/SqliteBackendV2` hard-codes
  `org.sqlite.JDBC` and `jdbc:sqlite:`; the driver is absent, so backend construction
  fails and `ac/grim/grimac/manager/datastore/DataStoreLifecycle` reports
  `no v2 routes installed`.
* `ac/grim/grimac/manager/datastore/DataStoreConfigBuilder` reads `database.enabled`;
  when false, `DataStoreLifecycle` logs
  `[grim-datastore] disabled in database.yml - skipping storage init` and never opens
  SQLite.

**Shipped fix:** `server/config/GrimAC/database.yml` sets `database.enabled: false`
(and `server-name: "PESU-MC-S4"`). This disables persistent violation history and
`/grim history`; **persistent `/grim history` is unavailable in the shipped
configuration.** Live checks, `/grim alerts`, `/grim verbose`, and exemptions are
unaffected and remain active. Staff review flags via live `/grim alerts`,
`grep -i grim logs/latest.log`, and Ledger rollback/audit. No jar edit is needed.

To re-enable history later: install a `sqlite-jdbc` driver compatible with the server, or
route `violation`/`session`/`player-identity`/`setting` to a working MySQL/Postgres/Mongo/
Redis backend, set `enabled: true`, and restart. `config-flavor`/`config-version` must stay
`V2`/`1` for this build.

## First run

GrimAC generates the rest of its configuration on first server start under
`config/GrimAC/` (same directory as this note). Do not hand-write `config.yml` before the
first boot; let GrimAC generate it, then edit the generated file. The shipped
`database.yml` is a deliberate pre-boot override and may be replaced by a future GrimAC
config migration — re-check `database.enabled` after upgrading.

Useful commands (as console/op):

```
grim
grim reload
grim verbose
grim alerts
```

With `database.enabled: false`, `/grim history` and `/grim history migrate` are unavailable.
Review flags using live `/grim alerts`, `grep -i grim logs/latest.log`, and Ledger.

## Day-1 punishments template

`config/GrimAC/punishments.yml` is a pre-boot, Day-1 template. It was written against
the exact default shipped inside this jar:
`META-INF/jars/grimac-fabric-official-...jar -> META-INF/jars/common-2.3.75-078259b.jar
-> punishments/en.yml`. The schema is:

```yaml
Punishments:
  <Group>:
    remove-violations-after: 300      # seconds
    checks: ["CheckName", "!Excluded"]
    commands: ["<threshold>:<interval> <command>", ...]
```

GrimAC only interprets `[alert]`, `[log]`, `[webhook]` and `[proxy]` as sentinels;
anything else is dispatched as a normal server command. `%player%`, `%vl%`,
`%check_name%`, `%description%`, `%verbose%`, `%brand%`, `%version%`, `%ping%` and
`%tps%` are replaced before dispatch.

Day-1 policy in that file:

* **Alert early, never auto-ban.** No `ban`, `tempban` or `mute` commands exist in the
  template. Persistent `/grim history` is disabled (`database.enabled: false`); staff
  review live `/grim alerts`, `grep -i grim logs/latest.log`, and Ledger before acting.
* **Only `BadPackets` kicks, at sustained high-VL.** `BadPackets` alerts at `10:10` and
  kicks with `80:40 kick %player% [Grim] sustained bad-packet violations (%vl%)`.
  `Simulation`, `Reach`, `Hitboxes`, `Misc`, `Knockback`, `Post`, `Combat`, and
  `Autoclicker` are strictly alert/log-only — no kick or ban commands — because campus
  Wi-Fi jitter, Better Combat reach animations, Hang Glider movement, and Waystones
  teleports can trip them. Their alert thresholds stay unchanged, while `[log]` lines are
  deduplicated to cut campus-jitter log spam: `5:5 [log]` on `Simulation`, `Knockback`,
  `Post`, `Misc`, `Combat`, and `Autoclicker`; `3:3 [log]` on `Reach` and `Hitboxes`
  (`BadPackets` keeps `1:1 [log]`).
* **Alert thresholds by group:** `Simulation` `15:15`, `Knockback` `10:10`, `Post`
  `20:20`, `BadPackets` `10:10`, `Reach` `5:5`, `Hitboxes` `10:5`, `Misc` `15:10`,
  `Combat` `20:20`, `Autoclicker` `20:20`.
* **Reach never cancels hits.** `config.yml` sets `Reach.block-impossible-hits: false`
  so Better Combat arc/reach swings, knockback movement and modded mobile hitboxes are
  still checked and alerted but never silently dropped. `Reach` and `Hitboxes` remain
  alert/log-only; vanilla and Better Combat attack handling stay authoritative.
* **Setbacks stay in `config.yml`.** Grim's automatic movement setback is controlled by
  `Simulation.setback-violation-threshold`, `max-advantage` and `max-ceiling`; this file
  does not and cannot change those values. Leave them at the conservative defaults for
  Day 1. If a specific venue link is extremely lossy, raise `max-transaction-time` from
  `60` to `120` in the generated `config.yml`, reload, and watch the alert log before
  touching the punishment thresholds.

`punishments.yml` is a normal Grim config file: edit it, then `/grim reload`. If a syntax
error is logged (`Error while loading punishments.yml!`), Grim keeps the previous rules;
fix the YAML and reload again. The file must keep the top-level `Punishments:` key.

## Conservative rollout / tolerance

GrimAC's defaults are designed to be playable. For this modded, high-latency event server:

1. Boot once and leave the defaults for a full session.
2. Watch the log for `Grim`/`[GrimAC]` false positives before enabling punishments.
3. If players on high ping get transaction-timeout kicks, raise `max-transaction-time`
   from `60` to `120` in `config/GrimAC/config.yml`, then `/grim reload`.
4. Keep `experimental-checks: false` until the server has a stable player base.
5. Do not raise `packet-spam-threshold` unless packet-spam kicks are observed; it weakens
   a useful check.

Because the pack contains movement-affecting mods (Hang Glider, Better Combat, Waystones,
Traveler's Backpack), test reach/movement checks with real clients before relying on the
`BadPackets` kick.

## Fallback (no hard dependency)

The server must remain playable with GrimAC removed:

1. Stop the server.
2. Delete `mods/grimac-fabric-2.3.75-078259b.jar` (or move it to `ready-mods/`).
3. Start the server. No client-side change is required.

The Relicbound handshake (`enableClientModCheck` / `strictWhitelistMode`), the vanilla
whitelist, and `online-mode=true` remain active. GrimAC is defence in depth, not the only
gate.
