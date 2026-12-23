# PESU MC S4 — Player Guide (Relicbound)

Welcome to **PESU MC S4** — a Minecraft **26.2 / Fabric** survival season with hourly events,
telegraphed Boss Raids, duels, parkour, tournaments, a Quest Book and ten custom Relics.

This guide is the short version. In game, run **`/relics guide`** to open the visual **Relic
Codex** with every relic's icon, Base / Mythic toggle, exact numbers, rules and leaderboard.
**`/relics info <relic_id>`** (for example **`/relics info phantom_blade`**) opens the Codex
focused on that relic. Use **`/relics leaderboard`** to see boss MVPs, parkour records and
tournament wins. Want to try every weapon safely? Run **`/relics test`** for your own isolated test
island. `/relics` is the sole Relicbound command root.

---

## 1. Join in 3 minutes

- Install **Java 25** and the exact **`PESU-MC-S4-26.2.mrpack`** from the organizers. Keep the
  core mods (`relicbound`, `bettercombat`, `xaerominimap`, `xaeroworldmap`,
  `openpartiesandclaims`) exact — do **not** add, remove or update them. The server runs
  **Option A**: extra non-core client mods are audit-logged rather than auto-kicked, while
  cheats/blocked mods and core-JAR tampering are rejected.
- **SKLauncher:** sign in with your exact whitelisted username → Modpacks → Import the `.mrpack`
  → select Java 25 → launch. **Prism / Modrinth App:** add an offline account with your
  whitelisted name, import the `.mrpack`, set Java 25 and 6–8 GB RAM.
- **Laptop-friendly defaults:** the pack starts at **8-chunk render distance**, **6-chunk
  simulation distance**, a **60 FPS cap**, Fresh Animations disabled, and no shader selected.
  Raise these in Video Settings if your PC can handle it; keep them low on integrated graphics.
- **Lunar Client / manual Fabric:** copy the flat client-mod JARs from
  `dist/PESU-MC-S4-26.2-client-mods.zip` into your Lunar Fabric `mods/` folder. Do not mix in
  your own core mods (`bettercombat`, `xaerominimap`, `xaeroworldmap`, `openpartiesandclaims`,
  `relicbound`).
- Join the server, then authenticate (Mode B allows cracked/SKLauncher accounts):

  ```text
  First join:  /register <password> <password>     (8+ characters)
  Later join:  /login <password>
  Shared PC:   /logout
  ```

- **Shared/lab PCs: always run `/logout` when you finish.** Never leave your account logged in
  on a campus or lab machine. `session-timeout=0` disables persistent auto-login sessions, so
  run `/login` each join, and five wrong passwords trigger a 120-second lockout.
- Never share your password. Staff will never ask for it.

---

## 2. Relics — the 5-second kits

You may carry **1 Combat Relic** and **1 Utility Relic**. The **Architect's Scepter** is a tool
and does **not** count toward either slot. The loadout counter checks worn Traveler's Backpacks;
duplicate relic instance UIDs are confiscated across online inventories and worn/placed Backpack
contents, and relics cannot be stored in Ender Chests (including nested shulkers/bundles).

### Seven combat weapons (all Two-Handed — no offhand)

Melee passives need a **full-charge swing (≥85%)** and have an **8-tick per-attacker gate**, so
spam-clicking does not stack them. Press **`R`** for Ability 2.

| Relic | 5-second kit |
| --- | --- |
| **Arcanite Reaper** | Melee hits bank Storm Charge (0–3; Mythic 0–4), resetting after 10s out of combat. At full charge, a 120° Arcing Cleave adds +3.0 (+3.5 Mythic) in the same swing. **`R`**: 2t 10b Chain Tempest — 3.0 + 1.5 per charge, 3 targets (Mythic 4), 60% chain falloff, no Slow or lock; a whiff refunds the cooldown. Mythic can recast a 3s Afterstorm for 50% damage. |
| **Phantom Blade** | Rear hits or hits within 1.5s after Blink add +3.5 (+4.0 Mythic) Shadow Strike in the same swing. **`R`**: 4t Shadow Blink to a 9b target or 6.5b forward (Mythic 10.0b / 7.5b), landing 1.3b behind with a 4s Snapback marker. Kills grant 2.5s Speed I and a 40% Blink refund (Mythic 3.5s / 60%, 2.5s floor). Mythic adds a 6t Judgement Slash (2.5b, 4.0 AP) and a 3s Cut Scar (1.0 AP) on Snapback. |
| **Blackhand** | 3 full-charge hits (3 Mythic) light a Cinder brand; a 6t fuse blasts for 4.0 (4.5 Mythic) inside 2.8b (3.2b). **`R`**: Molten Vault (5t telegraph, 8b leap preview, 3.0b headroom) → 4.5b/5.0b Seismic Slam for 4.0/5.0 with a 1.8b vertical envelope, plus a 7b fireless Fissure. A facing shield halves slam damage and cancels its push/fire; low ceilings refund Vault, and Zephyr Updraft cancels it for 50%. Mythic adds a Slag Pool and ring Fissure. |
| **Soulreaper Bow** | Full-draw arrows apply 1 Soul Mark (6s; Mythic 8s, 1.5s Glow, 2s Wither). A second mark detonates for 2.5 AP (3.5 Mythic) and bounces to a nearby enemy for 1.25 (1.75); cross-archer detonations deal 50%. **`R`**: 6t Soul Piercer beam — 14s/12s cooldown, 28b (34b Mythic), 5.0 (6.0) plus 2.0 (2.5) per mark, 0.55× per wall (max 2 walls), obsidian stops it, shields block 60%, and wallbangs splash 2.5 (3.0). Close hits trigger Soul Repulse (12s). Mythic adds Licht Regen (3 piercing arrows). |
| **Dawnbreaker** | Every 3rd hit fires Radiant Brand: +2.5 in the swing plus a 2.5 burst, healing the lowest injured ally for 4.0 (self 1.5 if solo). Smite adds +4.0 against undead/bosses. **`R`**: 6t windup plants an 8s, 4.5b Sunspire (18s cooldown) that cleanses allies on entry (Wither/Poison/Blindness/Darkness/fire), grants allies +2 damage/+1 armor (+1 bearer armor), and hits enemies with 1.5s Slowness II + Glowing and ramping Sunburn 1/2/3 each second. Right-click the Sunspire to recall for a 35% refund and 60t Speed I; 3 enemy hits in 60t shatter it and add a 4s Broken Oath cooldown. |
| **Whisperwind** | Tailwind builds 0–3 Momentum stacks: +0.6 damage and +3% speed per stack (speed capped at +9%). **`R`** (10s): 3t windup throws the Skyward Javelin (18b) — pins entities 2.0s or terrain 2.5s (shield block falls back to terrain); press **`R`** again to zip to it with a 1-block step-assist. Entity impales deal 3.5 armor-piercing damage and refund 35%; combat terrain refunds 20%; whiffs floor the cooldown at 3s. Taking ≥4.0 damage or cobwebs/Slowness II interrupts the zip. Better Combat reach +0.55b; no 3rd-hit teleport and no melee dead zone. |
| **Blight Scythe** | Tip hits (≥2.0b eye-to-hitbox) add +1.5 and apply Blight (max 3). Execute triggers under 25% HP (+4% per stack) for 2.5 / 3.5 / 4.5 / 5.5 by stack (7.0 boss cap, 1.5s ICD). **`R`** (10s): 4t-windup Reaping Boomerang — 9t outbound (2.5), 5t apex (1.0), then an accelerating 3.5 AP return that applies Wither/Blight; return hits heal 1.5 + 0.75 per extra target (cap 4.0). Catching it within 1.6b refunds a flat 25%; pressing R at apex recalls early. |

### Three utility / tool relics

| Relic | Kit |
| --- | --- |
| **Forgeheart** (Utility) | Axe fells connected trees (up to 32 logs); pickaxe auto-smelts iron/copper/gold (Silk Touch respected, Fortune scales output). Hold sneak to mine normally; counts as your Utility slot and mines 10% slower. |
| **Zephyr Boots** (Utility) | Speed I, no fall damage, double-jump Wind Dash, and **`Shift + R`** (or `R`) Updraft. Updraft cancels an armed Blackhand Vault for a 50% refund. While worn, vanilla Mace smash bonus is reduced to **75%** (0.75×). |
| **Architect's Scepter** (Tool) | Free **Chapter 1 — Nether Pioneer** reward (always available; ignores the relic grace period), rebuyable for 10 Shards or a Token if lost or dropped, **exempt from the 1C+1U limit**, soulbound on death (not re-granted if deliberately dropped or traded). **`R`** opens the build GUI (Plane/Wall/Line/Pillar/Cube/Fill, sizes 1–7, Place/Replace/Erase), with ghost preview, undo/redo, material pull from inventory/offhand, and middle-click block pick. **Plane on a side face** latches onto that edge and extends a floating horizontal surface outward; top/bottom faces place a centered horizontal square. Server-side reach (8b), 64-block action / 512-block fill caps, blacklist, loaded-chunk and plot-ownership checks apply. |

- **Shared combat rules:** all seven combat relics are **Two-Handed (no offhand)**; melee passives
  need a full-charge swing (≥85%) with an 8-tick per-attacker gate, and `R` abilities are main-hand
  only except the Soulreaper Bow, which may cast `R` from the offhand when the main hand is not
  another reworked combat relic. A shared **1.5s displacement lockout** covers Zephyr dash/Updraft,
  Blink/Snapback, Javelin zip and Molten Vault; Updraft cancels an armed Vault for a 50% refund.
- **Ally-safe, line-of-sight checked:** relic AoE abilities never damage party members, trusted
  players, or the wielder and do not pass through solid walls (Soul Piercer attenuates per wall as
  described above).
- **Full vanilla enchantability:** every relic weapon (including Mythic variants, Blackhand and
  Forgeheart) is enchantable with standard vanilla enchants (Sharpness, Smite, Fire Aspect,
  Looting, Knockback, Sweeping Edge, Power, Punch, Infinity, Fortune, Silk Touch, Mending,
  Unbreaking). Relic items are excluded from **Curse of Vanishing**. The old negative
  max-health/armor/movement-speed curses were removed; PvP balance comes from tuned attack speed
  and ability numbers instead.
- **Personal vs Mythic:** base relics are personal (everyone can earn one); **MYTHIC** variants
  are **1-of-1 server-unique** and drop from Mythic Bosses or the Grand Tournament. Relics have a
  **72-hour** season-start grace period that gates both `/relics craft` and `/relics choose`;
  Relic Tokens earned early can be saved and redeemed once relics unlock. The **Architect's
  Scepter** is always available via **Chapter 1 — Nether Pioneer** (quest reward; does not wait
  for the grace period). **Mythic 10-day reclaim rule:** carry your Mythic or open its chest at
  least once every **10 days**; the server sends a login reminder starting **Day 7** before an
  inactive Mythic returns to the Mythic pool.
- **Anvil Easter eggs:** Anvil-renaming a relic hides secret cosmetic Easter eggs — experiment
  if you find an anvil. The real names and mechanics stay in **`/relics info <relic_id>`**.
- **Shards & Tokens:** earn Relic Shards from Lootr/modded structure chests and events, and Relic
  Tokens from boss/event/tournament rewards. `/relics` shows the codex; `/relics craft <relic>`
  spends **10 Shards**; `/relics choose <relic>` spends a Token; `/relics craft totem` makes a
  Boss Summon Totem for **8 Shards**. Both `/relics craft` and `/relics choose` wait for the
  **72-hour** grace period to end; save early Tokens and redeem them once relics unlock.
### Quest Book (`/quests` or `J`)

- Seven tabs: **Guide**, **Ch 1**, **Ch 2**, **Eyes**, **Boss**, **End**, and **Daily**. The Guide
  tab explains controls, personal vs 1-of-1 Mythic relics, the Boss Summon Totem and assists, and
  tournaments/KOTH/Bounty/Meteor events.
- **Rotating 21-quest daily pool** (6 combat, 6 mining/gathering, 9 survival/adventure/exploration).
  Each day deterministically picks 3 fresh dailies, one from each category; pack-content dailies
  are filtered out when their mod is not installed.
- **Pack-content objectives:** Dungeon Delver (enter a Dungeons & Taverns, Repurposed Structures
  or Moog's End structure), End Wanderer (Better End biome), All-Seeing (all 16 End Remastered
  eyes), plus daily Ruin Delver, Off the Map (Better End / Better Nether / Biomes O' Plenty biome)
  and Lootr Run (3 unique Lootr containers).
- **Daily streaks:** claim a daily on consecutive days for the 3-Day (**4 Diamonds + 2 Shards**)
  and 7-Day (**10 Diamonds + 5 Shards + 1 Golden Apple**) milestones. A broken streak resets the
  milestone cycle.
- **Eyes tab:** the 4 Eye milestones followed by all 16 End Remastered eyes with live
  FOUND / HINT / LOCKED status. Locked hints show a **Hint (1S)** button (or
  `/quests unlockhint <eye_id>`) that spends **1 Relic Shard** to reveal the location;
  `/quests eyes` lists every missing eye with its status.
- Scroll with the mouse wheel or Up/Down buttons when a tab has more than four rows; objectives
  auto-track and rewards are click-to-claim.

---

## 3. Controls and everyday commands

| Input | Action |
| --- | --- |
| **`R`** | Use the held relic's Ability 2 (see kits above); with the Scepter it opens the build menu. |
| **`Shift + R`** | Zephyr Boots Updraft even while a Combat Relic is in your main hand. |
| **`J`** | Open the Quest Book (`/quests`). |
| **`M`** | Open Xaero's World Map; drag to claim chunks where allowed. |
| **`B`** / **`Z`** | Xaero's Minimap: add waypoint / enlarge map. |
| **`V`** / **`F10`** | Open Simple Voice Chat menu / mute microphone. |
| **`Home`** / **`'`** | OPAC party screen (remapped) / OPAC main menu. |
| **`C`** | Hold to zoom (Zoomify); trade cycling is remapped to **`,`**. |
| **`F7`** / **`F9`** | Traveler's Backpack inventory / cycle tool. |
| **`F8`** | Tom's Simple Storage terminal. |
| **`=`** / **`;`** | Inventory Sorter sort / config. |
| **`F12`** | Reload Iris shaders. |
| **`[`** | Save toolbar activator (remapped). |

The relic cooldown and active-event HUD panel defaults to the bottom-right corner.
Move it with `/relicbound hud <bottom_right|bottom_left|top_right|top_left|off>`
(for example `/relicbound hud top_right`), and fine-tune its position with
`/relicbound hud offset <x> <y>`. The choice is saved in `config/relicbound-client.json`.

```text
/relics guide                Visual Relic Codex
/relics info <relic_id>      Open the Codex focused on one relic (e.g. phantom_blade)
/relics leaderboard          Boss MVPs, parkour records, tournament wins
/relics test                 Enter your isolated weapon test island
/relics test give <relic> [mythic]  Equip a test copy (no ownership claimed)
/relics test leave           Restore your survival inventory and position
/relics status               Active event + timer
/relics submit               Turn in Scavenger Rush items / claim Structure Hunt
/relics                      Relic codex, Mythic holders, your Shards/Tokens
/relics blocktest [report|undo]  Admin: place/restore modded shape test lane; audit proxy shapes
/quests                      Quest Book (also J)
/quests eyes                 End-eye checklist: found / hinted / locked
/quests unlockhint <eye_id>  Reveal one locked eye hint for 1 Relic Shard
/duel                        Safe practice duels menu
```

> **Structure Hunt tip:** use an **Explorer's Compass** to track structures or a
> **Nature's Compass** to track biomes, then follow it to the announced target.

### Your Mods & Tools

| Mod | What it does / how to use it |
| --- | --- |
| **Tom's Simple Storage** | Build a terminal + inventory connector/cables to search and store items in one network; open the terminal with **`F8`** (remapped from `B` to avoid conflicts). |
| **REI (Roughly Enough Items)** | Press `E` in your inventory to browse recipes/uses and search items; use the recipe tree for crafting chains. |
| **Waystones** | Craft and place a Waystone (or use world Waystones in villages) to teleport between discovered stones. Costs/cooldowns are server-managed. |
| **Jade** | Look at a block or mob to see a small tooltip with its name, mod source, health/inventory and progress. |
| **Inventory Sorter** | Press **`=`** in storage screens to sort slots; **`;`** opens its config (both remapped from `P`). |
| **Mouse Tweaks** | Drag, scroll and shift-drag items across inventory slots much faster; no setup needed. |
| **Simple Voice Chat** | Press **`V`** to open its menu and join proximity/group voice. Uses **UDP 24454**, which **may be blocked on campus Wi-Fi** — if voice never connects, use text chat or a hotspot (it is optional). |

The pack also adds **Zoomify** (`C`; trade cycling moved to `,`), **Better Advancements**,
**Chat Heads**, **Ping Wheel**, **Traveler's Backpack** (`F7` inventory / `F9` cycle tool),
**Farmer's Delight**, **Universal Shops** (server-side shop blocks), **Trade Cycling**,
**Macaw's Furniture**, and **Friends & Foes**. Client defaults are laptop-friendly (8-chunk
render, 6-chunk simulation, 60 FPS cap, Fresh Animations and FA+All Extensions shipped but
disabled by default, no shader selected) with non-colliding keybinds. These are modded content/QoL
only; none grants an information advantage beyond the approved Fair-Play map/claims setup.

### Weapon test range (`/relics test`)

Run **`/relics test`** to enter a private, isolated island in `relicbound:parkour` with three
200 HP training dummies (unarmored, Protection IV netherite, and a wallbang target), a safe
build pad and all relic test copies. Your survival inventory, location, XP, health and effects
are snapshotted and restored when you run **`/relics test leave`** (or the Leave Test Range
hotbar item); test items are stamped and can never be dropped, picked up, stored or carried back
to survival.
Use the **Relic Selector** hotbar item (or run `/relics test` again) to pick Base or Mythic
relics, toggle enchants, reset dummies and cooldowns. The island floor and exterior are
protected while the Architect's Scepter and building inside the island work normally.
Advancements, recipes, stats, quests and PvP/Parkour/Tournament commands are paused while you
are in the test range — run **`/relics test leave`** first.

Xaero's maps run in **Fair-Play** mode (no global radar/cave maps); party and mutual-ally
markers still show through OPAC location sharing.

---

## 4. Duels, parties, parkour and tournaments

- **Practice duels:** **`/duel`** opens the menu; `/duel <player> [kit]` challenges someone and
  defaults to **1 round** (Bo1). Sumo is always **Best-of-3**, and you can toggle **Bo3** in the
  `/duel` GUI for other kits. Duels end by elimination or forfeit/disconnect — there is no
  health-percentage timeout winner. `/duel spectate [player]` or `/spec [player]` watches; `/queue`
  joins open queues. Use `/party` or **`Home`** (OPAC party screen) for parties; party AoE is
  ally-safe.
- **Kit editor:** `/kit list`, `/kit edit <kit>`, `/kit save`, `/kit cancel` (or `/kit reset`),
  `/kit reset [kit]`. Editing happens in an isolated void chamber; `/kit save` only rearranges
  the kit's original items.
- **Parkour — `Line` & `Spiral`:** full **Parkour Line** and **Tryzz's Parkour Spiral** courses
  live in the mob-free `relicbound:parkour` void dimension with a **10:00** race timer.
  Checkpoints save your progress, void/water/lava/magma/red-concrete falls reset you to the last
  checkpoint, green/yellow/light-blue pads give jumps/speed, and elytra/gliders are disabled.
  Staff can preview with `/relics parkour line|spiral`. Fastest times show on
  **`/relics leaderboard`**.
- **Tournaments:** opt in with `/tourney join`, leave with `/tourney leave`, vote in a Build
  Challenge with `/tourney vote <player> <1-5>`. Modes include PvP Arena, PvP Bracket, Parkour
  Race and Building Challenge. PvP bracket bouts have no clock and finish by elimination or
  forfeit (never a higher-health timeout winner). PvP arenas use themed **Fire**, **Ice**,
  **Plains**, or **Water** maps pasted for the match and cleared afterwards. Build Challenge uses one protected
  26×27×26 plot per player; explosions are suppressed and you cannot edit another player's plot.
  Inventories, XP, effects, and position are snapshotted to disk before each match (surviving a
  server crash) and restored after the match.
- **Shared sky arena:** the arena zone around `(1600, 230, -1600)` is reserved with OPAC admin
  claims, and the Architect's Scepter blocks stray building there.

---

## 5. Boss Raids, phases and world events

Hourly events include Blood Moon, Blackout, Supply Drop, Scavenger Rush, Structure Hunt, King of
the Hill, Bounty Hunt, Meteor Shower and **Boss Raids** (Mythic variants included). Events show
server-wide boss bars, titles, countdowns, and atmospheric Blood Moon / Blackout screen vignettes.
Event rewards are paid only to **Survival** players (Creative/Spectator are for testing only).
Blood Moon monsters gain **Speed I** (mythic: **Strength I + Speed II**) and drop 2x loot; the top
slayer earns a Relic Shard. Players get no damage-reduction buff during the event. Boss HP scales
with the eligible Survival players within 64 blocks, capped at **6** (850 normal / 1,350 mythic max),
updating while the fight is active. Direct raid-boss hits are capped at 55 raw damage (~6.3 hearts
through full Prot IV netherite on Hard) so a single hit cannot one-shot a geared player.
Grab a **Boss Summon Totem** from `/relics craft totem` (**8 Shards**) and right-click in the
Overworld when no event is running to start a raid on demand.

**Structure Hunt** targets a real installed modded structure or biome (Moog's End Structures,
Dungeons & Taverns, Repurposed Structures, Better End, Better Nether, Biomes O' Plenty). Reach it
and run `/relics submit` while standing inside to win **1 Relic Token + 2 Shards + 8 Diamonds**;
missing mods are skipped at selection (no hard dependency).

**Boss roster:** The Graveyard (`lich`, `nightmare`, `corrupted_vindicator`, `revenant`,
`reaper`) plus **Mutant Monsters** (`mutant_zombie`, `mutant_skeleton`, `mutant_creeper`,
`mutant_enderman`). The Lich and Mutant Enderman headline the Mythic pool; the other mutants join
normal raids. Modded bosses are sunlight-immune, scaled by Relicbound, and share the single
purple Mythic boss bar. Boss raids can also drop uncollected **End Remastered** eyes: **5%** per
Normal Boss Raid and **50%** per Mythic Boss Raid. Eye hints are locked by default; unlock one for
**1 Relic Shard** via the **Hint** button in the Quest Book or `/quests unlockhint <eye_id>`.

**Telegraphed Boss Raid phases:**

1. **Phase 1 — 50% HP (Shockwave + Minions):** the boss announces *"⚠ Mythic Boss gathers
   destructive energy — move back!"* with a wither/beacon sound. A **40-tick (2.0s) expanding
   warning ring** pulses out to **6.0 blocks**. When it lands, a **jumpable 6.0b shockwave**
   (±2.0y envelope, 5.0 damage + knockback, blocked by solid walls) hits anyone still on the
   ground inside the ring, and **3 thematic minions** spawn nearby. Jump over the wave or leave
   the ring.
2. **Phase 2 — 25% HP (Enrage):** the boss announces *"🔥 Mythic Boss is ENRAGED!"*, gains
   Strength II + Speed II and pulses red energy every **8 ticks**. Every **12 seconds (240t)** it marks a
   **4.5-block ground hazard blast** with a **20-tick warning ring** first — step out before it
   detonates.

**Boss Raid rewards:** the **#1 damage contributor (MVP)** claims the primary loot and the
**1-of-1 Mythic roll**; the **killing blow** earns a separate bonus + kill credit, so there is
no kill-stealing — keep dealing damage and helping. Assisters (≥10% max HP) also earn
rewards/quest credit, and boss kills/MVPs feed **`/relics leaderboard`**. Mythic bosses have a
5-minute warning boss bar; skip it as staff only.

**King of the Hill (KOTH):** stand in the hill ring to capture it (default **90s**). Capture
progress is a **shared hill meter** in capture-seconds, not tied to one player: it does not
reset when the current holder dies, disconnects, or walks off. Ring sharing works with **OPAC
parties**, **OPAC mutual allies**, **`/party`** groups, and **vanilla scoreboard teams** — a
ring held by any of these groups counts as uncontested. If the holder leaves but an ally
remains, the **leader/display relays** to a ring player and the meter continues from where it
was. Because the meter belongs to the hill, a different non-allied player or group that takes
the hill alone also continues from the current value and can finish the remaining progress
(tradeoff: progress is not wiped for the previous owner).

- **Contested ring** (2+ players present and not all pairwise allied): progress **pauses** —
  no gain and no decay — and the boss bar turns red with `CONTESTED!` plus current
  progress/time.
- **Empty ring:** progress holds unchanged for a **5-second grace period**
  (`kothDecayGraceSeconds`, configurable 0–60s), then decays slowly at **50% of capture
  speed** (`kothDecayRatePercent`, default **0.5 capture-seconds lost per second**,
  configurable 10–100%) down to a floor of **0.0**. It never snaps straight to 0; at 0.0 the
  holder resets to neutral. The boss bar shows `DECAYING` / `Unclaimed` with remaining time
  and current progress.
- **Rewards (unchanged):** first to fill the meter while uncontested wins **1 Relic Token +
  2 Relic Shards + 8 Diamonds**; other ring players get **1 Relic Shard + 4 Diamonds**, with
  the normal quest/attendance shard rules.

**World border:** the initial border is **20,000 blocks across** (`worldborder set 20000`,
±10,000 blocks from spawn). Staff pre-generate the central launch hub (roughly a
2,500–3,500-block radius around spawn) before opening, so terrain farther out inside the
full ±10,000 border generates on demand. All duel sky-arena slots fit comfortably inside
this border.

---

## 6. Fair play and troubleshooting

- Use the official pack and keep the core mods exact; no cheats, macros, X-Ray, Freecam or exploits. Extra non-core client mods are audit-logged under Option A.
- PvP only in duels, tournaments or staff-announced zones; no griefing, spawn trapping or
  harassment. Mode B uses whitelist + EasyAuth `/register`/`/login` (run `/logout` on shared PCs).
- `Missing required mod`, `Modified core JAR`, or a blocked-mod kick → delete the instance and
  reimport the official `.mrpack` (or rebuild the Lunar mods folder from the client zip). Extra
  non-core mods may show a `[ModCheck] AUDIT` notice in staff chat; the exact pack is recommended
  for support.
- Stuck on login → disable VPN, reconnect and `/login` promptly. Kicked for movement? Reconnect
  and tell staff if you were not cheating; campus Wi-Fi jitter can flag.

### Day-1 quick fixes

| Symptom | Fix |
| --- | --- |
| Quest Book does not open with `J` | Press `J` or run `/quests`; check **Controls → Open Quest Book** if another mod grabbed the key, and reimport the official pack if the client mods are modified. |
| Relic ability does nothing | Hold the relic in your main hand (two-handed weapons need an empty offhand), use a **full-charge swing (≥85%)**, check cooldown/HUD, keep within **1 Combat + 1 Utility** and run `/relics info <relic_id>`. |
| Lost the Architect's Scepter | It is **soulbound on death** and returns automatically after respawn; if you dropped or traded it, rebuy it with 10 Shards or a Token, or complete Chapter 1 — Nether Pioneer. |
| Crash, stutter or low FPS | Select **Java 25**, give the instance **6–8 GB RAM**, keep the laptop defaults (8 render / 6 simulation / 60 FPS), disable Fresh Animations/shaders, and do not add core mods. |
| Xaero map shows no radar or cave map | Expected: **Fair-Play mode** hides global radar/cave maps. Party and mutual-ally markers appear only through OPAC location sharing; press `M` for the World Map. |

Staff runbook: [`docs/LAUNCH_CHECKLIST.md`](LAUNCH_CHECKLIST.md) · Technical details:
[`docs/SERVER_OPS.md`](SERVER_OPS.md) · Developer guide:
[`docs/DEVELOPMENT.md`](DEVELOPMENT.md) · [`README.md`](../README.md).
