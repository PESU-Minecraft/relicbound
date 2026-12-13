# Third-Party Notices

Relicbound bundles or adapts the following third-party assets.

## Modrinth mods (external downloads)

The modpack does **not** redistribute most mod JARs. `pack/extracted/modrinth.index.json`
records each Modrinth CDN URL, SHA-1, SHA-512 and byte size; launchers download the files
directly from Modrinth. Each mod remains under the license published on its Modrinth
project page. The S4 additions are:

- **Xaero's Minimap** and **Xaero's World Map** by xaero96 — **All Rights Reserved**
  (downloaded, not redistributed). Fair-Play is used to hide global player/cave radar.
- **Open Parties and Claims** by xaero96 — parties, claims and ally location sharing.
- **Mouse Tweaks**, **Inventory Sorting**, **Zoomify**, **YACL**, **Fabric Language
  Kotlin**, **Chat Heads**, **Better Advancements**, **Ping Wheel**, **Tom's Simple
  Storage**, **Farmer's Delight Refabricated**, **Universal Shops**, **Trade Cycling**,
  **Macaw's Furniture**, and **Friends & Foes** — see each Modrinth project for its
  license and source link.

The server bundle (`server/mods-manifest.tsv`) likewise records CDN URLs and SHA-512
digests; `server/sync-mods.sh` downloads and verifies them at deploy time.

## PVP Arena — arena structure maps

- Project: **PVP Arena** by **BizCub**
- Source: https://modrinth.com/mod/pvp-arena
- License: **MIT**
- Used assets: the `fire`, `ice`, `plains`, and `water` arena `.nbt` structures,
  renamed under `data/relicbound/structure/pvp_arena/` and placed at runtime
  for the Relicbound PvP tournament.

## Mutant Monsters — 3D boss roster

- Project: **Mutant Monsters** by **shcott21, Chumbanotz, Fuzs, tdstress**
- Source: https://modrinth.com/mod/mutant-monsters
- License: **AGPL-3.0-or-later**
  (https://www.gnu.org/licenses/agpl-3.0.html)
- Used assets: the Fabric `26.2.2` jar is bundled in `ready-mods/` and the
  modpack for private-server use. Its `mutant_zombie`, `mutant_skeleton`,
  `mutant_creeper`, and `mutant_enderman` entities are added to the Relicbound
  boss pools.

## Castle — exaroton Parkour Challenge map

- Project: **Castle - exaroton Parkour Challenge** by the **exaroton Team**
- Source: https://modrinth.com/modpack/castle-exaroton-parkour-challenge
- License: **All Rights Reserved**
  (https://gist.github.com/matthi4s/d77cf238e10a9177fc066ddfb145e94e)
- Used assets: the Castle prison-escape map (1.20.1 world) was converted to
  `data/relicbound/structure/parkour/castle.nbt` for the private PESU MC S4
  parkour event. Create/Adorn/Stoneworks/Yuushya decorative blocks were mapped
  to vanilla equivalents; command blocks and world-edit setup blocks were
  removed; fully buried fill was hollowed out. `tools/patch_castle_parkour.py`
  then adds a strict walkable race route and checkpoint pads. This converted
  structure is not redistributed publicly. It is the default parkour course.

## Jump_Orion — optional TF2-style parkour structure

- Project: **Jump_Orion (OLD)** by **Jegd0mes**
- Source: https://modrinth.com/modpack/jump_orion_old
- License: **MIT**
- Used assets: the parkour geometry was exported to
  `data/relicbound/structure/parkour/jump_orion.nbt` for an optional TF2
  rocket-jump event. Select it explicitly (`parkourStructure`) because it is
  designed around wind-charge/mace rocket jumping.

## Build Battle Arena — single plot structure

- Project: **Build Battle Arena** by **Coderlotl_**
- Source: https://modrinth.com/datapack/build-battle-16-player
- License: **CC-BY-NC-4.0** (https://creativecommons.org/licenses/by-nc/4.0/)
- Used assets: one 26×27×26 plot cropped from `bb_arenas.nbt` and renamed
  `data/relicbound/structure/build_plot/single_plot.nbt`. Used for the
  private PESU MC S4 Build Challenge; not redistributed publicly.

## Pixel Perfection Legacy — flat item sprites

- Project: **Pixel Perfection Legacy** (originally by XSSheep, maintained by
  NovaWostra), https://modrinth.com/resourcepack/pixel-perfection-legacy
- License: **CC-BY-4.0** (https://creativecommons.org/licenses/by/4.0/)
- Used assets: the `amethyst_shard` and `diamond_boots` item sprites were used
  as the base for `relic_shard` and `zephyr_boots`, recolored to the Relicbound
  palette. No other files from the pack are redistributed.

## Weapon models and textures

Weapon geometries/textures are imported and recolored from **Zerotekz's Blades
of War 2** for private-server use. See `docs/REFERENCES.md` for the source and
the importer script at `tools/import_weapon_models.py`. This includes the
secret Anvil cosmetic reskins (`reskin_*`) added for the private server:

- **Yamato** (`swords/yamato` + animated `yamato3`/`yamato5` sheets)
- **Gorehowl** (`swords/greataxe`, pruned to the single-sided notched crescent
  with three punched howling holes and a jagged iron back-spike)
- **Sulfuras** (local `bloodfang_mace` geometry, obsidian/lava recolor, five
  tapered 3D molten spikes)
- **Ginrei Kojaku** (fully procedurally generated in
  `tools/import_weapon_models.py`: a face-on 8-spoke reishi spiderweb atlas plus
  three stacked X-Y planes with a crystalline hub and 3D `Heilig Pfeil` arrows;
  not derived from the source pack)
- **Gae Bolg** (`swords/scarlet_piercer`, blood-crimson woven haft)
- **Deep Silk** (`tools/deep_silk_pickaxe`, sculk/amethyst recolor with lifted
  cyan edge veins)
- **Crescent Rose** (`swords/crimson_scythe`, original red geometry)
- **Terraspark Boots** (local `zephyr_boots` silhouette, hand-painted 16×16
  palette with white-gold wing tips)
- **Radiance** (`swords/excalibur`, remapped to a luminous ivory blade with a
  blazing pale-gold crossguard and five 3D sun-crown rays)

All recolors are deterministic transforms in `tools/import_weapon_models.py`
and are reproducible with `--reskins-only`. No files from the pack are
redistributed outside this private-server resource set.

---

## MIT License texts

### PVP Arena

```
MIT License

Copyright (c) BizCub

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```

### Jump_Orion

```
MIT License

Copyright (c) Jegd0mes

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```
