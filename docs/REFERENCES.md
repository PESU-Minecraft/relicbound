# Relicbound — Reference Notes

These are public mods with mechanics close to the Relicbound relic/builder
design. They are references for ideas and UX, not code dependencies.

## Builder / Architect's Scepter

| Mod | Link | Ideas worth borrowing | Status in Relicbound |
|---|---|---|---|
| Building Wands (nicguzzo) | https://modrinth.com/mod/building-wands | Shape modes (row/column, fill, area, grid, line, circle), copy/paste, tiered block limits (16/32/64/256), blocks pulled from shulkers first, optional XP cost, in-world preview | Adopted shape × size × mode, fill, 64-block cap, offhand/inventory sourcing, particle preview. Copy/paste, circles, shulkers and XP cost are post-V1. |
| Construction Wand (Theta-Dev) | https://modrinth.com/mod/construction-wand | Up to 1024 blocks, cores (construction / angel / destruction), undo with green outline and full refund, offhand blocks, replaceable-block toggle, tile-entity blacklist, direction/matching options | Adopted undo/redo with refund + block-entity NBT, replace/erase modes, offhand material, block blacklist, 8-block reach, and a client ghost/wireframe outline. Cores are post-V1. |
| Architectural Building Wand (in2bubble) | https://modrinth.com/mod/architectural-building-wand | Drag-and-drop rectangles/cylinders/triangles, planning mode with ghost blocks, eraser limited to wand-placed blocks, builder flight | Adopted fill corners, erase mode, and ghost preview. Wand-only eraser and flight totem are post-V1. |
| Effortless Building (Requios) | https://modrinth.com/mod/effortless-building | Hold ALT for a radial build-mode menu, line/wall/floor/cube/circle shapes, Ctrl+Z / Ctrl+Y undo-redo, granular replace options (air only / blocks+air / blocks only / filter by offhand), server-side bulk placement, configurable reach and max blocks | Closest UX reference. Adopted radial-style shape selection in the real client GUI, server-side bulk placement, undo/redo, and replace/erase. The four replace filters and keybind-only ALT menu are follow-ups. |
| Mech Trowel (Asger) | https://modrinth.com/mod/mech-trowel | Random block palettes / shuffle, building-wand functionality | Palette placement is a good post-V1 builder feature. |
| HoloBuilder (Asashiin) | https://modrinth.com/mod/holobuilder-schematic-loader | Schematic holograms, move/rotate, material list | Blueprints/holograms are explicitly post-V1. |

## Relics / unique items

| Mod | Link | Ideas worth borrowing | Status in Relicbound |
|---|---|---|---|
| Relics (SSKirillSS) | https://modrinth.com/mod/relics-mod | Dozens of relics with distinct mechanics, random stats, upgrades, progressive active abilities | Adopted distinct relic identities, active abilities and cooldown HUD. Random stats/mastery are optional for the short season. |
| Lost Relics (MoriyaShiine) | https://modrinth.com/mod/lost-relics | Unique artifacts found in structures, rarity chase | Adopted boss/event drops and choice tokens. Structure loot tables are a later addition. |
| Relics — RPG Series (ZsoltMolnarrr) | https://modrinth.com/mod/relics-rpg | Trinket-style utility relics, build-defining passives | Adopted the 1 weapon + 1 utility loadout split. Dedicated trinket slots are post-V1. |
| Dream Relics (BmtUltra) | https://modrinth.com/mod/dream-relics | Accessory-style unique items | Reference for the utility slot and future accessory relics. |

## Weapon models

| Pack | Link | Ideas worth borrowing | Status in Relicbound |
|---|---|---|---|
| Zerotekz's Blades of War 2 | https://modrinth.com/resourcepack/zerotekzs-blades-of-war-2 | High-detail 26.2 3D Blockbench weapons, bows, and tools with custom display transforms | **Imported.** Arcanite Reaper, Phantom Blade, Soulreaper Bow, Dawnbreaker, Whisperwind, Blight Scythe, and Forgeheart use recolored geometries/textures from this pack (private-server use). |
| Fantasy 3D Weapons CIT | https://modrinth.com/resourcepack/fantasy-3d-weapons-cit | 3D weapon silhouettes for vanilla items | Reference for readability and silhouette. Not imported. |
| Mine Cells - 3D Weapons Pack | https://modrinth.com/resourcepack/mine-cells-3d-weapons-pack | Chunky, stylized 3D weapon models | Reference for stylized geometry. Not imported. |
| Simply Swords | https://modrinth.com/mod/simply-swords | Weapon archetypes (spears, glaives, greataxes) and Better Combat integration | Archetype reference for Dawnbreaker, Whisperwind, and Blight Scythe. Better Combat is already in the pack; no dependency added. |

All relic weapons use 3D Blockbench item models (not flat sprites), including
dedicated pull models for the Mythic Soulreaper Bow. The importer lives at
`tools/import_weapon_models.py`. It copies models and textures into the
`relicbound` namespace, recolors Phantom Blade (purple), Soulreaper Bow (violet),
Blight Scythe (green), and Forgeheart (ember gem), and rewrites texture
namespaces to `relicbound` so the pack is self-contained and does not require
the resource pack to be installed by clients.

## Custom weapon sounds

Ten synthesized cues ship in `assets/relicbound/sounds/weapon/`:
`phantom_blink`, `whisperwind_throw`, `whisperwind_zip`, `scythe_boomerang`,
`reaper_wave`, `reaper_chain`, `blackhand_vault`, `blackhand_slam`,
`soul_piercer`, and `dawnbreaker_sanctuary`. The Soul Piercer beam and Phantom
Shadow Blink cues are styled after Bleach's **Cero** and **Sonido** respectively.
Server and client both resolve them from the mod; no external sound pack is
required.

## Arena maps

| Source | Link | What was used | Status in Relicbound |
|---|---|---|---|
| PVP Arena (BizCub) | https://modrinth.com/mod/pvp-arena | Seven themed arena structures (fire, honey, ice, plains, poison, sculk, water) | **Imported (MIT).** Fire, Ice, Plains, and Water arena NBTs are bundled under `data/relicbound/structure/pvp_arena/` and placed for the PvP tournament. See `THIRD_PARTY_NOTICES.md`. |
| Build Battle Arena (Coderlotl_) | https://modrinth.com/datapack/build-battle-16-player | 16-player build plots + lobby structure | **Imported (CC-BY-NC-4.0).** One 26×27×26 plot is cropped from `bb_arenas.nbt` and used for the Build Challenge. The full 104×27×104 arena was too heavy to paste per match. |
| Mutant Monsters (shcott21, Chumbanotz, Fuzs, tdstress) | https://modrinth.com/mod/mutant-monsters | Fabric 26.2.2 3D mutant boss mobs | **Bundled (AGPL-3.0-or-later).** Added as a runtime boss mod; `mutant_zombie`, `mutant_skeleton`, `mutant_creeper`, and `mutant_enderman` are in the Relicbound boss pools. See `THIRD_PARTY_NOTICES.md`. |
| Jump_Orion (Jegd0mes) | https://modrinth.com/modpack/jump_orion_old | TF2-style rocket-jump parkour course | **Imported (MIT), optional.** Exported to `parkour/jump_orion.nbt` for a TF2-jump event; select it explicitly because it is designed around wind-charge/mace rocket jumping. |

Parkour defaults to the two preloaded courses in
`data/relicbound/parkour/courses.json` (bundled as regions in the mob-free
`relicbound:parkour` void dimension with a **10:00** race timer): **`line`**
(Parkour Line, 6 checkpoints) and **`spiral`** (Parkour Spiral / Tryzz's
Parkour Spiral, 5 checkpoints). The event picks one at random from
`courses.json`; list ids in `parkourCourses` to limit the rotation. Set
`useStructureParkour = false` for the procedural vanilla Sky Gauntlet
(4 stages, 3 checkpoints, finish gate), or point `parkourStructure` at
`relicbound:parkour/jump_orion` for the optional TF2-jump event. Preview a
specific course with `/relics parkour line` or `/relics parkour spiral`.
The Build Challenge uses the cropped Build Battle
plot by default and falls back to the framed 19×19 procedural plot if the
structure is missing.

## Flat item sprites

| Source | Link | What was used | Status in Relicbound |
|---|---|---|---|
| Pixel Perfection Legacy (XSSheep / NovaWostra) | https://modrinth.com/resourcepack/pixel-perfection-legacy | 16x `amethyst_shard` and `diamond_boots` item sprites | **Imported (CC-BY-4.0).** Recolored into `relic_shard` and `zephyr_boots`. See `THIRD_PARTY_NOTICES.md`. |



## Tree felling / auto-smelting / multitools

| Mod | Link | Ideas worth borrowing | Status in Relicbound |
|---|---|---|---|
| Tree Harvester | https://modrinth.com/mod/tree-harvester | Break one log with an axe to fell the connected tree, leaf decay, sapling replant | **Adapted.** Forgeheart fells up to 32 connected logs of the same type, requires nearby leaves, costs 1 durability per extra log, and skips felling while sneaking. |
| Smart Tree Harvester | https://modrinth.com/mod/smart-tree-harvester | Crouch-to-disable convention | **Adopted.** Sneak disables tree felling and auto-smelting. |
| Smelting Pickaxe | https://modrinth.com/mod/smelting_pickaxe | Auto-smelt ore drops as they are mined | **Adapted.** Forgeheart auto-smelts iron/copper/gold ore through the server smelting recipe, grants recipe XP, and respects tool durability. |
| Auto Smelt | https://modrinth.com/mod/autosmelting | Fortune affects smelted output, XP preserved | **Adopted (Fortune scaled).** Forgeheart scales auto-smelted ore drops with the vanilla Fortune bonus roll, matching this mod while preserving recipe XP; Silk Touch still drops the ore block intact. |
| Only Paxels | https://modrinth.com/mod/only-paxels | Pickaxe + axe + shovel in one tool | Reference for the paxel compromise. Forgeheart is pickaxe + axe only and mines at speed 7 instead of netherite 9. |
| Modern Multitools | https://modrinth.com/mod/modern-multitools | Multitool tool-component handling | Reference for `Tool` rules. Forgeheart uses a custom `Item` subclass so it is correct for both pickaxe and axe blocks. |

## Design takeaways used in V1

1. **Separate the building tool from the combat loadout.** The Scepter is a
   tool, not a combat relic, so it does not consume the weapon slot.
2. **Choice beats random.** Boss/event drops grant a Relic Token; the player
   chooses any available relic with `/relics choose <relic>`. Crafting is
   `/relics craft <relic>`.
3. **Undo must be safe.** Builder undo restores the previous block state,
   block-entity NBT, and refunds consumed blocks.
4. **Keep the HUD small.** One relic panel with both ability cooldowns and a
   one-line status row; no permanent mode cycling UI.
5. **Limit actions per click.** 64 blocks per action and a 2-tick debounce keep
   the server responsive.
