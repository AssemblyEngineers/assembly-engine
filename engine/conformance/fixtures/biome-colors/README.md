# Biome colors fixtures

These conformance fixtures cover biome colors. A case is one thing the engine
decides: the biome of a cell, the color of a face, what a scene request does with its `registry`, or
which registry dump a render or a scene tile reads. Every file here is exact bytes, so
`.gitattributes` turns off line-ending conversion for the directory.

## Layout

A case is a directory, and the `Kind` column of the table below says which files it holds.

| Kind | Files | Holds |
|---|---|---|
| `cell` | `chunk.json`, `cells.txt` | One chunk of a stored snapshot, and the biome of some cells |
| `color` | `faces.txt`, and optionally `biomes.json` and `colormaps.json` | The color of the face of some cells, with the registry's `biomes` and the archive's colormaps |
| `request` | `case.json` | The parameters of an `ae/scene/tiles` request, the stored files of a site, and the outcome |
| `source` | `case.json` | The registry dumps a consumer could read, and the one it reads |

`chunk.json` is the stored snapshot's chunk as the cases need it: `chunk` is `[cx, cz]`, `min_y` and
`height` are the snapshot's, `status` is the chunk's, and `biomes` is the chunk's member, left out
when the chunk holds none. A chunk's cells are not given, since the check reads only its biomes.
The view of the snapshot is that one chunk, so a cell in any other chunk, above its top or below its
`min_y` is outside it. `cells.txt` has one cell on each line: `x y z biome`, where `biome` is the
expected biome id for the cell, or `-` when it has none. A line that begins with `plan `
asks for the biome of a cell of a plan at that position.

`faces.txt` has one face on each line: the biome id of the cell or `-` for none, the block, the
`tintindex`, and the expected color of the face, as six uppercase hexadecimal digits or
`none`. The biome field is `own/below` when the cell below the face is in another biome than the
cell, which only the upper half of a tall plant reads. A block with properties is written
`block[name=value,name=value]`. `biomes.json` is the
`biomes` member of the registry dump the render or tile reads, and a case without it reads a dump
that has none. `colormaps.json` has the members `grass` and `foliage`, each the colormap of the
archive, and a colormap left out is an archive without that entry. A colormap is `{"not_png":true}`
for an entry that is not a PNG, and otherwise has `width` and `height`, the `fill` that every pixel
has, and `pixels`, a list of `[x, y, color]` that overrides the fill, where `color` is six
hexadecimal digits or eight, the alpha first. A conformance run builds the PNG image of that size
and those pixels.

`case.json` of a `request` case has `params`, the parameters of the request; `site`, which lists the
stored files the site holds, as `snapshots` and `registry` (each a list of objects with a `digest`
and optionally `refused`, the cause the reader of stored files gives for a file it refuses) and as
`archives`, the paths of the asset archives that exist; and `expected`, one line: `invalid-params`
for the JSON-RPC error `-32602`, a finding as `code cause name`, or `ok` followed by the value of the
key's `registry` for each layer of the request, as `layer=value`, where a value is the fingerprint
or `null`. Other scene request checks are not modeled: a case
passes them, and a case that has the `design` layer gives a `compile` that a session retains.

`case.json` of a `source` case has the consumer, `render`, `world-tiles` or `design-tiles`, and the
dumps that are in play, by a name: `plan_registry`, the plan's own dump, with `null` for a plan whose
`registry.json` has no `biomes`; `request_registry`, the dump a scene request names, with `null` for
`null`; and `site_registries`, other dumps the site holds, of which the newest is the last. Its
`expected` is the name of the dump the consumer reads its biome entries from, or `plains` when it
reads none and colors every cell with the plains colors.

## Cases

| Case | Kind | Requirements | What it shows |
|---|---|---|---|
| `index-order` | `cell` | `R-BCOLOR-1` | In a chunk with negative coordinates, the biome cell of x, then z, then y: the cells of one layer differ by z in the first layer and by x in the second, and four layers differ by y |
| `tall-chunk` | `cell` | `R-BCOLOR-1` | A layer is 16 biome cells: a run that ends after 400 cells ends between y 35 and y 36 |
| `outside-the-view` | `cell` | `R-BCOLOR-1`, `R-BCOLOR-2` | A cell beside, before or after the chunk, at `min_y` plus the height and below `min_y` has no biome, and the cells in the chunk have theirs |
| `chunk-not-ok` | `cell` | `R-BCOLOR-2` | A cell of a chunk that is not `ok` has no biome |
| `chunk-without-biomes` | `cell` | `R-BCOLOR-2` | A cell of an `ok` chunk of a snapshot stored before biomes were dumped has no biome |
| `plan-cells` | `cell` | `R-BCOLOR-3` | A plan's cell has the biome of the snapshot's cell at its position, and none where the snapshot has none |
| `plains-by-default` | `color` | `R-BCOLOR-8` | Without `biomes` in the dump, or for a cell with no biome, the three plains colors, whatever the colormaps hold |
| `colormap-pixels` | `color` | `R-BCOLOR-8`, `R-BCOLOR-10`, `R-BCOLOR-11` | The grass and foliage colors are the pixels of their own colormap at the entry's column `x` and row `y`, in the corners of the image and at a position whose `x` and `y` differ, and `minecraft:plains` is no constant. A cell with no biome and one with a biome the dump does not list take the plains colors, not the pixel of the dump's `minecraft:plains` entry |
| `overrides-without-modifier` | `color` | `R-BCOLOR-10`, `R-BCOLOR-11` | An entry with the modifier `none` that sets `grass_color` and `foliage_color` takes them as they are, odd bytes included, beside present colormaps, as badlands and cherry grove do |
| `dark-forest` | `color` | `R-BCOLOR-10`, `R-BCOLOR-11` | The `dark_forest` modifier clears the low bit of each channel, adds the dark green before the halving, carries a sum from one channel into the next, and applies to an override and not to the foliage |
| `swamp` | `color` | `R-BCOLOR-10`, `R-BCOLOR-11` | The `swamp` modifier gives `6A7039` whatever the pixel or the override is, and leaves the foliage to the entry or the pixel |
| `unknown-modifier` | `color` | `R-BCOLOR-10` | A modifier the engine does not know leaves the color as it is |
| `no-grass-colormap` | `color` | `R-BCOLOR-9`, `R-BCOLOR-10` | Without the grass colormap every grass block is the plains grass, though the entry sets `grass_color` or a modifier, while the foliage and the water keep their biome |
| `no-foliage-colormap` | `color` | `R-BCOLOR-9`, `R-BCOLOR-11` | Without the foliage colormap every leaf is the plains foliage, though the entry sets `foliage_color`, while the grass keeps its biome |
| `colormap-too-small` | `color` | `R-BCOLOR-9` | A grass colormap 128 wide and 256 high and a foliage colormap 256 wide and 128 high are absent |
| `colormap-too-large` | `color` | `R-BCOLOR-9` | A grass colormap 512 wide and 256 high and a foliage colormap 256 wide and 512 high are absent |
| `colormap-unreadable` | `color` | `R-BCOLOR-9` | A grass colormap that is not a PNG is absent, and the foliage colormap is read |
| `alpha-ignored` | `color` | `R-BCOLOR-10`, `R-BCOLOR-11` | The alpha of a colormap pixel is not read: a pixel with alpha 0x80 and one with alpha 0 give their red, green and blue |
| `water` | `color` | `R-BCOLOR-12` | The three water blocks take the entry's `water_color` with no colormaps in the archive, including `0` and `16777215` |
| `block-table` | `color` | `R-BCOLOR-13` | Each block the table names takes the grass, foliage or water color of its biome, at every `tintindex` but -1 (-2 among them), and `pink_petals` has none at 0 |
| `tall-plants` | `color` | `R-BCOLOR-13` | The upper half of `tall_grass` and of `large_fern` takes the grass color of the cell below, which may be in another biome, or in none; the lower half and a block that is no tall plant keep their own cell's |
| `fixed-colors` | `color` | `R-BCOLOR-13` | The blocks with their own colors keep them in a biome with other colors, and a face with `tintindex` -1, a block the table does not name and a `power` or `age` it gives no color for have none |
| `registry-null` | `request` | `R-BCOLOR-6`, `R-BCOLOR-7` | A `registry` of `null` is accepted and the key's `registry` of the world layer is `null` |
| `registry-design-key` | `request` | `R-BCOLOR-7` | A request for both layers selects the first of three dumps for the world layer and its design layer's key holds `null` |
| `registry-missing` | `request` | `R-BCOLOR-6` | Parameters without `registry` are `Invalid params` |
| `registry-wrong-type` | `request` | `R-BCOLOR-6` | A `registry` that is a number is `Invalid params` |
| `registry-ambiguous` | `request` | `R-BCOLOR-6` | A prefix of two dumps is refused with `AE8003` `ambiguous` |
| `registry-sha256-prefix` | `request` | `R-BCOLOR-6`, `R-BCOLOR-7` | A prefix with the `sha256:` of a content hash before it selects the middle of three dumps |
| `registry-full-digest` | `request` | `R-BCOLOR-6`, `R-BCOLOR-7` | A selector of all 64 digits selects the last of three dumps, not the first two, and the key holds its fingerprint |
| `snapshot-sha256-prefix` | `request` | `R-BCOLOR-6` | The `snapshot` takes the `sha256:` form too, as the `registry` does |
| `registry-not-a-hash` | `request` | `R-BCOLOR-6` | A selector that is no prefix of a digest names no dump |
| `registry-refused` | `request` | `R-BCOLOR-6` | A dump the reader refuses is refused with the cause the reader gives |
| `registry-design-only` | `request` | `R-BCOLOR-6` | A prefix that no dump has is refused with `AE8003` `unknown`, for a request for the design layer alone too |
| `registry-after-snapshot` | `request` | `R-BCOLOR-6` | A request with a bad `snapshot` and a bad `registry` is refused for the snapshot |
| `registry-before-assets` | `request` | `R-BCOLOR-6` | A request with a bad `registry` and an archive that does not exist is refused for the registry |
| `assets-after-registry` | `request` | `R-BCOLOR-6` | A request with a good `registry` and an archive that does not exist is refused for the archive |
| `params-before-registry` | `request` | `R-BCOLOR-6` | Parameters with an extra member are `Invalid params` whatever the `registry` is |
| `render-plans-registry` | `source` | `R-BCOLOR-5` | A render reads the dump of its plan though the site holds a newer one |
| `render-plan-without-biomes` | `source` | `R-BCOLOR-5` | A plan whose dump has no `biomes` renders as plains though the site holds a newer dump with them |
| `world-tiles-requests-registry` | `source` | `R-BCOLOR-6` | The world layer of a request reads the dump the request names |
| `world-tiles-null-registry` | `source` | `R-BCOLOR-6` | A `null` registry gives plains though the site holds a dump |
| `design-tiles-plains` | `source` | `R-BCOLOR-4` | The design layer is plains though the request names a dump |
