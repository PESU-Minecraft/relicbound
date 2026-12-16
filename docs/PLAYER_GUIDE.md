# PESU MC S4 — Player Guide (Relicbound)

Welcome to **PESU MC S4** — a Minecraft **26.2 / Fabric** survival season with hourly events,
telegraphed Boss Raids, duels, parkour, tournaments, a Quest Book and ten custom Relics.

This guide is the short version. In game, run **`/relics guide`** to open the visual **Relic
Codex** with every relic's icon, Base / Mythic toggle, exact numbers, rules and leaderboard.
**`/relics info <relic_id>`** (for example **`/relics info phantom_blade`**) opens the Codex
focused on that relic. Use **`/relics leaderboard`** to see boss MVPs, parkour records and
tournament wins. Want to try every weapon safely? Run **`/relics test`** for your own isolated test
island. `/relics` is the canonical command; the older **`/relic`** command remains as an alias.

---

## 1. Join in 3 minutes

- Install **Java 25** and the exact **`PESU-MC-S4-26.2.mrpack`** from the organizers. Do **not**
  add, remove or update mods.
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
  First join:  /register <password> <password>     (6+ characters)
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
relics cannot be stored in Ender Chests (including nested shulkers/bundles).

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
| **Architect's Scepter** (Tool) | Free **Chapter 1 completion** reward, rebuyable if lost, **exempt from the 1C+1U limit**, soulbound on death. **`R`** opens the build GUI (Plane/Wall/Line/Pillar/Cube/Fill, sizes 1–7, Place/Replace/Erase), with ghost preview, undo/redo and material pull from inventory/offhand. |

- **Personal vs Mythic:** base relics are personal (everyone can earn one); **MYTHIC** variants
  are **1-of-1 server-unique** and drop from Mythic Bosses or the Grand Tournament. Relics have a
  **72-hour** season-start grace period, and Mythic relics return to the pool after **10 days** of
  owner inactivity.
- **Anvil Easter eggs:** Anvil-renaming a relic hides secret cosmetic Easter eggs — experiment
  if you find an anvil. The real names and mechanics stay in **`/relics info <relic_id>`**.
- **Shards & Tokens:** earn Relic Shards from Lootr/modded structure chests and events, and Relic
  Tokens from boss/event/tournament rewards. `/relics` shows the codex; `/relics craft <relic>`
  spends **10 Shards**; `/relics choose <relic>` spends a Token; `/relics craft totem` makes a
  Boss Summon Totem for **8 Shards**.
- **Quest Book:** press **`J`** or `/quests` for the Guide, Chapter, Eyes, Boss, End and rotating
  Daily quests (3-day and 7-day streak rewards). Locked End-eye hints can be revealed for **1
  Relic Shard** with the **Hint** button or `/quests unlockhint <eye_id>`.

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

```text
/relics guide                Visual Relic Codex (canonical; /relic guide is an alias)
/relics info <relic_id>      Open the Codex focused on one relic (e.g. phantom_blade)
/relics leaderboard          Boss MVPs, parkour records, tournament wins
/relics test                 Enter your isolated weapon test island
/relics test give <relic> [mythic]  Equip a test copy (no ownership claimed)
/relics test leave           Restore your survival inventory and position
/relics status               Active event + timer
/relics submit               Turn in Scavenger Rush items / claim Structure Hunt
/relics                      Relic codex, Mythic holders, your Shards/Tokens
/quests                      Quest Book (also J)
/quests eyes                 End-eye checklist: found / hinted / locked
/quests unlockhint <eye_id>  Reveal one locked eye hint for 1 Relic Shard
/duel                        Safe practice duels menu
```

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

- **Practice duels:** **`/duel`** opens the menu; `/duel <player> [kit]` challenges someone
  (first to 2 round wins); `/duel spectate [player]` or `/spec [player]` watches; `/queue` joins
  open queues. Use `/party` or **`Home`** (OPAC party screen) for parties; party AoE is ally-safe.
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
  Race and Building Challenge. Inventories are snapshotted and restored after every match.

---

## 5. Boss Raids, phases and world events

Hourly events include Blood Moon, Blackout, Supply Drop, Scavenger Rush, Structure Hunt, King of
the Hill, Bounty Hunt, Meteor Shower and **Boss Raids** (Mythic variants included). Grab a
**Boss Summon Totem** from `/relics craft totem` (**8 Shards**) and right-click in the Overworld
when no event is running to start a raid on demand.

**Telegraphed Boss Raid phases:**

1. **Phase 1 — 50% HP (Shockwave + Minions):** the boss announces *"⚠ Mythic Boss gathers
   destructive energy — move back!"* with a wither/beacon sound. A **40-tick (2.0s) expanding
   warning ring** pulses out to **6.0 blocks**. When it lands, a **jumpable 6.0b shockwave**
   (±2.0y envelope, 5.0 damage + knockback, blocked by solid walls) hits anyone still on the
   ground inside the ring, and **3 thematic minions** spawn nearby. Jump over the wave or leave
   the ring.
2. **Phase 2 — 25% HP (Enrage):** the boss announces *"🔥 Mythic Boss is ENRAGED!"*, gains
   Strength/Speed and pulses red energy every **8 ticks**. Every **12 seconds (240t)** it marks a
   **4.5-block ground hazard blast** with a **20-tick warning ring** first — step out before it
   detonates.

Bosses are tracked for **MVP**: the top damage dealer is announced and credited, the killer and
assisters (≥10% max HP) earn Shards/Diamonds/quest credit, and boss kills/MVPs feed
**`/relics leaderboard`**. Mythic bosses have a 5-minute warning boss bar; skip it as staff only.

---

## 6. Fair play and troubleshooting

- Use the exact pack; no added/removed/updated mods, cheats, macros, X-Ray, Freecam or exploits.
- PvP only in duels, tournaments or staff-announced zones; no griefing, spawn trapping or
  harassment. Mode B uses whitelist + EasyAuth `/register`/`/login` (run `/logout` on shared PCs).
- `Mod not in server whitelist` / `Modified or unapproved mod JAR` → delete the instance and
  reimport the official `.mrpack` (or rebuild the Lunar mods folder from the client zip).
- Stuck on login → disable VPN, reconnect and `/login` promptly. Kicked for movement? Reconnect
  and tell staff if you were not cheating; campus Wi-Fi jitter can flag.

### Day-1 quick fixes

| Symptom | Fix |
| --- | --- |
| Quest Book does not open with `J` | Press `J` or run `/quests`; check **Controls → Open Quest Book** if another mod grabbed the key, and reimport the official pack if the client mods are modified. |
| Relic ability does nothing | Hold the relic in your main hand (two-handed weapons need an empty offhand), use a **full-charge swing (≥85%)**, check cooldown/HUD, keep within **1 Combat + 1 Utility** and run `/relics info <relic_id>`. |
| Lost the Architect's Scepter | It is **soulbound on death** and returns automatically after respawn; if you dropped or traded it, rebuy it with 10 Shards or a Token. |
| Crash, stutter or low FPS | Select **Java 25**, give the instance **6–8 GB RAM**, keep the laptop defaults (8 render / 6 simulation / 60 FPS), disable Fresh Animations/shaders, and do not add core mods. |
| Xaero map shows no radar or cave map | Expected: **Fair-Play mode** hides global radar/cave maps. Party and mutual-ally markers appear only through OPAC location sharing; press `M` for the World Map. |

Staff runbook: [`docs/LAUNCH_CHECKLIST.md`](LAUNCH_CHECKLIST.md) · Technical details:
[`docs/SERVER_OPS.md`](SERVER_OPS.md) · [`README.md`](../README.md).
