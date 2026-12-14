# PESU MC S4 — Player Guide (Relicbound)

Welcome to **PESU MC S4** — a Minecraft **26.2 / Fabric** survival season with hourly
world events, boss raids, ten custom Relics, a Quest Book, duels, parties and tournaments.

This guide is for students. You do **not** need a premium Minecraft account: the server
runs **Mode B** (cracked / SKLauncher allowed) with a username whitelist and
`/register` + `/login` passwords. You **do** need the exact modpack — do not add or remove
mods.

---

## 1. What you need

- A computer that can run Minecraft 26.2 with mods (8 GB RAM recommended; 6 GB minimum).
- **Java 25** (the launcher can install it for you; if asked, choose Java 25 / Temurin 25).
- The S4 modpack file: **`PESU-MC-S4-26.2.mrpack`** from the organizers.
- Your **whitelisted Minecraft username** (the exact name you will join with).
- A microphone/headset if you want to use Simple Voice Chat (optional).

> The `.mrpack` is distributed privately by the organizers. Do not download a random
> “PESU MC” pack from the internet, and do not share the file outside the cohort.

---

## 2. Install the pack (choose one launcher)

### Option A — SKLauncher (most students)

1. Install **SKLauncher** and sign in with your **offline/cracked username** (the same name
   that was whitelisted).
2. Open **Modpacks** → **Import** (or **Add modpack**) and select
   `PESU-MC-S4-26.2.mrpack`.
3. Let SKLauncher download the pack. When asked for a Java version, choose **Java 25**.
4. Launch the imported **PESU MC S4** profile. Do not launch “Vanilla 26.2”.

### Option B — Prism Launcher

1. Install **Prism Launcher** and add your offline account
   (**Accounts → Add → Offline**, exact whitelisted name).
2. **Add Instance → Import** → select `PESU-MC-S4-26.2.mrpack`.
3. In the instance settings, set **Java → Java 25** and give it **6–8 GB RAM**.
4. Launch the instance. Do not add extra mods.

### Option C — Modrinth App

1. Install the **Modrinth App** and create an offline profile with your whitelisted name.
2. **Create profile → Import from file** → select `PESU-MC-S4-26.2.mrpack`.
3. Set the profile to **Java 25** and **6–8 GB RAM**.
4. Launch the profile.

### First launch checklist

- [ ] The instance says **Minecraft 26.2** and **Fabric**.
- [ ] You did **not** add, remove, or update any mod.
- [ ] The server list already has **PESU MC S4** (the organizers may update the address
      after you import; reimport the latest `.mrpack` if the address is stale).
- [ ] Java is 25 (`java -version` if you launch manually).

If the launcher offers to update a mod or “fix” the pack, **decline**. The server checks
your exact mod IDs and JAR hashes.

### Lunar Client / manual Fabric installs

Lunar Client's Fabric profile does not import `.mrpack` files directly. Install the
required client mods from **`dist/PESU-MC-S4-26.2-client-mods.zip`** (shipped beside the
`.mrpack`) into your Lunar Fabric `mods/` folder, or import the `.mrpack` into Prism and
copy its `mods/` folder. Organizers build that zip with
`python3 pack/export_client_mods_zip.py`; it contains all 78 client JARs (77 Modrinth
mods + Relicbound) flat at the zip root, each verified by SHA-512. Do not mix in your own
`bettercombat`, `xaerominimap`, `xaeroworldmap`, `openpartiesandclaims` or `relicbound`
JARs: those core mods are SHA-256-pinned by the server. Extra non-core client-side mods
are accepted under the default Option A check and reported to staff via
`[ModCheck] AUDIT`; exact-pack events may enable `strictWhitelistMode`, so keep the
official pack clean unless staff approve an addition.

---

## 3. Join and authenticate (cracked / SKLauncher)

1. Launch the **PESU MC S4** profile and join the server from the multiplayer list (or
   **Direct Connect** to the address the organizers posted).
2. The first time, you will be frozen and asked to register. In chat, type:

   ```text
   /register <password> <password>
   ```

   Use the **same password twice**. Minimum length is **6 characters**. Pick something
   only you know; staff will never ask for your password.

3. On later joins, type:

   ```text
   /login <password>
   ```

4. Your login lasts **24 hours** (or until the server restarts/crashes). After that,
   `/login` again.

Other account commands:

```text
/logout                                  Log out on this server (shared PC)
/account                                 Show your account status
/account changePassword <old> <new>      Change your password
```

Common auth problems:

| Message | Fix |
| --- | --- |
| `You are not registered` | Run `/register <password> <password>` first. |
| `Already registered` | Run `/login <password>`, not `/register`. |
| `Wrong password` | Try again; after 5 wrong tries you are kicked for 60 seconds. |
| `Login timed out` | Reconnect and `/login` promptly. Campus Wi-Fi may be slow; wait for the prompt. |
| `You are not whitelisted` | Ask staff to add your exact username. |

**Never** share your password, and never run a “login” command sent by another player.
Staff will not ask for it.

---

## 4. Anti-cheat and fair-play rules

The server uses a strict client-mod check plus **GrimAC** server-side anticheat.

- **Do not add, remove, or update mods.** The pack is curated. Extra mods (X-Ray, Freecam,
  Meteor, Baritone, Wurst, etc.) are blocked and can get you kicked.
- **Do not use cheat clients, macros, autoclickers, or exploit bugs.** Report bugs instead.
- **Do not edit the pack’s `servers.dat` by hand.** Reimport the latest `.mrpack` if the
  address changed.
- PvP is allowed in duels/tournaments and where staff announce it. Griefing, spawn
  trapping, and stealing outside the rules are not allowed.
- Campus/hostel Wi-Fi can cause lag, rubber-banding, or a rare anticheat flag. If you are
  kicked for “sustained movement violations” and you were not cheating, reconnect and tell
  staff; they can review the logs.
- Do not impersonate staff or other players. Usernames are case-insensitive for identity.
- Be kind. Harassment, slurs, and doxxing are not tolerated.

If the server says **“Mod not in server whitelist”** or **“Modified or unapproved mod
JAR”**, delete the instance and reimport the exact `.mrpack`. Do not try to “fix” it by
adding the missing mod yourself.

---

## 5. Relics, loadout and the Quest Book

### The 1C + 1U rule

You may carry **one Combat Relic** and **one Utility Relic** at a time:

- **Combat (C):** Arcanite Reaper, Phantom Blade, Blackhand, Soulreaper Bow, Dawnbreaker,
  Whisperwind, Blight Scythe.
- **Utility (U):** Forgeheart, Zephyr Boots.
- **Architect’s Scepter** is a building tool and **does not count** as a Utility slot.

The loadout counter also looks inside worn/placed **Traveler’s Backpacks**, so you cannot
hide a second combat/utility relic there. Relics cannot be stored in Ender Chests
(including nested shulker boxes/bundles). Duplicate relic IDs are removed.

### Final 7-weapon ecosystem (all Two-Handed — no offhand)

All seven reworked combat weapons are **Two-Handed (no offhand)**. Melee passives
need a full-charge swing and each weapon has an 8-tick per-attacker gate. Press `R`
for Ability 2; R is main-hand only except the Soulreaper Bow, which also fires from
the offhand when your main hand is not another reworked combat relic.

| Relic | Core loop |
| --- | --- |
| Arcanite Reaper | Melee hits bank Storm Charge 0→3+ (cap 5, Mythic 6). A 120° Arcing Cleave at 3+ charges hits out to 4.0b (4.5b at full Mythic 6), with a 2.2–4.0b outer sweetspot (+4.4, refunds a charge, marks Conductive). `R` channels a 4-tick 10b Chain Tempest (no Slowness); Mythic can recast a 40-tick Afterstorm at 50% damage. |
| Phantom Blade | Pitch-immune 2D rear hits deal Ambush +3 and apply Sever; rear hits build Focus (3 stacks → +3.5 Focused Strike). `R` casts a 5-tick Blink behind your target (3-tick materialise lock) and marks a 4s Snapback return point. Targets turning ≥135° downgrade you to a 3b flank; hostile Sunspires ward Blink (+2s penalty). Kills/duel eliminations trigger Flicker Speed I and a 25% refund floored at 3s. |
| Blackhand | Three Cinder hits per attacker light a 7-tick fuse (Mythic 2 hits, 9-tick fuse); 2+ Brands give +10% Maim risk. `R` launches Molten Vault → landing Seismic Slam (4.5b, 1.8b vertical envelope, 9-tick recovery) and a fireless fissure. A facing shield halves slam damage and blocks its push/fire; low ceilings bonk and refund 100%. |
| Soulreaper Bow | Snap draws (<0.85) apply 0 Marks; full/Perfect draws apply 1/2 Soul Marks (1.5s Glowing, Wither) and cross-archer shots trigger 50% detonations. `R` is an 8-tick Soul Piercer windup: 28b (34b Mythic), 0.55× per wall (max 2), stopped by obsidian, 60% blocked by a facing shield. Interrupting the windup refunds 50%. Close-range hits trigger Soul Repulse (12s cooldown). |
| Dawnbreaker | Every 3rd hit fires Radiant Brand (bonus damage + burst) and heals the lowest injured ally for 4.0; Solar Smite burns Undead/Bosses. `R` plants an 8s, 4.5b Sunspire (10t windup + 20t arm) with ramping Sunburn 1→3, ally +2 damage/+1 armor, zero Blindness. Enemies Desecrate in 3 hits to shatter it (+4s Broken Oath); owner right-click recalls for a 35% refund and exit Speed I. |
| Whisperwind | Inside 1.2b is a 0-bonus dead zone. Sustained horizontal speed builds Momentum 0→3 (falling and Zephyr bursts ignored); 3 stacks power Counter-Thrust. `R` winds up 6 ticks to throw Gae Bolg: entity pin 1.5s or terrain pin 2.5s, then `R` to zip with a 1-block step-assist. Entity impales refund 35%; whiffs floor at 3s, pure escapes (>8b) keep 12s; cobwebs/snares and ≥4.0 damage interrupt the zip. |
| Blight Scythe | Tip hits at ≥2.2b add +1.5 and a Blight stack (max 3), raising Harvest Execute from 25% to 37% HP with an 8.0 boss cap. `R` throws a boomerang: outbound hits deal damage only, return hits heal 1.5 + 0.75 per extra target (capped 4.0). Catching while advancing (>0.08) queues a 35% refund after 7 ticks; hostile damage during recovery cancels it. |

### Personal relics vs Mythic 1-of-1 relics

- Base relics are **personal**: every player can earn their own copy.
- **Mythic** variants are **server-unique (1 of 1)** and drop from Mythic Bosses or the
  Grand Tournament. If someone else holds one, you cannot get a second.
- The **Architect’s Scepter** is the free **Competitor** quest reward. It is soulbound on
  death and rebuyable with Shards/Tokens if you lose or trade it.

### Shards and Tokens

- **Relic Shards** drop from modded structure chests and events. Spend them with
  `/relics craft <relic>` or `/relics craft totem`.
- **Relic Tokens** come from boss/event rewards. Choose a relic with
  `/relics choose <relic>`.
- `/relics` shows the codex, who holds Mythic relics, and your Shard/Token counts.

### Quest Book

- Press **`J`** or run `/quests`.
- Tabs: **Guide**, **Ch 1**, **Ch 2**, **Eyes**, **Boss**, **End**, **Daily**.
- The **Daily** tab has three rotating quests; claim them for Diamonds/Shards. Consecutive
  days build 3-day and 7-day streak rewards.
- **Eyes** tracks the 16 End Remastered eyes. `FOUND` / `HINT` / `LOCKED`; a hint costs
  **1 Relic Shard** (`/quests unlockhint <eye_id>`).
- The **Guide** tab explains controls, personal vs Mythic relics, Boss Summon Totems, and
  tournaments.

### Controls

- **`R`** — use the held relic’s Ability 2 (Tempest, Blink/Snapback, Vault, Soul Piercer,
  Sunspire/Recall, Gae Bolg throw/zip, Boomerang). The Soulreaper Bow also works from the
  offhand when your main hand is not another reworked combat relic.
- **`Shift + R`** — Zephyr Boots Updraft even while a Combat Relic is in your main hand;
  Updraft cancels an armed Blackhand Vault for a 50% cooldown refund. Movement bursts
  share a 1.5s displacement lockout.
- **Full-charge swings** — melee relic passives only fire at **≥85% attack charge**; spam
  clicking will not stack them. Better Combat animations/reach are part of the pack.
- **Architect’s Scepter** — `R` opens the build GUI; use the radial shape wheel, undo/redo,
  and material pull from your inventory/offhand.
- **`'`** (apostrophe) — open the OPAC main menu; **`G`** — open the party screen
  (allies, invites, party settings).
- **`M`** — open Xaero's World Map; drag to select chunks to claim (where allowed).
- **`C`** (Zoomify default) — hold to zoom. Rebind it in **Options → Controls** if it
  conflicts with another key.
- **Mouse wheel / middle-click** in inventories — Inventory Sorting (sort, transfer,
  and mouse-tweaks shortcuts).
- **Mouse button 4** (Ping Wheel default; rebind if your mouse lacks it) — open the ping
  wheel to mark a location/entity for your party.

### Maps, claims and Fair-Play

The server runs **Xaero's Minimap** and **World Map** in **Fair-Play** mode. Fair-Play
hides the global player radar and cave maps so nobody can track enemies through walls or
underground. It does **not** hide your party:

- Party members and **mutual allies** still appear on the minimap/world map because OPAC
  shares their positions with you (default-on for a fresh world).
- Create/join a party with `/party`, or press **`G`** for the party screen (or **`'`** for
  the OPAC main menu). Use OPAC's player config to toggle
  **Share Position With Party** / **Share Position With Mutual Allies** if you prefer to
  stay private.
- Claim chunks by dragging on the Xaero World Map, or open the **`'`** OPAC menu for the
  claim controls. Claims protect builds from other players; server claims and party claims
  are drawn on the map.
- If party markers disappear, check that both players are online, in the same party, and
  have location sharing enabled — Fair-Play itself does not remove them.

### Quality-of-life mods

- **Mouse Tweaks** — drag/scroll item stacks faster in inventories.
- **Inventory Sorting** — sort buttons and quick-stack shortcuts in chests/inventories.
- **Zoomify** — smooth zoom key (with YACL config).
- **Better Advancements** — resizable, searchable advancement screen.
- **Chat Heads** — player faces next to chat messages.
- **Ping Wheel** — quick location/entity pings for your party.
- **Tom's Simple Storage** — craftable storage terminals/chests for sorting large bases.
- **Farmer's Delight** — new crops, cooking and knife-based harvesting.
- **Universal Shops** — server-side shop blocks (staff place them at spawn/markets).
- **Trade Cycling** — reroll villager trades without breaking and replacing the workstation.
- **Macaw's Furniture** — decorative furniture set.
- **Friends & Foes** — extra vanilla-style mobs (copper golem, glare, iceologer, etc.).

### Bosses and events

- Hourly events: Blood Moon, Blackout, Supply Drop, Scavenger Rush, Structure Hunt, King of
  the Hill, Bounty Hunt, Meteor Shower, Boss Raids.
- `/relic status` shows the active event and timer.
- `/relic submit` turns in Scavenger items or claims a Structure Hunt while inside the
  target.
- **Boss Summon Totem:** `/relics craft totem`, then right-click in the Overworld when no
  event is active. Boss damage is tracked; top damage and assists get bonus rewards.
- **Mythic bosses** have a warning phase and a purple boss bar. Do not solo unless you are
  prepared.

---

## 6. Duels, queues, kits, parties, spectating, tournaments

All of these are open to normal players; you do not need OP.

### Duels

```text
/duel                         Open the duel menu
/duel <player>                Challenge a player
/duel <player> <kit>          Challenge with a specific kit
/duel spectate [player]       Spectate a duel
/spec [player]                Short alias for spectating
```

Duels are first-to-two round wins. Wagers/escrow are handled by the server; do not trade
items to “bet” manually. Containers are locked during a duel.

### Queue

```text
/queue                        Open the queue menu
/queue join                   Open the queue menu
/queue join <name>            Join a named queue
/queue leave                  Leave your queue
```

Only the party leader can queue a party. If your party leader leaves the queue, the party
leaves with them.

### Kit editor

```text
/kit list                     List editable kit ids
/kit edit <kit>               Start editing a kit
/kit save                     Save your edits
/kit cancel                   Exit without saving (inventory restored)
/kit exit                     Alias for /kit cancel
/kit reset [kit]              Reset a kit to its default (also exits the editor)
```

`/kit reset` with no argument resets the kit you are currently editing. You
cannot edit kits during a tournament. Restricted kits may require the
`relicbound.duel` permission (granted to the `default` LuckPerms group on this
server); ask staff if a kit says you do not have permission. `/kit edit`
teleports you into an isolated void chamber in `relicbound:parkour`; item
drops, consumables, relic abilities and advancement/recipe/stat progress stay
locked there until `/kit save`, `/kit cancel`, or `/kit reset`. Kit editing does
not grant extra items: `/kit save` only accepts a rearrangement of the kit's
original contents, and `/kit cancel` restores your real inventory and game mode.

### Parties

```text
/party                        List your party
/party invite <player>        Invite a player
/party accept [player]        Accept an invite
/party leave                  Leave the party
/party kick <player>          Leader: kick a member
/party list                   List members
/party ff                     Leader: toggle friendly fire
/party transfer <player>      Leader: transfer leadership
/party disband                Leader: disband
/party toggle                 Toggle invites on/off
```

Party members are safe from your relic AoE abilities. Use `/party ff` only for deliberate
practice; tournaments/duels have their own rules.

### Tournaments

```text
/tourney join                 Join the active opt-in tournament
/tourney leave                Leave it
/tourney vote <player> <1-5>  Vote in a Build Challenge
```

Staff start/stop tournaments with `/relic start tourney_pvp` (or `tourney_bracket`,
`tourney_ffa`, `tourney_parkour`, `tourney_build`) and `/relic stop`. There is no
`/tourney start` player command. The parkour event runs full **Parkour Line**
and **Tryzz's Parkour Spiral** courses in the preloaded, mob-free
`relicbound:parkour` void dimension with a **10:00** race timer; staff can
preview one with `/relic parkour line|spiral`. Tournament inventories are
snapshotted before a match and restored afterwards, including after a server
crash.

---

## 7. Simple Voice Chat

The pack already includes **Simple Voice Chat**; you do not install anything extra.

1. Join the server and wait until you are authenticated.
2. Open **Options → Controls → Key Binds** and search for **Voice Chat**. The default
   keys are usually:
   - **`V`** — open the Voice Chat menu/settings.
   - **`M`** — mute/unmute your microphone.
   - **`G`** — group menu (if enabled).
   (If your keyboard layout differs, rebind them.)
3. In the Voice Chat menu, choose your **microphone** and **speaker/headset**, then use
   **Test Speaker** / the microphone meter.
4. Choose **Push-to-Talk** or **Voice Activation**. Push-to-talk is kinder to campus Wi-Fi
   and background noise.
5. If you cannot hear or speak:
   - Check the launcher/server address is current.
   - Allow Java through your OS firewall (UDP).
   - The server uses **UDP 24454** for voice; campus networks sometimes block UDP. Try a
     phone hotspot or ask staff.
   - Do not install a second voice mod or change the pack; reimport the `.mrpack` if the
     voice mod is missing.

Voice chat is optional. You can play the whole season without a microphone.

---

## 8. Troubleshooting

| Symptom | Fix |
| --- | --- |
| `Mod not in server whitelist: <id>` | You added/changed a mod. Delete the instance and reimport the exact `.mrpack`. |
| `Modified or unapproved mod JAR detected` | Same: reimport the pack; do not hand-edit JARs. |
| `Missing official PESU MC S4 client modpack` | The `relicbound` mod did not load. Reimport the pack; do not remove it. |
| Game crashes on launch | Check Java **25**, allocate 6–8 GB RAM, and remove any extra mods. |
| `Unsupported class file major version` | Wrong Java. Install Java 25 and select it in the launcher. |
| Cannot connect | Server may be restarting; check the address and your whitelist. Try Direct Connect. |
| Stuck on “Logging in…” | Campus Wi-Fi/VPN issue. Disable VPN, reconnect, and `/login` promptly. |
| Kicked for movement/anticheat | If you were not cheating, reconnect and tell staff; campus lag can flag. |
| Voice chat not connecting | Allow UDP, try another network; the pack is already correct. |
| Relic ability does nothing | Check cooldown, full-charge swing, and the 1C+1U loadout; `R` is Ability 2. |
| Lost the Architect’s Scepter | It is soulbound on death; if you dropped/traded it, rebuy with Shards/Tokens. |
| Quest progress missing | Progress is per-player in the world save; tell staff if it persists after a restart. |

If nothing works, send staff: your **exact username**, the **error text/screenshot**, your
**launcher**, and whether you changed any mods. Do not send your password.

---

## 9. Rules summary (short version)

1. Use the exact pack; no added/removed/updated mods.
2. No cheats, exploits, macros, or X-Ray/Freecam.
3. Whitelist + `/register` + `/login`; never share your password.
4. 1 Combat + 1 Utility relic; Scepter is exempt; no Ender Chest relic storage.
5. PvP only in duels/tournaments/announced zones; no griefing or harassment.
6. Respect staff and other players. Have fun.

See [`docs/LAUNCH_CHECKLIST.md`](LAUNCH_CHECKLIST.md) for the staff-side launch runbook and
[`docs/SERVER_OPS.md`](SERVER_OPS.md) for the technical server details.
