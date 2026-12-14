# Scene tile liquids fixtures

These conformance fixtures cover scene liquids. A case is a site as it is before one
`ae/scene/tiles` request, with the request, and in `expected/` what the request returns and every file
it writes. Every file here is exact bytes, so `.gitattributes` turns off line-ending conversion for the
directory.

## Layout

`inputs/archive/` holds the entries of the asset archive as loose files, and `inputs/assets.zip` is the
zip file made from them, with the entries in code point order and the date 1980-01-01. The check holds
the two to the same entries. The textures are two by two pixels. The cases show each quad's texture
coordinates in the tile's own units. The archive holds these blocks:

| Block | Model |
|---|---|
| `minecraft:stone` | a cube, `cube_all` and `stone` |
| `minecraft:oak_leaves` | a cube whose texture has a clear pixel |
| `minecraft:oak_slab` | the bottom slab by `type=bottom`, the top slab by `type=top` and a cube by `type=double` |
| `minecraft:oak_stairs` | two elements, turned by `facing` with a uvlock |
| `minecraft:water`, `minecraft:lava` | a model with no elements, as the game's own, so that the cell would be a scene fallback |
| `minecraft:bubble_column` | a model whose `elements` is the empty array |
| `minecraft:kelp`, `minecraft:light` | a post that does not span its cell, with the stone texture |

The textures of water have an alpha of 160, in the band that `R-SCENE-46` counts as opaque, and those of
lava have an alpha of 255. `inputs/archive-partial/` holds the entries of a second archive,
`inputs/partial.zip`, made and checked the same way: stone and the still texture of water, and no
other texture of a liquid.

`inputs/snapshots/` holds the stored snapshots that a case's selector names, each as the canonical JSON
that its name is the digest of. A case's `snapshot` is a prefix of one of these names, and the case of
the design layer names the snapshot of another case, since the design layer reads none. The snapshot of
`water-biomes` holds biomes. `inputs/registries/` holds the stored registry dump that a case's `registry`
names by a prefix of its digest, a copy of a dump of the `renders` fixtures, whose swamp has the water
color `617B64`, its cherry grove `5DB7EF` and which has no entry for `fixture:nowhere`.

A case holds `case.txt`, `request.json` and `expected/`, and may hold `design.txt` and a store in `.ae/`.
`request.json` is the canonical JSON `{"method":...,"params":...}`. `expected/result.json` is the result
and every tile the request writes is under `expected/.ae/scene/tiles/`. A case never holds a refusal: the
refusals of a request are the ones `scene-tiles` fixes. `design.txt` states the retained compile as the
facts the model of `scene-tiles` reads. In the case of a stored tile of format 2, `.ae/scene/tiles/` holds
the tile that the earlier format builds for the same inputs, at the name of its key.

## Cases

| Case | Requirements |
|---|---|
| `always-water` | `R-SCENE-77`, `R-SCENE-80`, `R-SCENE-81` |
| `design-liquids` | `R-SCENE-92`, `R-SCENE-94` |
| `detail-one` | `R-SCENE-96` |
| `format-2-stored` | `R-SCENE-98` |
| `lava` | `R-SCENE-77`, `R-SCENE-79`, `R-SCENE-82`, `R-SCENE-93` |
| `no-archive` | `R-SCENE-91`, `R-SCENE-92` |
| `partial-archive` | `R-SCENE-89`, `R-SCENE-91` |
| `plain-blocks` | `R-SCENE-95` |
| `tile-edge` | `R-SCENE-85`, `R-SCENE-86` |
| `water-biomes` | `R-SCENE-92` |
| `water-beside-lava` | `R-SCENE-77`, `R-SCENE-87`, `R-SCENE-93`, `R-SCENE-95` |
| `water-beside-stone` | `R-SCENE-84`, `R-SCENE-85`, `R-SCENE-87`, `R-SCENE-88` |
| `water-levels` | `R-SCENE-79`, `R-SCENE-82`, `R-SCENE-85` |
| `water-source` | `R-SCENE-77`, `R-SCENE-80`, `R-SCENE-82`, `R-SCENE-84`, `R-SCENE-85`, `R-SCENE-87`, `R-SCENE-89`, `R-SCENE-90`, `R-SCENE-92`, `R-SCENE-94`, `R-SCENE-95`, `R-SCENE-97` |
| `water-stack` | `R-SCENE-82`, `R-SCENE-84`, `R-SCENE-85`, `R-SCENE-86` |
| `water-steps` | `R-SCENE-82`, `R-SCENE-86` |
| `water-under-lava` | `R-SCENE-79`, `R-SCENE-82`, `R-SCENE-84` |
| `waterlogged` | `R-SCENE-78`, `R-SCENE-81`, `R-SCENE-83`, `R-SCENE-99` |
