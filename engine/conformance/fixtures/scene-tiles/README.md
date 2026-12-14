# Scene tiles fixtures

These conformance fixtures cover scene tiles. A case is a site as it is before one
request, with the request, and in `expected/` what the request returns and every file it writes. Every
file here is exact bytes, so `.gitattributes` turns off line-ending conversion for the directory.

## Layout

`inputs/archive/` holds the entries of the asset archive as loose files, and `inputs/assets.zip` is the
zip file made from them, with the entries in code point order and the date 1980-01-01. The check holds
the two to the same entries. `inputs/assets-b.zip` has the same entries but for a different texture of
stone, so its fingerprint differs. `inputs/not-a-zip.zip` is a text file and `inputs/duplicate.zip` is a
zip file with an entry name twice. The archive holds these blocks:

| Block | Model |
|---|---|
| `minecraft:stone` | a cube, `cube_all` and `stone` |
| `minecraft:grass_block` | a cube with an overlay element on its sides, and tints on its top and the overlay |
| `minecraft:oak_leaves` | a cube whose texture has a clear pixel, with a tint on each face |
| `minecraft:oak_slab` | the bottom slab by `type=bottom`, the top slab by `type=top` (a texture with no namespace) and a cube by `type=double` |
| `minecraft:oak_stairs` | two elements, turned by `facing` with a uvlock |
| `minecraft:poppy` | two elements turned 45 degrees with rescale and no shade, faces with no cullface |
| `minecraft:oak_fence` | a multipart blockstate: a post and four arms selected by `north`, `east`, `south` and `west` |
| `fixture:turned` | a cube whose faces have the face rotations 90, 180 and 270, and a given uv; turned about x and y by `facing=east` |
| `fixture:flipped` | an element whose from is past its to |
| `fixture:tilted` | elements turned about x, z and y by 22.5, -22.5 and -45 degrees, with and without rescale, faces out of order |
| `fixture:halves` | numbers that land on a half, a negative one among them, and a uv on a half |
| `fixture:layers` | two elements that each span the cell, the first with no north face |
| `fixture:alpha128`, `fixture:alpha127` | cubes whose texture has an alpha of 128 and one of 127 |
| `fixture:tall` | a cube whose texture is two frames tall, with clear pixels in the second only |
| `fixture:corrupt` | a cube whose texture file is not a PNG |
| `fixture:no_model`, `fixture:no_texture` | a blockstate that names a model the archive lacks and a model that names a texture it lacks |

`inputs/archive-extra/` holds the entries of a second archive, `inputs/extra.zip`, made the same way
and checked the same way. It holds stone and leaves and these blocks, which a case names by its
`assets`:

| Block | Model |
|---|---|
| `fixture:precise` | twelve elements turned about x, two for each of six products of the rotation constants, each with corners that sit less than 2e-19 above and below a half unit, and a last one turned 0 degrees with rescale |
| `fixture:torch` | a wall torch: an element turned 45 degrees about z and one turned 22.5 degrees about x with rescale, by `facing=north`, by `facing=east` with y 90 and by `facing=down` with x 90 and y 90 |
| `fixture:plain` | a cube with six quads and no cullface |
| `fixture:oversize` | an element that reaches a unit past its cell in x and z, with a quad on each of the sides down and up |
| `fixture:slanted` | an element turned 22.5 degrees about x with rescale, whose down quad crosses the plane of the side |
| `fixture:order` | two elements that span the cell, the first with an up quad and no cullface, the second with a down quad that has one, so the first quad is the second element's |
| `fixture:glass`, `fixture:palette_short` | cubes whose textures are palette PNG files, one with a clear entry at 2 bits, one with a chunk shorter than its palette |
| `fixture:gray_key`, `fixture:rgb_key`, `fixture:rgb_other` | cubes whose textures have a `tRNS` color, with a pixel of that color and without |
| `fixture:deep`, `fixture:deep_opaque` | cubes whose textures have 16 bits, with an alpha of 0x7fff and one of 0x8000 |
| `fixture:interlaced`, `fixture:cut`, `fixture:short_rows` | cubes whose textures the build does not read: an interlaced file, one cut short and one whose stream holds too few rows, each with clear pixels |
| `fixture:frame_max`, `fixture:frame_over` | cubes whose textures are clear squares of 2048 and of 2049 pixels |
| `fixture:edge` | texture numbers of -1000000 and 1000000 and a rotation origin of 1000000, all in range |
| `fixture:over_uv_high`, `fixture:over_uv_low`, `fixture:over_origin_high`, `fixture:over_origin_low`, `fixture:over_exponent` | a texture number or a rotation origin out of range, the last as `1e999999999` |
| `fixture:over_ignored` | a texture number out of range in one element, and a face with no texture in another |

`inputs/archive-more/` holds the entries of a third archive, `inputs/more.zip`, made and checked the
same way. A block added to an archive changes its fingerprint and so the key of every tile built from
it, so the blocks of later cases go in a new archive and the cases of the first two keep their keys.
It holds stone and these blocks:

| Block | Model |
|---|---|
| `fixture:gray_alpha_deep` | a cube whose texture is 16-bit gray with alpha, with an alpha of 0x7fff |
| `fixture:deep_sub` | a cube whose texture is 16-bit RGBA with an alpha of 0xffff, its rows filtered with Sub |
| `fixture:gray_bit_key` | a cube whose texture is 1-bit gray with a `tRNS` key of 0 and a pixel of 0 |
| `fixture:uv_near_half` | an up face whose u0 and v0 are `0.0078124999999999999999` |
| `fixture:places_edge` | numbers of exactly 32 places in a from, a to, a rotation origin written with an exponent, and a uv |
| `fixture:over_uv_tiny`, `fixture:over_from_tiny`, `fixture:over_to_places`, `fixture:over_origin_places` | a number of more than 32 places: `1e-999999999` in a uv and in a from, 33 digits after the point in a to, and 35 digits and the exponent 2 in a rotation origin |
| `fixture:over_uv_wide` | a texture number of `1e99999999999`, whose exponent does not fit in 32 bits |
| `fixture:beyond_places`, `fixture:beyond_from` | a to of `32.000000000000000000000000000000001` and a from of `-16.000000000000000000000000000000001`, each beyond the range of an element and of 33 places, which makes the model unreadable |

`inputs/archive-zeros/` holds the entries of a fourth archive, `inputs/zeros.zip`, made and checked the
same way. It holds the stone texture and one block:

| Block | Model |
|---|---|
| `fixture:uv_zeros` | an up face whose u0 is `0.0000001e7`, which is 1 though the 0 written before its point is at the place of ten millions once the exponent is applied |

`inputs/snapshots/` holds the stored snapshots that a case's selector names, each as the canonical JSON
that its name is the digest of. A case's `assets` names a file of `inputs/` and its `snapshot` is a
prefix of one of these names. A case's directory is the site as it is before the request, and a
request's `.ae/scene/` files already there are the store. In the cases of a store that is a symbolic
link, `.ae/scene`, or `.ae/scene/tiles` or `.ae/scene/cells` in one case each, is a link to a folder beside it in `.ae/`, which
holds files that a request or a prune that followed the link would read or remove.

A tile or design cells case holds `case.txt`, `request.json` and `expected/`, and may hold
`design.txt` and `findings.txt`. `request.json` is the canonical JSON `{"method":...,"params":...}`.
`expected/result.json` is the result, or `expected/error.json` the JSON-RPC error, and `findings.txt`
the finding lines a refusal has, as the finding catalog check reads them. Every file the request writes
is under `expected/.ae/scene/`, or, for a tile too large to keep, is listed in `expected/files.txt` as
the path and the digest of the file. `design.txt` states the retained compile as the facts the model
reads: `compile` and its identity, `stale`, `version <path> <number>`, `element <name> [held]`,
`mask <block> <property>...`, `cell <x> <y> <z> <element> <content>` for what an element plans after
composition (a range `a..b` for x), `conflict <x> <y> <z> <element>...`, whose contenders are held out
of the plan, and `world <x> <y> <z> <content>` for what the stored snapshot gives a cell. A case with no `design.txt` is a session in which
no compile has bound.

A prune case holds `case.txt`, `command.txt`, the files of the store in `.ae/scene/` (a symbolic link
among them in one case, and `.ae/scene` itself a link in two), and `expected/outcome.txt`: the lines
the command prints on standard output, and then `exit <status>`. Without `--json` those are
`remove <path>` or `would-remove <path>` for each file in order, or the finding line of a refusal.
With `--json` they are the events, `started` and then `finished` or `refused`, one canonical JSON
object to a line. A usage error prints nothing on standard output. `findings.txt` holds the finding of
a refusal or a usage error, as the finding catalog check reads it.

## Cases

| Case | Requirements |
|---|---|
| `cube-faces` | `R-SCENE-1`, `R-SCENE-2`, `R-SCENE-3`, `R-SCENE-4`, `R-SCENE-5`, `R-SCENE-9`, `R-SCENE-11`, `R-SCENE-26`, `R-SCENE-27`, `R-SCENE-30`, `R-SCENE-34`, `R-SCENE-39`, `R-SCENE-40`, `R-SCENE-43`, `R-SCENE-49`, `R-SCENE-52` |
| `cull-adjacent` | `R-SCENE-44` |
| `cull-across-tile` | `R-SCENE-9`, `R-SCENE-25`, `R-SCENE-44` |
| `cull-translucent` | `R-SCENE-44`, `R-SCENE-46` |
| `cull-first-frame` | `R-SCENE-46` |
| `cull-partial` | `R-SCENE-44`, `R-SCENE-45` |
| `cull-no-cullface` | `R-SCENE-44`, `R-SCENE-47` |
| `cull-turned` | `R-SCENE-32`, `R-SCENE-44` |
| `variant-turns` | `R-SCENE-28`, `R-SCENE-32`, `R-SCENE-35`, `R-SCENE-36`, `R-SCENE-37`, `R-SCENE-39`, `R-SCENE-45` |
| `rotated-elements` | `R-SCENE-29`, `R-SCENE-30`, `R-SCENE-31`, `R-SCENE-33`, `R-SCENE-36`, `R-SCENE-40` |
| `tints` | `R-SCENE-29`, `R-SCENE-38`, `R-SCENE-39` |
| `multipart-fence` | `R-SCENE-28`, `R-SCENE-29` |
| `fallbacks` | `R-SCENE-28`, `R-SCENE-41`, `R-SCENE-44`, `R-SCENE-46`, `R-SCENE-51` |
| `no-archive` | `R-SCENE-20`, `R-SCENE-28`, `R-SCENE-41`, `R-SCENE-53` |
| `unknown-cells` | `R-SCENE-23`, `R-SCENE-26`, `R-SCENE-47` |
| `detail-zero-mixed` | `R-SCENE-48`, `R-SCENE-50` |
| `detail-one-mixed` | `R-SCENE-4`, `R-SCENE-48` |
| `tile-reuse` | `R-SCENE-6`, `R-SCENE-7`, `R-SCENE-11` |
| `tick-other` | `R-SCENE-5`, `R-SCENE-7` |
| `region-edge-next` | `R-SCENE-9` |
| `grid-negative` | `R-SCENE-9`, `R-SCENE-10`, `R-SCENE-38` |
| `tiles-at-limit` | `R-SCENE-18` |
| `compile-ignored` | `R-SCENE-7`, `R-SCENE-21` |
| `layers-design-world` | `R-SCENE-10`, `R-SCENE-24`, `R-SCENE-26`, `R-SCENE-42`, `R-SCENE-53` |
| `design-only` | `R-SCENE-4`, `R-SCENE-24` |
| `cells-runs` | `R-SCENE-55`, `R-SCENE-56`, `R-SCENE-57`, `R-SCENE-58`, `R-SCENE-59`, `R-SCENE-60`, `R-SCENE-61`, `R-SCENE-62`, `R-SCENE-63`, `R-SCENE-64` |
| `cells-stale` | `R-SCENE-55`, `R-SCENE-65` |
| `cells-reuse` | `R-SCENE-6`, `R-SCENE-55` |
| `refuse-shape-detail` | `R-SCENE-8`, `R-SCENE-12`, `R-SCENE-13` |
| `refuse-detail-layers` | `R-SCENE-12`, `R-SCENE-14`, `R-SCENE-15`, `R-SCENE-16` |
| `refuse-layers-region` | `R-SCENE-12`, `R-SCENE-16`, `R-SCENE-17` |
| `refuse-region-tiles` | `R-SCENE-12`, `R-SCENE-17`, `R-SCENE-18` |
| `refuse-tiles-snapshot` | `R-SCENE-12`, `R-SCENE-18`, `R-SCENE-19` |
| `refuse-snapshot-assets` | `R-SCENE-12`, `R-SCENE-19` |
| `refuse-assets-compile` | `R-SCENE-12`, `R-SCENE-20` |
| `refuse-layers-word` | `R-SCENE-16` |
| `refuse-layers-repeat` | `R-SCENE-16` |
| `refuse-snapshot-ambiguous` | `R-SCENE-19` |
| `refuse-assets-not-zip` | `R-SCENE-20` |
| `refuse-assets-duplicate` | `R-SCENE-20` |
| `refuse-no-design-null` | `R-SCENE-21` |
| `refuse-no-design-unbound` | `R-SCENE-21` |
| `refuse-modified` | `R-SCENE-21` |
| `cells-shape-region` | `R-SCENE-54` |
| `cells-region-compile` | `R-SCENE-54` |
| `cells-no-design` | `R-SCENE-21` |
| `cells-modified` | `R-SCENE-21` |
| `cap-at-limit` | `R-SCENE-22` |
| `refuse-quads` | `R-SCENE-14`, `R-SCENE-22` |
| `refuse-quads-after-written` | `R-SCENE-22` |
| `refuse-compile-quads` | `R-SCENE-12` |
| `prune-keep` | `R-SCENE-67`, `R-SCENE-76` |
| `prune-all` | `R-SCENE-67` |
| `prune-dry-run` | `R-SCENE-69` |
| `prune-unknown-keep` | `R-SCENE-68`, `R-SCENE-76` |
| `prune-keep-malformed` | `R-SCENE-66` |
| `prune-option-unknown` | `R-SCENE-66` |
| `ring-base` | `R-SCENE-4`, `R-SCENE-7`, `R-SCENE-24` |
| `ring-east` | `R-SCENE-4`, `R-SCENE-7`, `R-SCENE-24`, `R-SCENE-25` |
| `ring-west` | `R-SCENE-4`, `R-SCENE-7`, `R-SCENE-24`, `R-SCENE-25` |
| `ring-south` | `R-SCENE-4`, `R-SCENE-7`, `R-SCENE-24`, `R-SCENE-25` |
| `ring-north` | `R-SCENE-4`, `R-SCENE-7`, `R-SCENE-24`, `R-SCENE-25` |
| `ring-corner` | `R-SCENE-4`, `R-SCENE-7`, `R-SCENE-24` |
| `ring-far` | `R-SCENE-4`, `R-SCENE-7`, `R-SCENE-24` |
| `design-clear-over-stone` | `R-SCENE-42`, `R-SCENE-44`, `R-SCENE-46`, `R-SCENE-47` |
| `design-clear-marks` | `R-SCENE-24`, `R-SCENE-42` |
| `design-detail-one` | `R-SCENE-24`, `R-SCENE-48` |
| `region-at-limit` | `R-SCENE-17`, `R-SCENE-26` |
| `region-at-negative-limit` | `R-SCENE-17`, `R-SCENE-26` |
| `refuse-region-y-high` | `R-SCENE-17` |
| `refuse-region-z-high` | `R-SCENE-17` |
| `refuse-region-x-low` | `R-SCENE-17` |
| `refuse-region-y-order` | `R-SCENE-17` |
| `refuse-region-z-order` | `R-SCENE-17` |
| `refuse-snapshot-design-only` | `R-SCENE-19` |
| `refuse-assets-design-only` | `R-SCENE-20` |
| `world-only-stale-session` | `R-SCENE-10` |
| `tiles-at-limit-two-layers` | `R-SCENE-18` |
| `prune-dry-run-twice` | `R-SCENE-66` |
| `prune-keep-uppercase` | `R-SCENE-66` |
| `prune-json` | `R-SCENE-72` |
| `prune-unknown-keep-middle` | `R-SCENE-68` |
| `prune-nothing` | `R-SCENE-76` |
| `prune-link` | `R-SCENE-71` |
| `cull-png-forms` | `R-SCENE-46` |
| `near-half-arithmetic` | `R-SCENE-31`, `R-SCENE-33` |
| `torch-turns` | `R-SCENE-32`, `R-SCENE-33` |
| `shapes-detail-zero` | `R-SCENE-45`, `R-SCENE-48` |
| `shapes-detail-one` | `R-SCENE-45`, `R-SCENE-48` |
| `numbers-at-limit` | `R-SCENE-70` |
| `refuse-model-uv-high` | `R-SCENE-14`, `R-SCENE-70`, `R-SCENE-73` |
| `refuse-model-uv-low` | `R-SCENE-14`, `R-SCENE-70`, `R-SCENE-73` |
| `refuse-model-origin-high` | `R-SCENE-14`, `R-SCENE-70`, `R-SCENE-73` |
| `refuse-model-origin-low` | `R-SCENE-14`, `R-SCENE-70`, `R-SCENE-73` |
| `refuse-model-exponent` | `R-SCENE-14`, `R-SCENE-70`, `R-SCENE-73` |
| `fallback-number-ignored` | `R-SCENE-28`, `R-SCENE-73` |
| `refuse-model-neighbor` | `R-SCENE-14`, `R-SCENE-73` |
| `refuse-model-quads` | `R-SCENE-22`, `R-SCENE-73` |
| `refuse-compile-model` | `R-SCENE-12` |
| `refuse-model-uv-tiny` | `R-SCENE-14`, `R-SCENE-70`, `R-SCENE-73` |
| `refuse-model-from-tiny` | `R-SCENE-14`, `R-SCENE-70`, `R-SCENE-73` |
| `refuse-model-to-places` | `R-SCENE-14`, `R-SCENE-70`, `R-SCENE-73` |
| `refuse-model-origin-places` | `R-SCENE-14`, `R-SCENE-70`, `R-SCENE-73` |
| `refuse-model-exponent-wide` | `R-SCENE-14`, `R-SCENE-70`, `R-SCENE-73` |
| `numbers-places-at-limit` | `R-SCENE-70` |
| `uv-near-half` | `R-SCENE-36` |
| `cull-png-forms-more` | `R-SCENE-46` |
| `cells-held-middle` | `R-SCENE-62` |
| `refuse-store-link` | `R-SCENE-14`, `R-SCENE-74` |
| `refuse-compile-store` | `R-SCENE-12`, `R-SCENE-74` |
| `refuse-store-model` | `R-SCENE-12`, `R-SCENE-74` |
| `cells-store-link` | `R-SCENE-54`, `R-SCENE-74` |
| `cells-compile-store` | `R-SCENE-54`, `R-SCENE-74` |
| `prune-json-dry-run` | `R-SCENE-69`, `R-SCENE-72` |
| `prune-json-usage` | `R-SCENE-66` |
| `prune-store-link` | `R-SCENE-75`, `R-SCENE-76` |
| `prune-store-link-keep` | `R-SCENE-72`, `R-SCENE-75` |
| `refuse-store-folder-link` | `R-SCENE-14`, `R-SCENE-74` |
| `fallback-beyond-places` | `R-SCENE-28`, `R-SCENE-73` |
| `refuse-store-cells-link` | `R-SCENE-54`, `R-SCENE-74` |
| `uv-leading-zeros` | `R-SCENE-70` |
