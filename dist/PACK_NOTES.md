# PESU MC S4 26.2 — Pack Notes (A3 packaging)

- **Pack:** `dist/PESU-MC-S4-26.2.mrpack`
- **Version ID:** `26.2-s4-1.8.0` (repacked archive; `modrinth.index.json` matches the shipped `.mrpack`)
- **Minecraft:** 26.2, Fabric Loader 0.20.1
- **Contents:** `modrinth.index.json` + `overrides/` (86 indexed files: 77 mods, 4 resource packs, 5 shader packs), plus the Relicbound override JAR.

> **Archive state:** this revision updates `pack/extracted/` and repacks
> `dist/PESU-MC-S4-26.2.mrpack` (`26.2-s4-1.8.0`) with the rebuilt
> `relicbound-1.0.0.jar`. KOTH capture is now a **shared persistent hill
> meter** (default 90 capture-seconds) instead of resetting when the holder
> leaves: allied relay continues progress, contested rings pause it, an empty
> ring holds for `kothDecayGraceSeconds=5` then decays slowly at
> `kothDecayRatePercent=50` (0.5 capture-sec/s) to a 0.0 floor, and any
> uncontested group (including enemies) can finish the shared meter (clear
> tradeoff documented). Rewards are unchanged. Config fields
> `kothDecayGraceSeconds` (clamped 0–60) and `kothDecayRatePercent` (clamped
> 10–100) were added with focused JUnit + GameTest coverage. The revision
> still removes the legacy singular command root so
> `/relics` is the sole Relicbound command root, and retains the verified
> playtest fixes: Better Combat's
> server `movement_speed_while_attacking` is pinned to `1.0` (no swing movement
> freeze/jitter), the Soul Piercer beam uses the widened sweet-spot visuals plus
> exact 3D segment-to-cylinder hit detection (Normal 1.35b / Mythic 1.70b), and
> the Blight Scythe cannot be swung while its boomerang is in flight (client
> swing-lock mixin + server vanilla-cooldown sync and damage gate). The
> previous parkour checkpoint reset Red Bed fix
> (`UseBlockCallback` now intercepts the tagged bed/clock on both client and
> server, cancels `BedItem.useOn` prediction, runs the checkpoint/restart action
> and broadcasts full inventory state so the tool never vanishes from slot 0),
> plus the matching block-use interception for Test Range utility items, remain.
> The prior login compression-inflate fix (non-terminal server PLAY flush coalescing
> only; login/configuration/client traffic keeps vanilla `writeAndFlush`
> semantics), the Architect's Scepter preview hotfix, and the `ModCheckPayload`
> encoder fix remain in place. The earlier 3D cube face winding (`FACE_VERTS`)
> and 16×16 Minecraft block texture mapping (top/side/bottom, animated-strip
> frame 0, biome tints, graceful modded fallback) rendered through a cached
> scanline affine-textured quad rasterizer also remain unchanged. The prior
> wave's Relic Codex, isolated `/relics test` range, compact tooltips, Unicode
> leaderboards and rebalanced combat weapons remain unchanged; all seven combat
> weapons stay **Two-Handed (no offhand)**; tuning is shipped in
> `relicbound/relics.json` and overlaid by `config/relicbound/relics.json`.
> Secret Anvil reskins (cosmetic only) and Inventory Sorting 3.0.1
> (`fabric-permissions-api-v0 0.7.0`) remain untouched, and the Discord event
> webhook ships disabled (`discordEventWebhookEnabled=false`, blank URL). No
> title-screen logo resource pack is bundled.
>
> **GrimAC compatibility rebuild:** GrimAC 2.3.75 now clears `OffsetHandler.advantageGained` and sends a fresh transaction on both exemption grant and restore, proxies every modded item/enchantment to a vanilla-equivalent read-only `ItemStack` before PacketEvents conversion, and grants exemptions before Blackhand vault/slam, falling Mace smash, Phantom Blade blink/snapback, Whisperwind zip transitions, Soulreaper Repulse, Blight Returning Pull, Boss Raid shockwaves, Zephyr dash/updraft and duel/tournament/test-range teleports. GrimAC `Hitboxes` and `Misc` punishments are alert/log-only; `BadPackets` keeps its sustained-only kick. `Reach.block-impossible-hits` is disabled so Better Combat arc/reach swings, knockback displacement and modded hitboxes are still alerted but never silently cancel attack packets (fixing dropped PvP hits and third-hit Blackhand Cinder procs).
>
> **Shape-aware modded block bridge:** PacketEvents/GrimAC now map every modded block state to the closest neutral vanilla collision shape (stairs, slabs, walls, fences, fence gates, panes/bars, doors, trapdoors, hanging signs, small wall props, carpet/snow layers, etc.) instead of using a full-cube approximation for all non-cube blocks. Shapes that overhang below zero or above one block are clipped to the supported proxy extent; dynamic or unrecognized shapes fall back explicitly to full-cube stone. Decisions are warmed on the server thread at startup and cached per modded global state id, and every returned proxy is a marked clone carrying its original modded global id so block updates/replacements keep the marked proxy identity instead of degrading to a vanilla state; shared PacketEvents states are never mutated and clone identity is preserved. Path blocks map exactly to `dirt_path` and lantern shapes use a near-exact `chorus_plant` proxy. Proxies also preserve water/lava fluid semantics, climbable/can-glide-through tags, leaves, bubble columns, custom friction/speed/bounce physics (ice, blue ice, slime, beds and honey donors), and modded `entityInside` slowdown/stuck effects through `GrimInsideBlockOverrideMixin`; offset-aware exact collision templates seed position-dependent shapes such as barrel cactus. On top of the proxy fallback, GrimAC's `CollisionData.getMovementCollisionBox` hooks return exact precomputed modded collision boxes (multi-AABB shapes included; >15-AABB shapes safely wrapped for fixed-15-array callers), and a full audit of all 78,719 modded block states verified exact collision matches for every state (78,719 matched, 0 mismatches, 0 errors; the 6 dynamic states have full-cube-matching proxies). `/relics blocktest` (permission level 3+ / `COMMANDS_ADMIN`) builds an undoable test lane of representative modded shapes in front of the caller; `/relics blocktest report` audits all modded block states and `/relics blocktest undo` restores the previous blocks; the lane refuses to overwrite block entities and auto-restores active lanes on shutdown. `strictWhitelistMode=false` (Option A) and AmbientSounds in the client pack are unchanged.

> **Modded glider, tab-list and HUD fixes:** Better End's `betterend:elytra_armored` and `betterend:elytra_crystalite` now proxy to `minecraft:elytra` before PacketEvents conversion so GrimAC's `canGlide()` accepts them, and Armored Elytra's 0.97x BCLib movement factor is mirrored into Grim's elytra prediction; Hang Glider movement is accepted through Grim's existing exempt-elytra movement branch while the server reports the player as actually gliding, without disabling normal checks on other ticks. The shipped Styled Player List config/styles overlays replace the generated `Styled Player List` tab header with `PESU MC S4` and keep live player-count/TPS placeholders. The relic cooldown/event HUD can be moved or hidden client-side with `/relicbound hud <bottom_right|bottom_left|top_right|top_left|off>` (plus `/relicbound hud offset <x> <y>`), persisted in `config/relicbound-client.json`.

> **Gameplay fixes:** Tournament signup remains an open countdown, so signup participants keep normal survival block placement, breaking, item use and pickups; only live RUNNING/VOTING participants receive match locks. Blackhand Cinder uses the shared 0.85 near-full-charge gate (instead of a stricter 0.95 gate) so a full-charge third hit is never dropped by Better Combat swing timing or one-tick network jitter. The Ice PvP arena's 210 powder-snow trap blocks were replaced with solid snow blocks so fighters spawn and move on solid ground instead of sinking and freezing in pits. Grim's movement prediction now mirrors Biomes O' Plenty flesh and porous-flesh `Block.stepOn` 0.95x horizontal damping via `GrimStepOnOverrideMixin`, preventing prediction setbacks on Nether flesh terrain. Better Combat is now whitelisted to Relicbound weapons only (`betterCombatOnlyRelicWeapons=true`): the 11 Relicbound weapon attribute files keep their custom animations/hitboxes, while vanilla swords, axes, tridents, bows, maces and other modded weapons use normal vanilla attacks, reach and cooldown behavior. Duels and PvP bracket bouts no longer declare timeout winners by remaining health, damage tiebreak or coin flip: duels end by elimination/forfeit and bracket bouts have no 3-minute cap (the bossbar omits the bracket countdown), with `duelMaxDurationSeconds` removed from config. Boss raid HP is restored to the original 250+100/player normal and 450+150/player mythic (temporary 160/50 and 280/80 configs migrate back on load), scaled dynamically to the eligible Survival players within 64 blocks of the boss once per second and capped at 6 players (`bossMaxNearbyScalingPlayers=6`, 850 normal / 1,350 mythic max). Boss Strength was lowered one level for Mythic raids (spawn Strength I instead of II, enrage Strength II instead of III). A `bossMaxHitDamage` cap (default 55 raw post-difficulty damage, before armor; 0 disables) clamps direct hits from the active raid boss via `LokaDamageMixin`, preventing the Graveyard Lich's native 70-damage hunting hit from one-shotting full Prot IV netherite without editing the Graveyard config. Blood Moon no longer grants flat Strength damage to normal mobs (mythic is capped at Strength I) and keeps mobs faster (Speed I normal, Speed II mythic) with no player Resistance buff, and logs reward eligibility/payouts; Blood Moon top-slayer rewards are no longer skipped when an event ends silently (server stop or event replacement), and Creative/Spectator testers are told rewards require Survival.

## Mods replaced

| Mod | Old | New | Modrinth version | Reason |
| --- | --- | --- | --- | --- |
| BadOptimizations | 3.0.1 (`BadOptimizations-3.0.1-26.1-4.jar`) | 3.0.2 (`BadOptimizations-3.0.2-26.1-4.jar`) | `Yvs8Kmgr` (project `g96Z4WVZ`), release | 3.0.2 is a release build listing MC 26.2; 3.0.1 was the prior build. The upstream filename still says `26.1-4` but the version metadata covers 26.1–26.4 and the jar requires `minecraft >=26.1`. |
| Moog's End Structures | 2.1.1 (`universal-1.21`) | 2.2.1 (`MoogsEndStructures-universal-1.21-2.2.1.jar`) | `dhC9IOqq` (project `r4PuRGfV`), release | 2.1.1 only listed 1.21–1.21.11. 2.2.1 explicitly lists 26.2. Requires `moogs_structures >=4.1.0`; the pack already has 4.1.0, so the library was left unchanged. |
| Inventory Sorting | 3.0.3 (`inventorysorter-fabric-3.0.3+mc26.2.jar`) | 3.0.1 (`inventorysorter-fabric-3.0.1+mc26.2.jar`) | `D6W3Lrmj` (project `5ibSyLAz`), release | 3.0.3 JiJ-bundles `fabric-permissions-api-v0 0.7.2`, whose ABI breaks LuckPerms 5.5.85 (`AbstractMethodError` at permission checks). 3.0.1 bundles `0.7.0`, matching LuckPerms, `invrestore`, `ledger` and `spark`. |

New downloads and hashes:

- BadOptimizations 3.0.2
  - URL: https://cdn.modrinth.com/data/g96Z4WVZ/versions/Yvs8Kmgr/BadOptimizations-3.0.2-26.1-4.jar
  - sha1 `074b20e416206e11713fd98ede0e770bf3530146`
  - sha512 `717e0f5c2ff2cad37a796c08e3907e47ffb0ee936570bab5999a8b24e12c44323d00281c6070c0f363ebcdebd71627549fe80cf148e803669c78626409a30dc0`
- Moog's End Structures 2.2.1
  - URL: https://cdn.modrinth.com/data/r4PuRGfV/versions/dhC9IOqq/MoogsEndStructures-universal-1.21-2.2.1.jar
  - sha1 `add5fd8b7d9ddcbf37b3cdc84c818b198843beb7`
  - sha512 `a7c8f9ee1e9bd4abb6a3ac8e74b7b23b23a511b4df6e576d742ca3933f93e2ea1d802f1af71ee3a05cd4b9dbb33f54d8d7b07a005463aab0e7231643810b6ee5`
- Inventory Sorting 3.0.1
  - URL: https://cdn.modrinth.com/data/5ibSyLAz/versions/D6W3Lrmj/inventorysorter-fabric-3.0.1%2Bmc26.2.jar
  - sha1 `0062fecf459de9e8d87ef0d9802727dab1cd3045`
  - sha256 `4781b3c99155f3b4dac5432224d308ab6fa13a081d2d453d2f921cef3a22472d`
  - sha512 `85e355e0f9154d065a21129b8d590e5391fac392267b06175aa493bbc9d3dde24e9d0f21fd76e5b82bc72007f4ad0cf2ca15193ce77f7a75c0c56f41ad3f75c8`
  - size `3798183` bytes
  - nested JiJ: `fabric-permissions-api-v0` **0.7.0** (same `everit-json-schema 1.14.4`, `org_json_json 20231013`, `meza_core 2.0.3` as 3.0.3, so `allowedModIds` is unchanged)

**Mods dropped:** none. Both replacements had stable 26.2 builds.

## Client FPS additions (26.2 Fabric)

All six are client-only (`server_side = unsupported`, except Krypton which is
client-optional/server-optional) and were checked against the already-bundled Sodium
`0.9.2+mc26.2`, Iris `1.11.4+mc26.2`, Cloth Config `26.2.155`, and Fabric API
`0.161.1+26.2`.

| Mod | Jar | Modrinth version | Direct download | SHA-256 |
| --- | --- | --- | --- | --- |
| ImmediatelyFast | `ImmediatelyFast-Fabric-1.16.5+26.2.jar` | `pMWERcSu` (`1.16.5+26.2`, release) | https://cdn.modrinth.com/data/5ZwdcRci/versions/pMWERcSu/ImmediatelyFast-Fabric-1.16.5%2B26.2.jar | `85cd8d19bc97b9f2af339897f84ac26af16ab31baa0602689edcfa19dfc1b3e9` |
| More Culling | `moreculling-fabric-26.2-1.8.2.jar` | `Qc7V2eKG` (`1.8.2`, release) | https://cdn.modrinth.com/data/51shyZVL/versions/Qc7V2eKG/moreculling-fabric-26.2-1.8.2.jar | `eb345dc2ac3785b146e98ac3ef7b3893561ba110c7d7888d52d1bf65d5109d8f` |
| Sodium Extra | `sodium-extra-fabric-0.9.5+mc26.2.jar` | `GJjGKm2A` (`0.9.5+mc26.2`, release) | https://cdn.modrinth.com/data/PtjYWJkn/versions/GJjGKm2A/sodium-extra-fabric-0.9.5%2Bmc26.2.jar | `f1967b4117afff8becc3abc613e9638adb5c376051e09d61e945efb594df810c` |
| Reese's Sodium Options | `reeses-sodium-options-fabric-2.2.6+mc26.2.jar` | `py1X8ZGN` (`2.2.6+mc26.2`, release) | https://cdn.modrinth.com/data/Bh37bMuy/versions/py1X8ZGN/reeses-sodium-options-fabric-2.2.6%2Bmc26.2.jar | `194fd6fcec4d1b04fb9c1b9966c92ed14f1bd6aea9332a023cbcb307e0012fcb` |
| Krypton | `krypton-0.3.1.jar` | `5WeL0Nkz` (`0.3.1`, release) | https://cdn.modrinth.com/data/fQEb0iXm/versions/5WeL0Nkz/krypton-0.3.1.jar | `5ea8901561973d29e51e751469d52d92100f348ab461e1186f67012e93420c48` |
| Ixeris | `Ixeris-4.7.0+26.2-fabric.jar` | `GHFz19oD` (`4.7.0+26.2-fabric`, release) | https://cdn.modrinth.com/data/p8RJPJIC/versions/GHFz19oD/Ixeris-4.7.0%2B26.2-fabric.jar | `eee8bd4134d23576d8f356a2cd11e835cf6dafe7bc486ebaa247e6d60248545f` |

New nested mod IDs introduced by these jars and added to `allowedModIds`:
`conditional-mixin`, `conditional_mixin` (provided by More Culling's nested
`conditional-mixin-fabric-0.6.3`), `mixinsquared` (More Culling), `krypton` +
`com_velocitypowered_velocity-native` (Krypton), and
`me_flashyreese_mods_greenlight-api` (Sodium Extra). More Culling also needs the bundled
Cloth Config (`cloth-config >=16.0.0`, satisfied by `26.2.155`).

### Client candidates skipped

| Candidate | Reason |
| --- | --- |
| Sodium Extra `0.9.6+mc26.2` | `fabric.mod.json` pins `sodium = 0.9.4+mc26.2`; the pack ships Sodium `0.9.2+mc26.2`. `0.9.5+mc26.2` is the newest build that accepts Sodium `0.9.2` and is what we ship. |
| Reese's Sodium Options `2.2.9` | Pins `sodium = 0.9.4+mc26.2`; `2.2.6` is the newest build that pins `sodium = 0.9.2+mc26.2` and is what we ship. |
| Particle Core | Its nested `conditional-mixin` `0.5.1` collides with More Culling's nested `conditional-mixin` `0.6.3` (duplicate mod ID, Fabric refuses to boot), and it also needs Fabric Language Kotlin + Fzzy Config on the client. Skipped rather than dropping More Culling. |
| Sodium upgrade to `0.9.4` | Would satisfy Sodium Extra `0.9.6`, but replacing the reviewed Sodium jar changes an existing allowlist hash outside this change's scope. The 0.9.2-compatible Sodium Extra/Reese's builds avoid that churn. |


## Environment change

- `mods/AmbientSounds_FABRIC_v6.3.6_mc26.2.jar`: `env.client` changed from `required` to **`optional`**. `env.server` remains `unsupported` as-is. **AmbientSounds stays in the base pack (do not remove).**

## Added client overrides

- `overrides/options.txt`
  - Laptop-friendly graphics defaults: fancy graphics, **8 chunks render / 6 simulation**, **60 FPS cap**, VSync off, fancy clouds, all particles, 4× mipmaps, auto GUI scale, 1.0 entity distance.
  - Four resource packs ship with the pack: `Better Lanterns v1.4.0 - 26.2+26.3.zip`, `Fancy_Beds-v4.2.zip`, `FreshAnimations_v1.11.2_26.1+.zip`, and `FA+All_Extensions-v1.10.2.zip`. The default `resourcePacks` list pre-enables **Better Lanterns + Fancy Beds** (bottom → top) and leaves **Fresh Animations / FA+All Extensions disabled** by default for laptop FPS (enable them in Resource Packs if desired; FA Extensions goes above the base Fresh Animations pack).
  - Non-colliding keybind defaults pinned in `options.txt`: Relic ability stays `R` (Iris shader reload moves to `F12`), Quest Book stays `J`, Xaero World Map stays `M` (voice mute moves to `F10`), Xaero waypoint/enlarge stay `B`/`Z`, Traveler's Backpack moves to `F7` inventory / `F9` cycle, Tom's Simple Storage terminal to `F8`, Zoomify stays `C` (Trade Cycling moves to `,`), Inventory Sorter sort/config move to `=` / `;`, OPAC party screen moves to `Home`, and save-toolbar activator moves to `[`.
- `overrides/servers.dat`
  - One entry: name **"PESU MC S4"**, address **`pesumc.top`**.
  - `pesumc.top` ("PESU MC S4") is stamped into both `pack/PESU-MC-S4-26.2.mrpack` and `dist/PESU-MC-S4-26.2.mrpack`; `tools/set-pack-server.py` now syncs both archives automatically. The extracted working copy under `pack/extracted/overrides/servers.dat` is regenerated by the stamper; do not hand-edit it. Never commit Discord tokens, webhooks, or private IPs.
- `overrides/config/waystones-common.toml`
  - Only the client presentation option `[client] disableTextGlow = false` is pinned. Gameplay costs/cooldowns/visibility stay server-side at defaults.
- `overrides/config/bettercombat/client.json5`
  - Pins Better Combat 3.2.2 client defaults, with weapon trails and HUD attack-range hints enabled, swing sound at 100.

## Verification

- **Download + hash check:** `python3 pack/verify_pack.py` → **86/86 passed, 0 failed** against `modrinth.index.json` (all sha1, sha512 and byte sizes match; 0 dead URLs, 0 mismatches; see `pack/verification.json`).
- **Archive check:** `unzip -tq dist/PESU-MC-S4-26.2.mrpack` and `unzip -tq pack/PESU-MC-S4-26.2.mrpack` → **No errors detected**. Both archives are byte-identical.
- **Pack archive:** sha256 `9a7ff4201d6f37bb4bdf0ea684ba743ba3a43154f2c0f7da65bbc70bb6d9fb05`, sha512 `6f80c37e33f1a209b81ef85e286d5e51b10beae22c00fd894bd4972e8731584d788c282842e9101b29fd16a009a0926ed45050998b9a4f598554fa63f2121a5c`, size `2,205,587` bytes. `overrides/servers.dat` starts `0a 00` and contains `pesumc.top` ("PESU MC S4") in both `pack/PESU-MC-S4-26.2.mrpack` and `dist/PESU-MC-S4-26.2.mrpack`; no Chunky/Carpet/playtest-bridge entries and no title-screen logo resource pack.
- **Bundled jar:** `overrides/mods/relicbound-1.0.0.jar` is identical to `build/libs/relicbound-1.0.0.jar` (build, dist, ready-mods, mrpack override and server/mods copies share the same SHA-256):
  - sha1 `e5c1ba373bc72b5fb08acf5e9685b0ab26752b5c`
  - sha256 `bfd3a70a56b4bbcec0acfcec492debf001a986d05ed7b7ec6e5e2d7797a1d56a`
  - sha512 `1469384e789c4392fc7343d736d50f08c38c75e3a1d52c6a79a39509abbf2fa294abfc7ee686164798b23a228dec639517c3730c879d5e02a5e67e476af84ef5`
  - size `2299748` bytes
- **Manifests / whitelist:** `server/mods-manifest.tsv` (97/97 rows match `server/mods/` sizes and SHA-512) and `server/client-allowlist-sha256.tsv` carry the new Relicbound hashes. The recursive JiJ scan still finds max `fabric-permissions-api-v0` **0.7.0** (Inventory Sorting 3.0.1 untouched).
- **Client drop-in zip:** `python3 pack/export_client_mods_zip.py` wrote the git-ignored `dist/PESU-MC-S4-26.2-client-mods.zip` (336,170,277 bytes, sha256 `bc33f783af186afd5852846d5a1bb7b435967d95f32c6cd803655d4337616e57`) with **78** flat `.jar` entries (77 Modrinth client-compatible mods including `AmbientSounds_FABRIC_v6.3.6_mc26.2.jar` (env.client=optional, env.server=unsupported) + Relicbound override); `unzip -tq` passes.
- **Test gates:** `python3 tools/validate_assets.py` → 54 JSON + 33 PNG, **0 errors, 0 warnings**; `./gradlew cleanTest test` → latest full JUnit suite, **502/502 passed, 0 failures, 0 errors, 0 skipped** (including Better Combat config sanity, RelicTooltipAndPolicyTest, expanded ServerConfigSanityTest policy/config guards, Soul Piercer exact 3D beam-cylinder geometry/tuning tests, Blight Scythe swing-lock guard/mixin/contract tests, GrimAC offset-reset/modded-item proxy/movement-exemption tests, `TournamentSignupAccessTest`, `DuelArenaAndVaultTest` powder-snow guard, `KothProgressRulesTest`, and real-pack `ModCheckPayloadCodecTest`); `./gradlew runGameTest` → **all 46 required GameTests passed** (current count; includes actual `tickKoth` shared-meter/relay/contested/decay/win coverage, tournament signup survival placement assertions, and the near-charge Blackhand third-hit Cinder regression); 0 Relicbound mixin apply errors/warnings.
- **CI:** `.github/workflows/build.yml` pins every action to a commit SHA, the Gradle wrapper pins `distributionSha256Sum`, and CI runs `./gradlew build`, `python3 tools/validate_assets.py`, and `python3 pack/verify_pack.py --ci` (checks `build/libs` vs `dist` JAR and all 78 `allowedJarHashes` vs `server/client-allowlist-sha256.tsv`). The `release-gate` job extracts the tracked `.mrpack`, exports the client mods zip, runs the full `pack/verify_pack.py`, and reruns tests with the real ZIP present so no ZIP-dependent checks are skipped.
- **ModCheck:** the pack ships the Option A handshake (`strictWhitelistMode=false` + `requireCoreJarIntegrity=true` + `requiredCoreModIds` + expanded `blockedModIds` + `[ModCheck] AUDIT` logging). `strictWhitelistMode=false` is intentionally kept because students may add client mods; core JAR integrity, `blockedModIds`, EasyAuth, whitelist, GrimAC and Ledger remain enforced. `allowedModIds` (159) and `allowedJarHashes` (78, 1-to-1 with the client allowlist) remain for the optional exact-pack `strictWhitelistMode=true` toggle. `ModCheckPayload` now bounds `jarOwners` at 4,096 chars (Fabric API's raw owner list is 1,084 chars, Fabric Language Kotlin's is 596), compacts redundant `fabric-*-vN` owners when `fabric-api` is present, and clamps client-side construction safely; `discordEventWebhookEnabled=false` and `discordEventWebhookUrl=""` in `server/config/relicbound.json`.
- **Polish pass:** added first-join onboarding cards, `/relics leaderboard` and guide UX, Mythic holder-change webhook hooks (inactive by default), Boss Raid 50%/25% telegraph phases + live boss damage/MVP tracking, and flat-web secret bow-reskin geometry with decoupled arrow pullback (validated by `tools/validate_assets.py`).
- Machine-readable results: `dist/pack-verification.json`. The raw per-file result set is also in `pack/verification.json`.

> **Final-sync note:** Final-sync pass complete: the archive, bundled-jar and client drop-in zip hashes/sizes above were re-synced after the last build/repack/export, and the verification gates (JUnit 502/502, GameTests 46/46, `pack/verify_pack.py --ci` 8/8 offline checks, `validate_assets.py` 0 errors/warnings) passed.

## Remaining manual steps

1. **Server address:** both `pack/PESU-MC-S4-26.2.mrpack` and `dist/PESU-MC-S4-26.2.mrpack` are stamped with `pesumc.top` ("PESU MC S4"); re-run `python3 tools/set-pack-server.py "PESU MC S4" "pesumc.top"` only if the address changes (it syncs both archives automatically).
2. **Future code changes:** copy `build/libs/relicbound-1.0.0.jar` to `overrides/mods/relicbound-1.0.0.jar`, refresh the hashes in `dist/pack-verification.json`, `server/mods-manifest.tsv`, `server/client-allowlist-sha256.tsv` and `server/config/relicbound.json`, then rezip.
3. **Resource-pack/order and shader check in-game:** options pre-enable two of the four resource packs above (Fresh Animations and FA+All Extensions stay disabled by default); shaders are installed but none is selected so the first launch is safe on low-end GPUs.
