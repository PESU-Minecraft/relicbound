# C1 — Real-client verification runbook (Linux + Apple Silicon macOS)

This is the acceptance test for the S4 client/server integration. C1 was **not
executed in the agent sandbox** (3.3 GB RAM / ~1.3 GB free, 4 cores) because it
cannot host a modded Fabric 26.2 server plus two full modpack clients.

Run it on either:

- **Linux:** ≥ 8 GB free RAM (12 GB+ recommended), modern 6+ core CPU.
- **Apple Silicon macOS (M-series, 24 GB RAM / 10 cores):** this is the
  reference host. Suggested allocation: server `-Xmx8G`, each client
  `-Xmx3G`, leaving headroom for macOS, Prism and the JVM.

Both hosts run **Java 25** (Minecraft 26.2 / Fabric Loader 0.20.1).

---

## 1. What C1 must prove

- Two real Fabric 26.2 clients join the test server (headless or Prism).
- All **7 reworked relics** are exercised, plus the 4 Mythic server-unique
  variants.
- **Better Combat** full-charge swings resolve our `weapon_attributes` presets
  and play the correct animations; **0** `Failed to resolve weapon attributes`
  lines in either log.
- **GrimAC reports 0 setbacks/flags** for the relic movement/teleport bursts.
- **Waystones** travel is locked during Relicbound events, Bounty Hunt and PvP combat.
- **Traveler's Backpack** cannot duplicate relics (worn / placed / nested shulker).
- **Structure Hunt** resolves a real installed structure or biome.
- **Relic Shard loot injection** fires inside the listed modded chest tables.
- TPS stays **above 19.5** during ability spam and a **Spark profile** is captured.
- Client logs contain **0 errors**.

---

## 2. Tooling

- **HeadlessMC 3.0.0-RC9** (`headlessmc.jar`). Download:
  <https://github.com/headlesshq/headlessmc/releases>.
- **Java 25** (Temurin or Microsoft OpenJDK). Verify:
  ```bash
  java -version   # must report 25.x
  ```
- The server bundle (`server/` in the repo; on the Mac:
  `$HOME/Downloads/Minecraft/pesu-mc-s4-server-26.2`) and the client pack
  `dist/PESU-MC-S4-26.2.mrpack` (on the Mac:
  `$HOME/Downloads/Minecraft/PESU-MC-S4-26.2.mrpack`).
- Optional GUI client: **Prism Launcher** (see §5).

> The pack ships the public server address (`pesumc.top`, "PESU MC S4"). For C1
> always join `127.0.0.1:25565` explicitly; never rely on the `servers.dat`
> entry.

---

## 3. Test server — Linux

```bash
# 1. Create a test server dir and install Fabric 26.2 (loader 0.20.1)
java -jar headlessmc.jar server add fabric 26.2 -d /srv/pesu-s4-test -n s4-test

# 2. Copy the production bundle and populate server mods
cp -a server/. /srv/pesu-s4-test/
cd /srv/pesu-s4-test
sh sync-mods.sh            # SHA-512 verified; downloads/copies the full server set

# 3. Test-only settings (do NOT use these in production)
python3 - <<'PY'
import json, re, pathlib
p = pathlib.Path('server.properties')
s = p.read_text()
s = re.sub(r'(?m)^online-mode=.*$',        'online-mode=false',        s)
s = re.sub(r'(?m)^white-list=.*$',         'white-list=false',         s)
s = re.sub(r'(?m)^enforce-whitelist=.*$',  'enforce-whitelist=false',  s)
p.write_text(s)

c = json.loads(pathlib.Path('config/relicbound.json').read_text())
# Option A is the shipped default: strictWhitelistMode=false,
# requireCoreJarIntegrity=true (5 core mods + pinned core JAR hashes) + blockedModIds.
c['strictWhitelistMode'] = False
pathlib.Path('config/relicbound.json').write_text(json.dumps(c, indent=2))
PY

# 4. Start with enough heap (6-8 GB for the full mod set + world gen)
java -Xms4G -Xmx8G -XX:+UseG1GC -jar fabric-server-launch.jar nogui
```

Keep **GrimAC enabled** (its datastore stays disabled: `database.enabled: false`,
`server-name: PESU-MC-S4`). After the first boot run `/grim verbose` and
`/grim alerts` from the console so live flags are visible; review
`logs/latest.log` and Ledger for history because persistent `/grim history` is
unavailable.

**Option A is intentional:** `strictWhitelistMode=false` is kept in production
because students may add client mods. Core JAR integrity
(`requireCoreJarIntegrity=true`, 5 core mods + pinned hashes),
`blockedModIds`, EasyAuth, the whitelist, GrimAC and Ledger all remain active;
extra non-core mods are audit-logged rather than kicked. `AmbientSounds` stays
in the base pack (client-optional, server-unsupported).

---

## 4. Test server — Apple Silicon macOS (24 GB / 10 cores)

```bash
# 0. Point the shell at a JDK 25 (install Temurin/Microsoft 25 first, or use
#    the JDK bundled with Prism and copy its path here)
export JAVA_HOME="$(/usr/libexec/java_home -v 25)"
export PATH="$JAVA_HOME/bin:$PATH"
java -version

# 1. Work in the server bundle you already extracted
cd $HOME/Downloads/Minecraft/pesu-mc-s4-server-26.2

# 2. Ensure the launch jar + mods are present (idempotent, SHA-512 checked)
ls fabric-server-launch.jar || java -jar fabric-server-launch.jar --help >/dev/null 2>&1
sh sync-mods.sh

# 3. Test-only settings (macOS-safe; python avoids GNU/BSD sed differences)
python3 - <<'PY'
import json, re, pathlib
p = pathlib.Path('server.properties')
s = p.read_text()
s = re.sub(r'(?m)^online-mode=.*$',        'online-mode=false',        s)
s = re.sub(r'(?m)^white-list=.*$',         'white-list=false',         s)
s = re.sub(r'(?m)^enforce-whitelist=.*$',  'enforce-whitelist=false',  s)
p.write_text(s)

c = json.loads(pathlib.Path('config/relicbound.json').read_text())
# Option A default: strictWhitelistMode=false with 5 core JAR hashes + blockedModIds.
c['strictWhitelistMode'] = False
pathlib.Path('config/relicbound.json').write_text(json.dumps(c, indent=2))
PY

# 4. Start the server. 24 GB host: leave room for two 3 GB clients + Prism.
java -Xms4G -Xmx8G -XX:+UseG1GC -jar fabric-server-launch.jar nogui
```

macOS notes:

- If Gatekeeper blocks the launch jar or a downloaded mod:
  `xattr -dr com.apple.quarantine .`
- `sync-mods.sh` uses `sha512sum`; on a stock macOS without coreutils use
  `brew install coreutils` (provides `sha512sum`) **or** run the sync from a
  Linux box / containerised shell. The bundle should normally already be
  populated, in which case re-running is a no-op.
- Allow the JVM to accept local connections when macOS prompts ("Allow
  incoming network connections").
- Server heap 8 GB is safe on 24 GB; do not exceed ~10 GB so the two clients
  and the OS stay responsive.

---

## 5. Two headless clients (Linux + macOS)

```bash
# Create two independent client profiles (separate game dirs).
# Linux:
java -jar headlessmc.jar profile add fabric 26.2 -d /srv/hmc/c1 -n c1
java -jar headlessmc.jar profile add fabric 26.2 -d /srv/hmc/c2 -n c2

# macOS (paths under $HOME):
java -jar ~/Downloads/headlessmc.jar profile add fabric 26.2 -d "$HOME/hmc/c1" -n c1
java -jar ~/Downloads/headlessmc.jar profile add fabric 26.2 -d "$HOME/hmc/c2" -n c2
```

Install the pack. Try the local `.mrpack` first (HeadlessMC supports the
`modpack` type). Use the Mac path shown for the Apple Silicon host:

```bash
# Linux
java -jar headlessmc.jar mod add modpack /abs/path/PESU-MC-S4-26.2.mrpack c1
java -jar headlessmc.jar mod add modpack /abs/path/PESU-MC-S4-26.2.mrpack c2

# macOS
java -jar ~/Downloads/headlessmc.jar mod add modpack \
  "$HOME/Downloads/Minecraft/PESU-MC-S4-26.2.mrpack" c1
java -jar ~/Downloads/headlessmc.jar mod add modpack \
  "$HOME/Downloads/Minecraft/PESU-MC-S4-26.2.mrpack" c2
```

If the local `.mrpack` is rejected, use Prism (§6) to unpack it, or install the
curated minimum and copy `build/libs/relicbound-1.0.0.jar` into
`<profile>/mods/`: fabric-api, waystones, travelersbackpack, bettercombat,
geckolib, puzzleslib, forgeconfigapiport, cloth-config, playeranimator.

Do **not** put GrimAC, Ledger, Spark, Chunky or EasyAuth in the client mods;
they are server-side only.

Launch both clients offline, headless, against the test server:

```bash
# Linux
java -jar headlessmc.jar launch c1 --offline -lwjgl \
  --server 127.0.0.1:25565 -j "-Xmx2G" > /srv/hmc/c1.log 2>&1 &
java -jar headlessmc.jar launch c2 --offline -lwjgl \
  --server 127.0.0.1:25565 -j "-Xmx2G" > /srv/hmc/c2.log 2>&1 &

# macOS Apple Silicon (2 x 3 GB; 24 GB host)
java -jar ~/Downloads/headlessmc.jar launch c1 --offline -lwjgl \
  --server 127.0.0.1:25565 -j "-Xmx3G" > "$HOME/hmc/c1.log" 2>&1 &
java -jar ~/Downloads/headlessmc.jar launch c2 --offline -lwjgl \
  --server 127.0.0.1:25565 -j "-Xmx3G" > "$HOME/hmc/c2.log" 2>&1 &
```

Apple Silicon note: HeadlessMC must resolve the `natives-macos-arm64` LWJGL
natives. If `-lwjgl` fails, omit that flag (HeadlessMC 3.x auto-selects the
native set) and use a native **arm64** JDK 25, not a Rosetta x86_64 JVM.

---

## 6. Prism Launcher — real GUI client (macOS / Linux)

Use this when a human wants to watch the swings and loot animations. It is the
same client set as the headless profiles, so findings transfer 1:1.

1. **Add Instance → Import from file** → select
   `$HOME/Downloads/Minecraft/PESU-MC-S4-26.2.mrpack`
   (or `dist/PESU-MC-S4-26.2.mrpack`).
2. **Instance → Edit → Settings → Java:** pick a **Java 25** runtime
   (arm64 on Apple Silicon). Enable "Skip compatibility checks" only if the
   launcher mislabels 26.2.
3. **Settings → Memory:** 4 GB minimum, 6 GB comfortable.
4. Start the instance **once offline** against the local server
   (`Multiplayer → Direct Connect → 127.0.0.1`). Do not edit `servers.dat`; the
   shipped entry points at `pesumc.top` ("PESU MC S4").
5. Launch a second Prism instance from a **copy** of the instance (unique game
   dir) for the two-client checks if you prefer GUI over HeadlessMC.

---

## 7. Test matrix

Op both clients, then drive the run from the server console. Canonical
`/relics give` ids are listed; the internal item id is shown in parentheses when
it differs.

```text
# 7 reworked combat relics
/relics give c1 arcanite_reaper          # item: stormcaller_axe
/relics give c1 phantom_blade
/relics give c1 blackhand                # item: bloodfang_mace
/relics give c1 soulreaper_bow
/relics give c1 dawnbreaker
/relics give c1 whisperwind
/relics give c1 blight_scythe

# 4 Mythic server-unique variants (only these four have Mythics)
/relics give c1 mythic_arcanite_reaper
/relics give c1 mythic_phantom_blade
/relics give c1 mythic_blackhand
/relics give c1 mythic_soulreaper_bow

# Utility / support items (recommended; count toward the 1C+1U loadout except Scepter)
/relics give c1 forgeheart
/relics give c1 zephyr_boots
/relics give c1 architects_scepter
/relics give c1 shard                    # 16 Relic Shards
/relics selftest
```

| # | Check | How | Pass |
|---|-------|-----|------|
| 1 | **Arcanite Reaper** (`stormcaller_axe`) | full-charge swings bank Storm Charge; swing at full charge; `R` Chain Tempest | 0–3 charges (Mythic 0–4), reset after 10s out of combat; full-charge 120° Arcing Cleave 4.0b +3.0 (Mythic 4.5b/+3.5); `R` 9s/8s 2t 10b Chain Tempest 3.0 + 1.5/charge on 3 targets (Mythic 4), 60% chain falloff, no Slowness/lock; whiff refunds cooldown; Mythic 3s Afterstorm free recast at 50%; **no Grim setback** |
| 2 | **Phantom Blade** | rear or timed post-`R` hit; `R` Shadow Blink; kill a mob; recast `R` for Snapback | Shadow Strike +3.5 (Mythic +4.0) from behind or within 1.5s after Blink; `R` 8s/7s 4t Blink lands behind target (9b/6.5b; Mythic 10.0b/7.5b); 4s Snapback, 0.1s recast; kill grants **2.5s Speed I + 40% cooldown refund** (Mythic 3.5s/60%, 2.5s floor) — **not invisibility**; Mythic adds 0.3s Judgement Slash 4.0 AP + 3s Cut Scar 1.0 AP; **no setback / no wall tunnel** |
| 3 | **Blackhand** (`bloodfang_mace`) | 3 full-charge hits; `R` Molten Vault → Seismic Slam | 3 hits (3 Mythic) light Cinder 0.3s fuse blasting 4.0/4.5 within 2.8b/3.2b (shield-blockable); `R` 13s/11s 5t telegraph Vault leaps 8b (3b headroom) → 4.5b/5.0b slam for 4.0/5.0 (1.8b vertical envelope), facing shield halves, low ceiling refunds Vault, Zephyr Updraft cancels for 50%; 7b fireless Fissure; Mythic adds Slag Pool + ring Fissure; **no setback** |
| 4 | **Soulreaper Bow** | full-draw shots; mark a second target; `R` Soul Piercer | Full-draw (≥85%) applies 1 Soul Mark 6s/8s (Mythic adds 1.5s Glow/2s Wither); 2nd mark detonates 2.5/3.5 AP and bounces 1.25/1.75 within 5b, cross-archer 50%; close attackers ≤4.5b trigger 12s Soul Repulse (1.0); `R` 14s/12s 6t windup Soul Piercer 28b/34b for 5.0/6.0 + 2.0/2.5 per mark, 0.55× per wall (max 2), obsidian stops, facing shield blocks 60%, wallbang splash 2.5/3.0; Mythic adds 4s Licht Regen (3 piercing arrows); bow uses `bow_two_handed_heavy` |
| 5 | **Dawnbreaker** | hit undead/boss; every 3rd hit; `R` Sunspire then right-click recall; 3 enemy hits | Smite +4.0 vs undead/boss; every 3rd hit Radiant Strike adds +2.5 in the swing + 2.5 burst in 2.5b and heals lowest injured ally 4.0 (self 1.5 if solo); `R` 18s 6t windup plants 8s 4.5b Sunspire (cleanses allies; allies +2 dmg/+1 armor, bearer +1 armor; enemies Slowness II + Glowing + Sunburn 1/2/3 per second); right-click recall 35% refund + 3s Speed I; 3 enemy hits in 60t shatter it and add 4s Broken Oath |
| 6 | **Whisperwind** | build Tailwind; `R` throw Javelin, `R` again to zip | Tailwind 0–3 (+0.6 dmg/+3% speed each, cap +9%); `R` 10s 3t windup 18b Javelin pins entity 2s / terrain 2.5s; zip uses 1-block step-assist, 3.5 armor-piercing impale + 35% refund (20% combat terrain), whiff floors cooldown at 3s; ≥4.0 damage/cobweb/Slowness II interrupts; Better Combat reach +0.55b; **no wall tunnel / no setback** |
| 7 | **Blight Scythe** | tip hits; hit <25% HP target; `R` Reaping Boomerang and catch it | ≥2.0b tip hits add +1.5 and apply Blight (max 3); Execute below 25% HP (+4%/stack) 2.5/3.5/4.5/5.5 (7.0 boss cap, 1.5s ICD); `R` 10s 4t windup boomerang 2.5 out (9t) / 1.0 apex / accelerating 3.5 AP return applying Wither/Blight; return heals 1.5 + 0.75 per extra target (cap 4.0); catch within 1.6b refunds 25%; R at apex recalls early; cannot swing while in flight |
| 8 | **Mythic variants** | give each of the 4 | Only Arcanite, Phantom Blade, Blackhand and Soulreaper Bow have 1-of-1 Mythic variants; gilded 3D model + enhanced stats/Mythic perk listed above; **not** available for Dawnbreaker/Whisperwind/Blight Scythe |
| 9 | **Better Combat swings** | full-charge swing every weapon | `two_handed: true` enforced for all 7 combat weapons; correct animation per preset (`double_axe`, `katana`, `hammer`, `claymore`, `spear`, `scythe`, `bow_two_handed_heavy`); **0** `Failed to resolve weapon attributes` lines in `c1.log`, `c2.log`, server log |
| 10 | **GrimAC** | `/grim verbose`, `/grim alerts`; check log; spam all abilities | **0 false setbacks / kicks** for relic movement + teleport bursts; live checks/alerts keep running (persistent `/grim history` is unavailable with `database.enabled: false`; server-name tag `PESU-MC-S4`); review logs/Ledger |
| 11 | **Waystones lock — event** | start any event (`/relics start blood_moon`), use a waystone/sharestone/portstone/warp plate | action bar `[Relicbound] Waystones are locked during <event>.`; travel blocked |
| 12 | **Waystones lock — combat** | start Bounty Hunt, take PvP damage, try to warp | lock message shows `PvP combat (Ns)`; travel blocked until tag expires |
| 13 | **Traveler's Backpack anti-dupe** | relic in worn backpack → place backpack → put a shulker inside → relog → re-give the same relic | loadout limit (1 combat + 1 utility) enforced; UID/ULID dedupe removes the duplicate; no extra relic appears |
| 14 | **Structure Hunt** | `/relics start structure_hunt` | boss bar names a real installed structure/biome from the config lists (16 structures / 11 biomes); reaching it completes the event |
| 15 | **Loot chest injection** | see §8 (fast path) and open real modded chests | `relicbound:relic_shard` drops at the configured chance/stack range |
| 16 | **TPS** | `/spark tps` during ability spam | **> 19.5** TPS |
| 17 | **Spark profile** | `/spark profiler start`, spam 60 s, `/spark profiler stop` | profile URL/file saved |
| 18 | **Client errors** | grep `c1.log`, `c2.log` | **0** `ERROR` / exception |
| 19 | **Utility relics** (recommended) | Forgeheart tree/ore; Zephyr Boots dash/`Shift+R` Updraft; Scepter build GUI | Forgeheart fells ≤32 logs / auto-smelts ores (sneak mines normally, 10% slower); Zephyr Speed I/no fall damage/double-jump dash/Updraft, Mace smash ×0.75, cancels armed Vault 50%; Scepter opens radial build GUI, exempt from 1C+1U, soulbound |

### Relic ability controls reference (current shipped rules)

All seven combat weapons are **Two-Handed (no offhand)** and enforce
`two_handed: true` in their Better Combat weapon attributes. Melee passives need
a full-charge swing (**≥85%**) and share an **8-tick per-attacker gate**; `R`
is Ability 2. Ability values below are the shipped `relics.json` defaults
(reloadable with `/relics reload`).

| Relic | Role / Better Combat preset | Passive / Ability 1 | `R` — Ability 2 | Mythic difference |
| ----- | --------------------------- | ------------------- | --------------- | ----------------- |
| **Arcanite Reaper** (`stormcaller_axe`) | Combat, Two-Handed, `double_axe` +0.15b | Storm Charge 0–3 (melee hits add 1; resets after 10s out of combat). At full charge, 120° Arcing Cleave 4.0b adds +3.0 in the swing. | **9s:** 2t Chain Tempest, 10b cone, 3.0 + 1.5/charge, up to 3 targets, 60% chain falloff, no Slowness/lock; whiff refunds full cooldown. | Charges 0–4; Cleave 4.5b +3.5; 8s Tempest up to 4 targets; 3s Afterstorm free recast at 50% damage. |
| **Phantom Blade** (`phantom_blade`) | Combat, Two-Handed, `katana` +0.05b | Rear hits or hits within 1.5s after Blink deal +3.5 Shadow Strike. | **8s:** 4t Shadow Blink behind target (9b target / 6.5b forward), 4s Snapback (0.1s recast). Kill grants 2.5s Speed I + 40% cooldown refund (2.5s floor). Hostile Sunspire refuses Blink (+2s penalty). | Strike +4.0; 7s Blink 10.0b/7.5b; kill 3.5s Speed I + 60% refund; adds 0.3s Judgement Slash 4.0 AP and 3s Cut Scar 1.0 AP. |
| **Blackhand** (`bloodfang_mace`) | Combat, Two-Handed, `hammer` +0.12b | Every 3 full-charge hits light Cinder: 0.3s fuse blasts 4.0 in 2.8b (shield-blockable). | **13s:** 5t Molten Vault, 8b leap (3b headroom) → 4.5b Seismic Slam for 4.0 (1.8b vertical envelope), plus 7b fireless slowing Fissure. Facing shield halves slam; low ceilings refund Vault; Zephyr Updraft cancels for a 50% refund; no fire. | Cinder 4.5 in 3.2b + Slag Pool; 11s Vault; slam 5.0 in 5.0b + ring Fissure. |
| **Soulreaper Bow** (`soulreaper_bow`) | Combat, Two-Handed bow, `bow_two_handed_heavy` (inherited reach) | Full-draw (≥85%) applies 1 Soul Mark for 6s. 2nd mark detonates for 2.5 AP and bounces 1.25 within 5b (cross-archer 50%). Close attackers ≤4.5b trigger 12s Soul Repulse (1.0). | **14s:** 6t windup Soul Piercer beam 28b, 5.0 + 2.0 per mark, 0.55× per wall (max 2), obsidian stops it, shields block 60%, wallbang splash 2.5 in 2.5b. May cast `R` from offhand when main hand is not another reworked combat relic. | Marks 8s (1.5s Glow/2s Wither); detonate 3.5 AP, bounce 1.75; 12s Piercer 34b for 6.0 + 2.5/mark, wallbang 3.0; adds 4s Licht Regen (3 piercing arrows). |
| **Dawnbreaker** (`dawnbreaker`) | Combat, Two-Handed, `claymore` +0.25b | Smite +4.0 vs undead/bosses. Every 3rd hit Radiant Strike: +2.5 in the swing and 2.5 burst in 2.5b, healing lowest injured ally 4.0 (self 1.5 if solo). | **18s:** 6t windup plants 8s 4.5b Sunspire; entry cleanses allies and grants +2 dmg/+1 armor (+1 bearer armor); enemies get Slowness II + Glowing and ramping Sunburn 1/2/3 each second. Right-click recall 35% refund + 3s Speed I; 3 enemy hits in 60t shatter it and add 4s Broken Oath. | None (no Mythic variant). |
| **Whisperwind** (`whisperwind`) | Combat, Two-Handed, `spear` +0.55b | Tailwind 0–3 stacks: +0.6 damage and +3% speed each (cap +9%). Taking ≥4.0 damage or cobweb/Slowness II interrupts an active zip. | **10s:** 3t windup Skyward Javelin 18b pins entities 2s / terrain 2.5s; `R` again zips with 1-block step-assist for 3.5 armor-piercing impale + 35% refund (20% combat terrain); whiffs floor cooldown at 3s. | None (no Mythic variant). |
| **Blight Scythe** (`blight_scythe`) | Combat, Two-Handed, `scythe` +0.55b | Tip hits (≥2.0b eye-to-hitbox) add +1.5 and apply Blight (max 3). Execute below 25% HP (+4%/stack): 2.5/3.5/4.5/5.5 (7.0 boss cap, 1.5s ICD). | **10s:** 4t windup Reaping Boomerang — 2.5 outbound (9t), 1.0 apex, accelerating 3.5 AP return applying Wither/Blight. Return heals 1.5 + 0.75 per extra target (cap 4.0); catch within 1.6b refunds 25%; `R` at apex recalls early. Cannot swing while in flight. | None (no Mythic variant). |
| **Forgeheart** (`forgeheart`) | Utility, not Two-Handed | Axe fells connected trees up to 32 logs (nearby leaves, 1 durability per extra log); pickaxe auto-smelts iron/copper/gold (Silk Touch respected, Fortune scales output); sneak mines normally; mines 10% slower than dedicated tools. | None (no `R` active). | None. |
| **Zephyr Boots** (`zephyr_boots`) | Utility (worn boots) | Speed I, full fall-damage immunity, double-jump Wind Dash (15s); while worn, vanilla Mace smash bonus is ×0.75. | **12s:** `Shift+R` or `R` Updraft (works while holding a combat relic main-hand); cancels an armed Blackhand Vault for a 50% refund. Shares 1.5s displacement lockout. | None. |
| **Architect's Scepter** (`architects_scepter`) | Builder Tool — exempt from 1C+1U limit | Free **Chapter 1 — Nether Pioneer** reward (ignores the relic grace period), soulbound on death, rebuyable if lost. Right-click builds; middle-click picks block; ghost preview; undo/redo with block-entity NBT refund and material pull from inventory/offhand. | **`R`:** opens the radial build GUI — Plane/Wall/Line/Pillar/Cube/Fill, sizes 1/3/5/7, Place/Replace/Erase; 64-block action cap (512 fill), 8b reach. | None. |

---

## 8. Fast loot-injection test (no structure hunting)

`RelicLootInjector` hooks `LootTableEvents.MODIFY`, so the injector rewrites the
table when the server loads loot tables; `/loot` therefore rolls the **already
modified** table. This avoids having to find a specific modded structure in a
fresh world. `loot.json` is read at boot (`RelicLootConfig.init()`), so restart
the server after editing it — `/relics reload` only reloads relic tuning.

```text
# 1. Make the default table deterministic for the test (chance = 1.0)
#    Edit config/relicbound/loot.json on the server and set:
#      "loot_table": "nova_structures:chests/end_castle/greater_loot",
#      "chance": 1.0, "min": 1, "max": 2
#    then restart the server (loot.json is loaded at boot).

# 2. Roll the table a dozen times; count shards in your inventory
/loot give @s loot nova_structures:chests/end_castle/greater_loot
/loot give @s loot nova_structures:chests/end_castle/greater_loot
/loot give @s loot mes:end_rare
/loot give @s loot repurposed_structures:chests/dungeons/deep

# 3. Restore the shipped chance values, then restart again.
```

Pass: at least one `relicbound:relic_shard` appears for the 100 % table, and
the stack size respects `min`/`max`. Repeat for each section of the 19-table
list (Moog's `mes:*`, `nova_structures:chests/*`, `repurposed_structures:chests/*`)
to confirm the whole set resolves. A table that never yields a shard is a
mismatch to report.

> The 19 shipped loot-table ids and the 16 Structure Hunt structure ids + 11
> biome ids were audited against the installed jars (see the W2D report): all
> ids resolve. In particular Nova Structures ships the misspelled
> `illager_hideout_tresure` (not `treasure`) — keep the `tresure` spelling in
> `RelicLootConfig`, it is correct for this jar.

---

## 9. Structure Hunt specifics

`/relics start structure_hunt` picks one id from
`structureHuntStructureIds`, then falls back to `structureHuntBiomeIds`, only
using ids present in the live registry. Verify:

- The boss bar / broadcast names a structure or biome that exists in your pack.
- `/relics tp` takes you to the event anchor when the event has a location.
- Completing the objective (reaching the structure / biome) ends the event and
  awards the high-stakes loot.

If every configured id is missing, the event aborts instead of spawning at the
origin — that is the signal that a mod is absent or an id is wrong.

---

## 10. Evidence to attach

- `c1.log`, `c2.log` (HeadlessMC + client logs) and the Prism instance logs if
  used.
- Server `logs/latest.log` with `/grim verbose` output.
- `/spark tps` output and the Spark profiler result (URL or file).
- The `/loot` injection transcript (or screenshots) from §8.
- A short note of any ability/check that failed and the exact command/control
  used.

---

## 11. Known limitations / troubleshooting

| Symptom | Meaning | Action |
|---|---|---|
| `mod add modpack` rejects the local `.mrpack` | HeadlessMC local-pack support is not guaranteed | Unpack with Prism (§6), or install the curated minimum + copy the Relicbound jar, and record the reduced-set deviation |
| `Failed to resolve weapon attributes for: …` | A `parent` id is missing/typo'd, or the item id has no file | Compare against Better Combat's presets; our 11 files currently resolve (see W2D report) |
| Waystones hook warning on boot | Waystones optional teleport-event hook unavailable | Keep the jar in `server/mods/`; the right-click/block guard still works |
| `SQLite JDBC driver missing` / `no v2 routes` | Expected with the shipped GrimAC `database.yml` (`database.enabled: false`, `server-name: PESU-MC-S4`) | Live checks/alerts still run; persistent `/grim history` is unavailable — use live `/grim alerts`, `grep -i grim logs/latest.log`, and Ledger |
| Clients kicked for mod mismatch | Client set ≠ `dist` pack | Reimport the exact `.mrpack`; do not hand-add mods |
| macOS: natives / `UnsatisfiedLinkError` | x86 JVM under Rosetta, or `-lwjgl` native mismatch | Use an arm64 JDK 25 and retry without `-lwjgl` |
| macOS: "cannot be opened because the developer cannot be verified" | Gatekeeper quarantine | `xattr -dr com.apple.quarantine <path>` |

> The public S4 launch runs **Mode B** (`online-mode=false` + EasyAuth + whitelist), so
> offline/cracked clients are supported in production. The **Option A** client-mod check
> still applies (`strictWhitelistMode=false` intentionally kept because students may add
> client mods; `requireCoreJarIntegrity=true` with the 5 core mods + pinned JAR hashes,
> always-on `blockedModIds`, plus EasyAuth/whitelist/GrimAC/Ledger); see
> `docs/LAUNCH_CHECKLIST.md` and `server/config/EasyAuth/README.md`.
> For a premium-only test server you can still use `online-mode=true`.
