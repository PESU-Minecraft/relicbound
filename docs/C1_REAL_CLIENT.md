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

> The pack ships a placeholder server address (`play.example.invalid`). For C1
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
c['strictWhitelistMode'] = False            # offline clients have no fixed hash set
pathlib.Path('config/relicbound.json').write_text(json.dumps(c, indent=2))
PY

# 4. Start with enough heap (6-8 GB for the full mod set + world gen)
java -Xms4G -Xmx8G -XX:+UseG1GC -jar fabric-server-launch.jar nogui
```

Keep **GrimAC enabled**. After the first boot run `/grim verbose` and
`/grim alerts` from the console so setbacks/flags are logged.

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
   shipped entry is a placeholder.
5. Launch a second Prism instance from a **copy** of the instance (unique game
   dir) for the two-client checks if you prefer GUI over HeadlessMC.

---

## 7. Test matrix

Op both clients, then drive the run from the server console. Canonical
`/relics give` ids are listed; the internal item id is shown in parentheses when
it differs.

```text
# 7 reworked relics
/relics give c1 arcanite_reaper          # item: stormcaller_axe
/relics give c1 phantom_blade
/relics give c1 blackhand                # item: bloodfang_mace
/relics give c1 soulreaper_bow
/relics give c1 dawnbreaker
/relics give c1 whisperwind
/relics give c1 blight_scythe

# 4 Mythic server-unique variants
/relics give c1 mythic_arcanite_reaper
/relics give c1 mythic_phantom_blade
/relics give c1 mythic_blackhand
/relics give c1 mythic_soulreaper_bow

# Utility / support items (optional but recommended)
/relics give c1 architects_scepter
/relics give c1 zephyr_boots
/relics give c1 forgeheart
/relics give c1 shard                    # 16 Relic Shards
/relic selftest
```

| # | Check | How | Pass |
|---|-------|-----|------|
| 1 | **Arcanite Reaper** (stormcaller_axe) | full-charge swings; 3rd hit; `R` Chain Tempest | arcane wave on 3rd hit; 4-target chain; **no Grim setback** |
| 2 | **Phantom Blade** | `R` Shadow Blink; kill a mob | blink behind target, primed backstab; kill grants invis + blink reset; **no setback / no wall tunnel** |
| 3 | **Blackhand** (bloodfang_mace) | 3-hit Cinder; `R` launch → crater slam | cinder explosion; fall capped at 4.5b; **no setback** |
| 4 | **Soulreaper Bow** | draw + loose; `R` Soul Piercer | arrows Soul Mark + ricochet; beam detonates marks; bow uses the `bow_two_handed_heavy` draw pose |
| 5 | **Dawnbreaker** | hit undead/boss; `R` Sanctuary | +5 vs undead/boss; 4th-hit wave; sanctuary sword plants (18 s CD, Regen I + Strength) |
| 6 | **Whisperwind** | `R` throw javelin, `R` again to zip | 3D javelin at 18b; zip clipped, **no wall tunnel / no setback** |
| 7 | **Blight Scythe** | hit < 25 % HP target; `R` boomerang | execute threshold; spinning boomerang slices both ways + heals |
| 8 | **Mythic variants** | give each of the 4 | gilded 3D model + enhanced base stats; same passives as the base relic |
| 9 | **Better Combat swings** | full-charge swing every weapon | correct two-handed animation per preset (scythe / hammer / claymore / double-axe / katana / spear / bow); **0** `Failed to resolve weapon attributes` in `c1.log`, `c2.log`, server log |
| 10 | **GrimAC** | `/grim verbose`, `/grim alerts`; spam all abilities | **0 setbacks / 0 flags** for movement + teleport bursts |
| 11 | **Waystones lock — event** | start any event (`/relic start blood_moon`), use a waystone/sharestone/portstone/warp plate | action bar `[Relicbound] Waystones are locked during <event>.`; travel blocked |
| 12 | **Waystones lock — combat** | start Bounty Hunt, take PvP damage, try to warp | lock message shows `PvP combat (Ns)`; travel blocked until tag expires |
| 13 | **Traveler's Backpack anti-dupe** | relic in worn backpack → place backpack → put a shulker inside → relog → re-give the same relic | loadout limit (1 combat + 1 utility) enforced; UID/ULID dedupe removes the duplicate; no extra relic appears |
| 14 | **Structure Hunt** | `/relic start structure_hunt` | boss bar names a real installed structure/biome from the config lists; reaching it completes the event |
| 15 | **Loot chest injection** | see §8 (fast path) and open real modded chests | `relicbound:relic_shard` drops at the configured chance/stack range |
| 16 | **TPS** | `/spark tps` during ability spam | **> 19.5** TPS |
| 17 | **Spark profile** | `/spark profiler start`, spam 60 s, `/spark profiler stop` | profile URL/file saved |
| 18 | **Client errors** | grep `c1.log`, `c2.log` | **0** `ERROR` / exception |

### Relic ability controls reference

| Relic | Ability 1 (passive/on-hit) | Ability 2 (`R`) |
|-------|---------------------------|-----------------|
| Arcanite Reaper | 3rd-hit Arcane Crescent Wave | Chain Tempest (4 targets) |
| Phantom Blade | kill → invis + 50 % blink reset | Shadow Blink behind target |
| Blackhand | 3-hit Cinder explosion | launch → Seismic Crater Slam + Fissure |
| Soulreaper Bow | arrows Soul Mark + ricochet | Piercing Soul Beam (detonates Marks) |
| Dawnbreaker | +5 vs undead/bosses, 4th-hit wave | Plant Sanctuary Sword |
| Whisperwind | momentum wind damage | throw Javelin → `R` again to zip |
| Blight Scythe | execute < 25 % HP | spinning Reaping Boomerang |
| Zephyr Boots | Speed I, no fall damage, double-jump dash | Updraft (`Shift+R` or `R`) |

---

## 8. Fast loot-injection test (no structure hunting)

`RelicLootInjector` hooks `LootTableEvents.MODIFY`, so the injector rewrites the
table when the server loads loot tables; `/loot` therefore rolls the **already
modified** table. This avoids having to find a specific modded structure in a
fresh world. `loot.json` is read at boot (`RelicLootConfig.init()`), so restart
the server after editing it — `/relic reload` only reloads relic tuning.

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

`/relic start structure_hunt` picks one id from
`structureHuntStructureIds`, then falls back to `structureHuntBiomeIds`, only
using ids present in the live registry. Verify:

- The boss bar / broadcast names a structure or biome that exists in your pack.
- `/relic tp` takes you to the event anchor when the event has a location.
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
| `SQLite JDBC driver missing` / `no v2 routes` | Expected with the shipped GrimAC `database.yml` | Live checks still run; `/grim history` is unavailable |
| Clients kicked for mod mismatch | Client set ≠ `dist` pack | Reimport the exact `.mrpack`; do not hand-add mods |
| macOS: natives / `UnsatisfiedLinkError` | x86 JVM under Rosetta, or `-lwjgl` native mismatch | Use an arm64 JDK 25 and retry without `-lwjgl` |
| macOS: "cannot be opened because the developer cannot be verified" | Gatekeeper quarantine | `xattr -dr com.apple.quarantine <path>` |

> The public S4 launch runs **Mode B** (`online-mode=false` + EasyAuth + whitelist), so
> offline/cracked clients are supported in production. The strict client-mod allowlist
> still applies; see `docs/LAUNCH_CHECKLIST.md` and `server/config/EasyAuth/README.md`.
> For a premium-only test server you can still use `online-mode=true`.
