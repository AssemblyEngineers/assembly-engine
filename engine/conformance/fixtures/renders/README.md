# Renders fixtures

These conformance fixtures cover renders. A directory case is the `renders/`
directory of a fixture site's plan, valid or broken in one way. A comparison case is two rendered
entries and their images, which match or differ by `R-RNDR-39`. An archive case is asset files in
which stone has assets, or lacks them by one asset rule. A bounds case is an asset archive
with an entry at or past the bound of `R-RNDR-52`. A totals case is an asset archive whose entries
together inflate to the bound of `R-RNDR-53` or past it. A colors case is the asset files of one
block of the colors site, once with the `tintindex` its row gives and once without it and with the
block color of `R-RNDR-68` multiplied into the texture instead. An overlays case is the asset files
of one block of the colors site, once with a cube and an element on the cube's own planes, drawn
after it by the game's order, and once with one cube whose sides show the overlay's pixels over the
cube's, which `R-RNDR-70` makes the same picture. Every file here is exact bytes, so
`.gitattributes` turns off line-ending conversion for the directory.

## Layout

`inputs/assets.zip` is the asset archive of every directory and comparison case, and what every
archive case lays its files over. It holds the assets of `minecraft:stone`,
through the models `block/stone`, `block/cube_all`, `block/cube` and `block/block`, and a blockstate
and model for `minecraft:chest` whose model has no elements. It holds nothing for any other block.
`block/block` holds a `display` with fractions such as `0.625`, which are accepted in an asset
file though canonical JSON would refuse them.

`inputs/unchanged/` is a site whose design asks for stone where the stored snapshot already has
stone, so `ae plan` wrote the plan `p-134c9191082767f0`, which does not block and has no cells. Its plan's
`info.engine.build` is the fingerprint of `[]`, which stands for any engine build, as in the plan
directory fixtures.

`inputs/unchanged-view/` is `inputs/unchanged/` with `views.ae`, which declares the view `ground`
with the look `iso` and the box of the floor's layer, so `ae plan` wrote the plan
`p-0843718a0f0efbaa`, which has no cells and whose `views.json` holds `ground`. Its plan's
`info.engine.build` is the fingerprint of `[]` too. `plan-directory/views` is the site of the plan
directory fixtures whose plan has cells and declares the views `aerial` and `hall`.

A directory case is `directories/<case>/`, which holds `renders/` and, when the case breaks
`none` and has a failed entry, `findings.txt`: one line for each failed entry in order, the
finding of the run that wrote it. Its Site column is the site whose one plan holds that `renders/`,
relative to `engine/conformance/fixtures/`: `plan-directory/one-box`, `plan-directory/views`,
`renders/inputs/unchanged` or `renders/inputs/unchanged-view`.
Its Breaks column gives `none`, or the one requirement the directory breaks, which a run renders
over (`R-RNDR-73`).

A comparison case is `comparisons/<case>/`, which holds `a/renders/` and `b/renders/`, each with
one rendered entry and its image. Its Matches column gives whether the two entries match, and its
Distance column the count of bits in which the difference hashes of their images differ.

An archive case is `archives/<case>/`, which holds files at the names of archive entries, such as
`assets/minecraft/blockstates/stone.json`. Laid over `inputs/assets.zip`, each replacing the entry
of its name, they make the case's archive. The content each case is about is `minecraft:stone` with
no properties, so no `when` of a case names a property, since the game refuses one the block does
not have; `{"AND":[]}` is the `when` that is met and `{"OR":[]}` the one that is not. Some cases
about a parent add, beside their `block/stone`, models that `inputs/assets.zip` does not hold:
`block/broken`, `block/above`, or in `parent-empty` and `parent-empty-without-elements` the model
of the empty path, `assets/minecraft/models/.json`. A case's Breaks column gives `none` when stone
has assets in the case's archive, or else the rule that leaves stone without them,
which it has with that rule alone lifted. The one-box plan writes stone at each of its 256 cells, so
an `after` image of the plan, rendered with the case's archive, counts 256 `plan_fallbacks` when
stone has no assets and none when it has.

A bounds case is `bounds/<case>/assets.zip`, an asset archive of one entry of zero bytes, which
deflate to about 64 KB on disk. Its Breaks column gives `R-RNDR-52` when a run reads the entry
(`R-RNDR-51`) and it inflates past 67,108,864 bytes, and `none` otherwise. The archive holds no
assets for stone, so a run that finishes draws the one-box plan's stone as fallbacks.

A totals case is `totals/<case>/assets.zip`, an asset archive of entries of zero bytes that each
inflate to at most 67,108,864 bytes. Its sixteen textures of 33,554,432 bytes inflate to
536,870,912 together and deflate to about 520 KB on disk. Its Breaks column gives `R-RNDR-53` when
the entries a run reads (`R-RNDR-51`) together inflate past 536,870,912 bytes, and `none`
otherwise. Like a bounds case's, the archive holds no assets for stone.

`inputs/colors/` is a site whose stored snapshot holds, at y 0 and z 0 from x 0 to x 11, one cell of
each content of the colors table, on stone and bedrock, and whose design asks for stone at those
twelve cells, so `ae plan` wrote the plan `p-50b3815b86228b61`. Its plan's `info.engine.build` is
the fingerprint of `[]`, as in `inputs/unchanged/`. A `before` image of the plan draws the twelve
contents the snapshot gives the cells.

`inputs/biomes/` is a site whose stored snapshot holds one chunk with grass blocks on stone and the
biomes plains, swamp, dark forest, desert and cherry grove in its biome cells, and whose design asks
for stone at twelve cells, so `ae plan` wrote the plan `p-2f4524f0202a1843` with the registry dump
of the site in its `registry.json`. The dump lists those five biomes with their colormap positions,
modifiers and fixed colors. A `before` image of the plan with a biome archive draws the grass in the
biome colors. The biome colors conformance test (`R-BCOLOR-2`, `R-BCOLOR-7`) renders
it, with the archive built there from `colormaps.json` of `engine/conformance/fixtures/biome-colors`,
since the bytes of a PNG file depend on the platform.

A colors case is `colors/<case>/`, which holds `tinted/` and `untinted/`, each with files at the
names of archive entries. `tinted/` holds the blockstate of the case's content, which selects the
model `block/colored`, that model, one cube whose six faces each name the texture `block/colored`
with the `tintindex` the row gives, and that texture, a PNG of 2 by 2 pixels: white, gray `9A9A9A`,
gray `4D4D4D` and one that is clear. Laid over `inputs/assets.zip`, it gives the content assets,
which the archive alone does not, and gives no other content of the site any. `untinted/` holds the
same model without `tintindex` and, when the row gives a color, the same texture with that color
multiplied into each pixel by `R-RNDR-68`, alpha kept. The Content column gives the content in the
game's notation, its properties in the order of their names, and the Color column the color the
expected color table gives it at that `tintindex`, or `none`.

An overlays case is `overlays/<case>/`, which holds `layered/` and `flat/`, each with files at the
names of archive entries, drawn on the colors site. Laid over `inputs/assets.zip`, each gives the
case's content assets, which the archive alone does not, and gives no other content of the site
any. The blockstate of the content in `flat/` selects one model, and that of `layered/` is either
one `variants` member named `""` or a `multipart` of parts that each have only an `apply`, each
selecting an object with a `model` and no other member. Every face of every element has a `texture`
that is a location and no other member but a `cullface` that names a side. The models `layered/`
selects, in the order the blockstate selects them, hold two elements between them: a cube with a
texture on each face and a second element on the same box with an overlay texture on some of the
cube's sides. Of the two elements the overlay is the one whose faces the game draws later by
`R-RNDR-70`: the cull groups come first, then the models in the order of the `multipart`, then the
elements in the order of the file. So the overlay is the second element in a case of one model
whose faces have no `cullface`, the second part of a `multipart`, and the first element of a model
whose cube has a `cullface` on each face. `flat/` holds a model of the cube alone, with the cube's
texture on the faces that have no overlay and, on the others, a texture whose each pixel is the
overlay's where the overlay is opaque and the cube's where it is clear. The overlay's pixels are
each clear or opaque, at least one is clear and at least one is opaque and differs from the cube's,
so that a run that kept the first of two faces at one distance would draw `layered/` differently
from `flat/`. An overlay has a face on `up`, `south` or `east` that shows, where the iso view of the
colors site sees it with nothing in front. The Content column gives the content in the game's
notation, its properties in the order of their names.

The images are stand-ins, not drawings of the scene: each is a grid of 9 by 8 gray blocks whose
difference hash a comparison case's Distance column counts, and `top.after` of `one-box` has seeded noise in its first
40 rows, so its stream needs two `IDAT` chunks. A scratch program wrote every PNG and every zip,
and the stored snapshot and registry of `inputs/colors/`, and `ae plan` wrote its plan; the other
text files were written by hand. The counts are the one-box plan's: its scene is 32 by 9 by 32
cells, and the frame's columns, 16 by 9 by 16 of them, are in the one chunk the stored snapshot
read, so `unknown` is 0 and the 6912 cells of the margin in chunks it did not read are
`unknown_margin`. The chest the `before` images draw is their one fallback, and it is at a cell of
the plan, so it is their one plan fallback too. The images of `declared-view` and
`declared-view-no-cells` are not stand-ins: `ae render` drew them with `inputs/assets.zip`, and
`wrong-view-frame` and `undeclared-view` reuse `hall.change.png` of `declared-view`. Their counts
are those runs': the scene of `hall` is 24 by 12 by 24 cells and that of `aerial` 32 by 24 by 32,
and the columns of both are in the chunk the stored snapshot read.

A conformance test of a reader, given `inputs/assets.zip`, expects it to accept each directory case
that breaks `none` and to render over every other case. A conformance test of `ae render` runs each
view and image of the `renders.json` of each directory case that breaks `none` on a copy of the
case's site with the asset archive, and expects the members of each entry but `sha256`, the event
stream and a PNG whose fingerprint is the entry's `sha256` (`R-RNDR-75`):
the fixture's images are stand-ins, and the bytes of an image are a platform's own. It runs `ae render` with each view of the site's plan, `top`, `iso` and
each view its `views.json` holds, and the image `change`, on each other case after copying its
`renders/` into the site's plan, and expects the run to finish and leave a `renders/` that holds the
record of its entry alone and the entry's image when it drew one (`R-RNDR-5`, `R-RNDR-73`). It runs
`ae render` with the view `top` and the image `after` on a copy of the one-box site with each
archive case's archive, and expects the `plan_fallbacks` the case gives.
It runs `ae --json render` with the view `top` and the image `after` on a copy of the one-box site
with each bounds case's archive, and expects a case that breaks `none` to finish and one that
breaks `R-RNDR-52` to emit `started` and then `refused`, with the one finding `AE7003`
`entry_too_large`, and to change no file (`R-RNDR-4`, `R-RNDR-6`, `R-RNDR-7`). It runs each totals
case the same way, in a JVM whose heap holds 512 MiB of entries, and expects a case that breaks
`none` to finish and one that breaks `R-RNDR-53` to be refused in the same way with the cause
`entries_too_large`. It runs `ae render` with the view `iso` and the image `before` on a copy of the
colors site three times for each colors case: with the case's `tinted/` laid over
`inputs/assets.zip`, with its `untinted/` laid over that too, and with only the models of
`untinted/` laid over the first. It expects the first two runs to write the same image and the same
entry but for `assets` (`R-RNDR-68`, `R-RNDR-69`), and, for a case whose row gives a color, the
third to write an image that differs from the first, so the color shows in the scene. It runs
`ae render` with the same view and image on a copy of the colors site twice for each overlays case,
with the case's `layered/` laid over `inputs/assets.zip` and then its `flat/`, and expects the same
image and the same entry but for `assets` (`R-RNDR-70`).

## Run the checks

From `engine/`, run `./gradlew :cli:conformance --tests '*RendersConformanceTest'`.
The suite exercises directory reads and writes, comparisons, archives and their limits,
tinting and overlays. Use these checks to verify the recorded expectations from the files.

- `renders/` holds `renders.json` and the image file of each rendered entry and no other file
  (`R-RNDR-11`), and `renders.json` is canonical JSON that matches its schema (`R-RNDR-12`,
  `R-RNDR-13`), names the site's plan (`R-RNDR-14`) and lists its entries in order (`R-RNDR-15`);
- each entry's `view` is `top`, `iso` or a view the plan's `views.json` holds
  (`R-RNDR-72`). The manifest's `files` names `views.json` when present;
- each rendered entry's `assets` is the fingerprint of `inputs/assets.zip` (`R-RNDR-16`), and its
  `frame`, `unknown`, `unknown_margin`, `fallbacks` and `plan_fallbacks` are computed from the plan,
  the stored snapshot and the asset archive (`R-RNDR-17`, `R-RNDR-24`,
  `R-RNDR-40`, `R-RNDR-27`, `R-RNDR-41`), the frame of a declared view being its `box`;
- each image file is a valid PNG (`R-RNDR-30` to `R-RNDR-34`), and each rendered entry's
  `sha256` is the fingerprint of its bytes (`R-RNDR-75`);
- an entry fails exactly when its view is `top` or `iso` and the plan has no cells (`R-RNDR-36`),
  and a failed entry holds the finding `R-RNDR-37` gives, whose message is the catalog's;
- `findings.txt` lists the findings of the failed entries;
- a comparison case's Matches and Distance agree with `R-RNDR-39`, the difference hash of each side
  being computed from the pixels of its image, and each side follows the rules above that need no
  plan, but for `R-RNDR-31`, since `dimensions-differ` has an image of 800 by 450. Two entries
  match only if their cameras are equal, an entry with no `camera` member being equal to another
  with none (`R-RNDR-82`);
- an entry's `camera`, when it has one, has an `orbit` from 0 to 359, a `tilt` from -90 to 90, a
  `distance` from 1 to 400 and a `shift` of three integers from -30000000 to 30000000, and is not
  the default camera `orbit` 0, `tilt` 0, `distance` 100, `shift` `[0, 0, 0]`, which an entry
  records with no `camera` member (`R-RNDR-76`, `R-RNDR-77`). The image of an entry with a
  `camera` is `<view>.<image>.camera.png`, and the entries are listed in code point order of the
  view, then of the image, then the entry with no `camera` before the one with it (`R-RNDR-79`);
- stone has assets in an archive case's archive exactly when the case breaks
  `none`. To isolate the named rule, check that fixing only that problem gives stone assets;
- a bounds case's archive is a zip file of one entry, and breaks `R-RNDR-52` exactly when a run
  reads the entry and it inflates past the bound. Count the bytes it actually inflates to,
  using the compressed size and offset to locate the entry;
- each entry a run reads from a totals case's archive keeps `R-RNDR-52`, and the archive breaks
  `R-RNDR-53` exactly when those entries together inflate past the bound, counted the same way;
- a colors case's content is in the snapshot at exactly one cell of the plan, has no assets in
  `inputs/assets.zip` and has them with `tinted/` laid over it and with `untinted/`
  laid over that too, and no other content of the snapshot gains or loses assets by either;
- the content's blockstate in `tinted/` selects only models of `tinted/`, every face of each model
  of `tinted/` has the row's `tintindex`. Compare the row's Color with the tint for
  that block and index. A case with a color cites `R-RNDR-68`. One without cites
  `R-RNDR-69`;
- `untinted/` holds each model of `tinted/` and, when the row gives a color, each texture of it, and
  no other file; each of its models is the model of `tinted/` with every `tintindex` removed, and
  each of its textures has the pixels of the texture of `tinted/` with the color multiplied in by
  `R-RNDR-68`;
- an overlays case's content is in the snapshot at exactly one cell of the plan, has no assets in
  `inputs/assets.zip` and has them with `layered/` laid over it and with `flat/`, and no other
  content of the snapshot gains or loses assets by either, and the case cites `R-RNDR-70`;
- the blockstate of the content in `flat/` selects one model of its own directory and that in
  `layered/` is of the form above and selects only models of its own directory; the models of
  `layered/` have two elements between them and the model of `flat/` one, none with a `rotation`,
  all on the same box; every face has a `texture` that is a location and no other member but a
  `cullface` that is a side's name; the game draws the same one of the two elements of `layered/`
  later on every side they share, by the order of `R-RNDR-70`, and that element, the overlay, has
  some of the other's faces and no other, and `flat/` has all of them and no other;
- the overlay of a case has a face on `up`, `south` or `east` with an opaque pixel that differs from
  the cube's, and no cell of the snapshot but air at or past the case's cell on each axis and past
  it on the axis of that face, which is where a ray from that face toward the iso eye can pass;
- each texture of `flat/` that a face of the cube names has the pixels of the cube's texture of that
  face in `layered/`, with the overlay's pixel in place of each where the overlay of that face is
  opaque, and the overlay's texture has as many pixels across and down as the cube's, every pixel
  clear (alpha 0) or opaque (alpha 255), at least one of each, and at least one opaque pixel that
  differs from the cube's;
- the directory breaks exactly the requirement its row gives, and no other.

See the [render command cases](../render/README.md) for CLI inputs and output.
The biome-specific color comparisons run with
`./gradlew :cli:conformance --tests '*BiomeColorsConformanceTest'`.

## Directories

| Case | Breaks | Site | Requirements | What it shows |
|---|---|---|---|---|
| `one-box` | none | `plan-directory/one-box` | `R-RNDR-1`, `R-RNDR-2`, `R-RNDR-3`, `R-RNDR-5`, `R-RNDR-7`, `R-RNDR-8`, `R-RNDR-9`, `R-RNDR-11`, `R-RNDR-12`, `R-RNDR-13`, `R-RNDR-14`, `R-RNDR-15`, `R-RNDR-16`, `R-RNDR-17`, `R-RNDR-18`, `R-RNDR-19`, `R-RNDR-20`, `R-RNDR-21`, `R-RNDR-22`, `R-RNDR-23`, `R-RNDR-24`, `R-RNDR-25`, `R-RNDR-26`, `R-RNDR-27`, `R-RNDR-28`, `R-RNDR-29`, `R-RNDR-30`, `R-RNDR-31`, `R-RNDR-32`, `R-RNDR-33`, `R-RNDR-34`, `R-RNDR-35`, `R-RNDR-40`, `R-RNDR-41`, `R-RNDR-42`, `R-RNDR-67`, `R-RNDR-74`, `R-RNDR-75` | Every view and image of the one-box plan, each run writing its files by scratch name and atomic move: the frame is the floor at y 0, whose columns the stored snapshot read and whose margin it read only in part, the chest is the `before` images' one fallback and one plan fallback, and the stone that replaces it has assets |
| `no-cells` | none | `renders/inputs/unchanged` | `R-RNDR-8`, `R-RNDR-10`, `R-RNDR-11`, `R-RNDR-12`, `R-RNDR-13`, `R-RNDR-14`, `R-RNDR-15`, `R-RNDR-36`, `R-RNDR-37` | A plan with no cells has no frame, so each view fails, keeps its `AE7001` finding and writes no image |
| `declared-view` | none | `plan-directory/views` | `R-RNDR-1`, `R-RNDR-11`, `R-RNDR-15`, `R-RNDR-16`, `R-RNDR-17`, `R-RNDR-24`, `R-RNDR-27`, `R-RNDR-40`, `R-RNDR-41`, `R-RNDR-71`, `R-RNDR-72` | Every image of the two views the plan declares: `hall` looks `iso` at a box smaller than the plan's cells and `aerial` looks `top` at the whole bounds, each framed by its box, with entries in code point order of their views |
| `declared-view-no-cells` | none | `renders/inputs/unchanged-view` | `R-RNDR-17`, `R-RNDR-36`, `R-RNDR-71`, `R-RNDR-72` | A plan without cells still draws the view it declares, framed by its box, since only `top` and `iso` fail for want of cells |
| `stray-file` | `R-RNDR-11` | `plan-directory/one-box` | `R-RNDR-5`, `R-RNDR-73`, `R-RNDR-11` | A note a person left beside the images, which is no file of `renders/` |
| `missing-image` | `R-RNDR-11` | `plan-directory/one-box` | `R-RNDR-5`, `R-RNDR-73`, `R-RNDR-11` | A rendered entry whose image file is gone |
| `not-canonical` | `R-RNDR-12` | `renders/inputs/unchanged` | `R-RNDR-5`, `R-RNDR-73`, `R-RNDR-12` | The `no-cells` record of `top` written with spaces and line breaks |
| `unknown-member` | `R-RNDR-13` | `renders/inputs/unchanged` | `R-RNDR-5`, `R-RNDR-73`, `R-RNDR-13` | A failed entry with a `seconds` member, which would put a clock into the record |
| `wrong-plan-id` | `R-RNDR-14` | `renders/inputs/unchanged` | `R-RNDR-5`, `R-RNDR-73`, `R-RNDR-14` | The record names the one-box plan but sits in another plan's directory |
| `out-of-order` | `R-RNDR-15` | `renders/inputs/unchanged` | `R-RNDR-5`, `R-RNDR-73`, `R-RNDR-15` | The entries of `top` and `iso` in the order the runs made them |
| `duplicate-entry` | `R-RNDR-15` | `renders/inputs/unchanged` | `R-RNDR-5`, `R-RNDR-73`, `R-RNDR-15` | Two entries of one view and image, as two runs would leave them if a run appended its entry instead of replacing it |
| `wrong-assets` | `R-RNDR-16` | `plan-directory/one-box` | `R-RNDR-5`, `R-RNDR-73`, `R-RNDR-16` | `assets` is the fingerprint of an empty archive, not of the one the run reads, as an earlier run with another archive would leave it |
| `wrong-frame` | `R-RNDR-17` | `plan-directory/one-box` | `R-RNDR-5`, `R-RNDR-73`, `R-RNDR-17` | A frame one layer taller than the plan's cells |
| `wrong-view-frame` | `R-RNDR-17` | `plan-directory/views` | `R-RNDR-5`, `R-RNDR-73`, `R-RNDR-17` | The declared view `hall` framed by the plan's cells instead of its box, as a run that treated it as `iso` would |
| `undeclared-view` | `R-RNDR-72` | `plan-directory/one-box` | `R-RNDR-5`, `R-RNDR-73`, `R-RNDR-71`, `R-RNDR-72` | An entry of `hall`, a view of another plan, in a plan whose design declares no view |
| `failed-declared-view` | `R-RNDR-36` | `renders/inputs/unchanged-view` | `R-RNDR-5`, `R-RNDR-73`, `R-RNDR-36` | The declared view `ground` failed for want of cells, though its box gives it a frame |
| `wrong-unknown` | `R-RNDR-24` | `plan-directory/one-box` | `R-RNDR-5`, `R-RNDR-73`, `R-RNDR-24` | `unknown` is 6912, as if it counted the margin's unread cells with the frame's columns |
| `wrong-unknown-margin` | `R-RNDR-40` | `plan-directory/one-box` | `R-RNDR-5`, `R-RNDR-73`, `R-RNDR-40` | `unknown_margin` is 0, as if the chunks the stored snapshot did not read were air |
| `wrong-fallbacks` | `R-RNDR-27` | `plan-directory/one-box` | `R-RNDR-5`, `R-RNDR-73`, `R-RNDR-27` | The `before` image counts 6913 fallbacks, as if the cells given no content were fallbacks with the chest |
| `wrong-plan-fallbacks` | `R-RNDR-41` | `plan-directory/one-box` | `R-RNDR-5`, `R-RNDR-73`, `R-RNDR-41` | The `before` image counts no plan fallback, though the chest it draws as a fallback is at a cell of the plan |
| `wrong-image-hash` | `R-RNDR-75` | `plan-directory/one-box` | `R-RNDR-5`, `R-RNDR-73`, `R-RNDR-75` | `sha256` is the fingerprint of the `top.after` image of `one-box`, not of the image file beside it, as the record of one run is left beside the image another run moved in |
| `png-chunk` | `R-RNDR-30` | `plan-directory/one-box` | `R-RNDR-5`, `R-RNDR-73`, `R-RNDR-30` | The image has a `tEXt` chunk after `IHDR` |
| `png-dimensions` | `R-RNDR-31` | `plan-directory/one-box` | `R-RNDR-5`, `R-RNDR-73`, `R-RNDR-31` | The image is 800 by 450 |
| `png-idat-size` | `R-RNDR-32` | `plan-directory/one-box` | `R-RNDR-5`, `R-RNDR-73`, `R-RNDR-32` | The stream is split into `IDAT` chunks of 8,192 bytes |
| `png-zlib` | `R-RNDR-33` | `plan-directory/one-box` | `R-RNDR-5`, `R-RNDR-73`, `R-RNDR-33` | The stream was written at level 6, so its header is `78 9c` |
| `png-filter` | `R-RNDR-34` | `plan-directory/one-box` | `R-RNDR-5`, `R-RNDR-73`, `R-RNDR-34` | The top row uses filter type 1, which gives the same pixels but other bytes |
| `failed-with-cells` | `R-RNDR-36` | `plan-directory/one-box` | `R-RNDR-5`, `R-RNDR-73`, `R-RNDR-36` | A failed view of a plan that has cells |
| `rendered-without-cells` | `R-RNDR-36` | `renders/inputs/unchanged` | `R-RNDR-5`, `R-RNDR-73`, `R-RNDR-36` | A rendered entry of a plan without cells, framed by the box its design asked for |
| `wrong-finding` | `R-RNDR-37` | `renders/inputs/unchanged` | `R-RNDR-5`, `R-RNDR-73`, `R-RNDR-37` | The failed entry of `top` names the view `iso` |
| `camera-view` | none | `plan-directory/one-box` | `R-RNDR-11`, `R-RNDR-13`, `R-RNDR-15`, `R-RNDR-76`, `R-RNDR-77`, `R-RNDR-79`, `R-RNDR-80` | The default image of `iso` `after` and the image of a moved camera of the same view and image, each in its own slot, with the camera entry listed after the default one |
| `default-camera` | `R-RNDR-13` | `plan-directory/one-box` | `R-RNDR-5`, `R-RNDR-73`, `R-RNDR-13`, `R-RNDR-77`, `R-RNDR-79` | A camera entry whose `camera` is the default camera, which an entry in the default slot has no member for, so one camera has one representation |
| `camera-out-of-range` | `R-RNDR-13` | `plan-directory/one-box` | `R-RNDR-5`, `R-RNDR-73`, `R-RNDR-13`, `R-RNDR-76`, `R-RNDR-79` | A camera entry whose `orbit` is 360, one past the range |
| `camera-before-default` | `R-RNDR-15` | `plan-directory/one-box` | `R-RNDR-5`, `R-RNDR-73`, `R-RNDR-15`, `R-RNDR-79` | The camera entry of `iso` `after` listed before the default entry of the same view and image |
| `duplicate-camera-entry` | `R-RNDR-15` | `plan-directory/one-box` | `R-RNDR-5`, `R-RNDR-73`, `R-RNDR-15`, `R-RNDR-79` | Two camera entries of one view and image, as a run would leave them if it appended its entry instead of replacing the one in the camera slot |
| `camera-missing-image` | `R-RNDR-11` | `plan-directory/one-box` | `R-RNDR-5`, `R-RNDR-73`, `R-RNDR-11`, `R-RNDR-79` | A camera entry whose `iso.after.camera.png` is gone |

## Comparisons

| Case | Matches | Distance | Requirements | What it shows |
|---|---|---|---|---|
| `same-hash-other-bytes` | yes | 0 | `R-RNDR-39` | Every 997th pixel of `b` is one brighter, as another zlib or rounding could leave it, and the hashes are equal |
| `three-bits` | yes | 3 | `R-RNDR-39` | The hashes differ in 3 bits |
| `four-bits` | yes | 4 | `R-RNDR-39` | The hashes differ in 4 bits, the most that match |
| `five-bits` | no | 5 | `R-RNDR-39` | The hashes differ in 5 bits, one too many |
| `view-differs` | no | 0 | `R-RNDR-39` | Equal hashes of the views `top` and `iso`, which are other poses |
| `frame-differs` | no | 0 | `R-RNDR-39` | Equal hashes of one view framing two boxes |
| `fallbacks-differ` | no | 0 | `R-RNDR-39` | Equal hashes, but one platform drew a cell as a fallback that the other drew from assets |
| `dimensions-differ` | no | 0 | `R-RNDR-39` | Equal hashes of a 1600 by 900 and an 800 by 450 image |
| `camera-differs` | no | 0 | `R-RNDR-39`, `R-RNDR-82` | Equal hashes of the default pose and of a moved camera of one view, which are other poses |

## Archives

| Case | Breaks | Requirements | What it shows |
|---|---|---|---|
| `when-empty` | `R-RNDR-43` | `R-RNDR-41`, `R-RNDR-43` | The one part's `when` is `{}` |
| `when-item-empty` | `R-RNDR-43` | `R-RNDR-41`, `R-RNDR-43` | An `OR` whose first item is met and whose second is `{}`, which the game reads all the same |
| `when-unselected-item-empty` | `R-RNDR-43` | `R-RNDR-41`, `R-RNDR-43` | An `AND` whose first item, `{"OR":[]}`, is not met and whose second is `{}`, in a part that is not selected beside one with no `when` |
| `when-not-object` | `R-RNDR-44` | `R-RNDR-41`, `R-RNDR-44` | A part that is not selected has the `when` `"facing=north"`, written as a variant's name |
| `when-item-not-object` | `R-RNDR-44` | `R-RNDR-41`, `R-RNDR-44` | An `OR` whose first item is met and whose second is `1` |
| `when-or-not-array` | `R-RNDR-45` | `R-RNDR-41`, `R-RNDR-45` | A part that is not selected has an `OR` whose value is an object, not an array |
| `when-and-not-array` | `R-RNDR-45` | `R-RNDR-41`, `R-RNDR-45` | An item of an `OR`, in a part that is not selected, is an `AND` whose value is a string |
| `when-forms-the-game-reads` | none | `R-RNDR-41`, `R-RNDR-43`, `R-RNDR-44`, `R-RNDR-45` | `{"AND":[]}` is met, `{"OR":[]}` is not, and an `OR` of `{"OR":[]}` and an `AND` of it is not met, each a form the game reads |
| `x-not-a-right-angle` | `R-RNDR-46` | `R-RNDR-41`, `R-RNDR-46` | The variant's `x` is `45` |
| `y-at-the-end-of-the-range` | `R-RNDR-46` | `R-RNDR-41`, `R-RNDR-46` | The variant's `y` is `2147483647`, an integer but no multiple of 90 |
| `right-angles` | none | `R-RNDR-41`, `R-RNDR-46` | The variant's `x` is `-90` and its `y` is `4.5e2`, multiples of 90 below 0 and past 360 |
| `turn-of-a-variant-not-selected` | `R-RNDR-46` | `R-RNDR-41`, `R-RNDR-46` | The member `lit=true`, which stone's properties do not hold, has an `x` of `45` |
| `turn-of-a-later-item` | `R-RNDR-46` | `R-RNDR-41`, `R-RNDR-46` | The second item of the selected array, which a run does not take, has a `y` of `45` |
| `turn-of-a-part-not-selected` | `R-RNDR-46` | `R-RNDR-41`, `R-RNDR-46` | The `apply` of a part whose `when` is `{"OR":[]}` has an `x` of `45` |
| `right-angles-not-selected` | none | `R-RNDR-41`, `R-RNDR-46` | The second item of the selected array has an `x` of `90` and the member `lit=true` a `y` of `-270` |
| `face-unknown` | `R-RNDR-47` | `R-RNDR-41`, `R-RNDR-47` | An element has the faces `up` and `top` |
| `face-upper-case` | `R-RNDR-47` | `R-RNDR-41`, `R-RNDR-47` | An element has the faces `down` and `UP`, since the game compares the names exactly |
| `faces-empty` | `R-RNDR-48` | `R-RNDR-41`, `R-RNDR-48` | The second of two elements has the `faces` `{}` |
| `faces-named-for-directions` | none | `R-RNDR-41`, `R-RNDR-47`, `R-RNDR-48` | One element has all six faces and another only `up` |
| `axis-unknown` | `R-RNDR-49` | `R-RNDR-41`, `R-RNDR-49` | An element turns about the `axis` `"w"` |
| `angle-unknown` | `R-RNDR-50` | `R-RNDR-41`, `R-RNDR-50` | An element turns by the `angle` `30` |
| `angle-off-by-a-little` | `R-RNDR-50` | `R-RNDR-41`, `R-RNDR-50` | An element turns by `22.5000001`, which the game reads as the `float` 22.5 and a run does not |
| `rotations-the-game-reads` | none | `R-RNDR-41`, `R-RNDR-49`, `R-RNDR-50` | Elements turn about `X` by `-2.25e1`, `Y` by `45`, `z` by `-45.0` and `x` by `-0` |
| `parent-missing` | none | `R-RNDR-41`, `R-RNDR-54` | `block/stone` names the parent `block/absent`, which the archive does not hold, and defines its own elements and textures |
| `parent-not-json` | none | `R-RNDR-41`, `R-RNDR-54` | The parent of `block/stone`, which defines its own elements and textures, is a file cut off inside an object |
| `parent-element-unreadable` | none | `R-RNDR-41`, `R-RNDR-54` | The parent of `block/stone`, which defines its own elements and textures, has an element whose `to` is two numbers |
| `texture-above-a-broken-parent` | `R-RNDR-54` | `R-RNDR-41`, `R-RNDR-54` | The face of `block/stone` needs `#all`, which only `block/above` defines, above a parent with an element whose `to` is two numbers |
| `texture-of-a-broken-parent` | `R-RNDR-54` | `R-RNDR-41`, `R-RNDR-54` | The face of `block/stone` needs `#all`, which only its parent defines, and the parent has an element whose `to` is two numbers, though the elements drawn are `block/stone`'s own |
| `elements-of-the-missing-model` | none | `R-RNDR-41`, `R-RNDR-54` | `block/stone` has no elements and a parent the archive does not hold, so it draws the missing model's, whose `#missingno` its own entry `missingno` resolves |
| `parent-builtin-unknown` | none | `R-RNDR-41`, `R-RNDR-54` | `block/stone` has no elements and the parent `builtin/foo`, which the game does not build in, so it draws the missing model's, whose `#missingno` its own entry `missingno` resolves |
| `parent-empty` | none | `R-RNDR-41`, `R-RNDR-54` | `block/stone`, which defines its own elements and textures, has the `parent` `""`, which is no parent, so the chain does not reach the archive's model of the empty path, `minecraft:`, whose `parent` `""` would name it twice |
| `parent-empty-without-elements` | `R-RNDR-54` | `R-RNDR-41`, `R-RNDR-54` | `block/stone` has no elements and the `parent` `""`, which is no parent, so it has none: the chain neither reaches the archive's model of the empty path, a cube drawn with `#all`, nor ends at the missing model, whose `#missingno` its own entry `missingno` would resolve |
| `parent-whose-parent-is-a-number` | none | `R-RNDR-41`, `R-RNDR-54` | `block/stone` has no elements and the parent `block/broken`, whose own `parent` is `7`, so `block/broken` is not readable and it draws the missing model's elements, whose `#missingno` its own entry `missingno` resolves |
| `parent-ambient-occlusion-object` | `R-RNDR-54` | `R-RNDR-41`, `R-RNDR-54` | The face of `block/stone` needs `#all`, which only its parent defines, and the parent's `ambientocclusion` is `{}` |
| `parent-display-not-object` | `R-RNDR-54` | `R-RNDR-41`, `R-RNDR-54` | The face of `block/stone` needs `#all`, which only its parent defines, and the parent's `display` is `5` |
| `parent-display-context-not-object` | `R-RNDR-54` | `R-RNDR-41`, `R-RNDR-54` | The face of `block/stone` needs `#all`, which only its parent defines, and the parent's `display` is `{"gui":5}` |
| `parent-display-rotation-of-two` | `R-RNDR-54` | `R-RNDR-41`, `R-RNDR-54` | The face of `block/stone` needs `#all`, which only its parent defines, and the `rotation` of the parent's `gui` is two numbers |
| `parent-overrides-not-array` | `R-RNDR-54` | `R-RNDR-41`, `R-RNDR-54` | The face of `block/stone` needs `#all`, which only its parent defines, and the parent's `overrides` is `{}` |
| `parent-override-without-predicate` | `R-RNDR-54` | `R-RNDR-41`, `R-RNDR-54` | The face of `block/stone` needs `#all`, which only its parent defines, and the parent has an override with a `model` and no `predicate` |
| `parent-override-without-model` | `R-RNDR-54` | `R-RNDR-41`, `R-RNDR-54` | The face of `block/stone` needs `#all`, which only its parent defines, and the parent has an override with a `predicate` and no `model` |
| `parent-predicate-value-string` | `R-RNDR-54` | `R-RNDR-41`, `R-RNDR-54` | The face of `block/stone` needs `#all`, which only its parent defines, and a `predicate` of the parent has the value `"1"` |
| `parent-shade-string` | `R-RNDR-54` | `R-RNDR-41`, `R-RNDR-54` | The face of `block/stone` needs `#all`, which only its parent defines, and the parent has an element whose `shade` is `"yes"` |
| `shapes-the-game-reads` | none | `R-RNDR-41`, `R-RNDR-54` | `block/stone` has the `ambientocclusion` `"no"`, a `display` with a `null` context, an empty one, one with a member the game ignores and a `translation` it clamps, a member of `display` the game ignores, and an element whose `shade` is `false` |
| `texture-entry-object` | `R-RNDR-62` | `R-RNDR-41`, `R-RNDR-62` | `block/stone` has the texture entry `"side":{}`, which no face reaches |
| `texture-entry-of-two-items` | `R-RNDR-62` | `R-RNDR-41`, `R-RNDR-62` | `block/stone` has the texture entry `"side":["minecraft:block/stone","#all"]`, an array of two items, which has no text though its first item would be a resource location |
| `texture-entry-empty` | `R-RNDR-62` | `R-RNDR-41`, `R-RNDR-62` | `block/stone` has the texture entry `"side":""`, which no face reaches |
| `texture-entry-exponent-upper-case` | `R-RNDR-62` | `R-RNDR-41`, `R-RNDR-62` | `block/stone` has the texture entry `"side":1E2`, whose text has a capital letter |
| `texture-entry-of-a-parent-upper-case` | `R-RNDR-62` | `R-RNDR-41`, `R-RNDR-54`, `R-RNDR-62` | The face of `block/stone` needs `#all`, which only its parent defines, and the parent has the texture entry `"side":"minecraft:block/Upper"` |
| `texture-entries-the-game-reads` | none | `R-RNDR-41`, `R-RNDR-62` | `block/stone` has the texture entries `5`, `true`, `["block/stone"]`, `[["#all"]]`, `"#"`, `":block/x"`, `"mymod:"`, `1e2` and `"z9:z9/z9"` beside `all` |
| `face-rotation-not-a-right-angle` | `R-RNDR-63` | `R-RNDR-41`, `R-RNDR-63` | A face has the `rotation` `45` |
| `face-rotation-below-zero` | `R-RNDR-63` | `R-RNDR-41`, `R-RNDR-63` | A face has the `rotation` `-90`, a right angle the game does not read for a face |
| `face-rotation-of-a-parent-past-one-turn` | `R-RNDR-63` | `R-RNDR-41`, `R-RNDR-54`, `R-RNDR-63` | The face of `block/stone` needs `#all`, which only its parent defines, and the parent has a face whose `rotation` is `360`, though the elements drawn are `block/stone`'s own |
| `face-rotations-the-game-reads` | none | `R-RNDR-41`, `R-RNDR-63` | Faces have the `rotation` `9e1`, `180`, `270.0` and `-0` |
| `corner-past-the-bound` | `R-RNDR-64` | `R-RNDR-41`, `R-RNDR-64` | An element's `to` is `[16,33,16]` |
| `corner-just-past-the-bound` | `R-RNDR-64` | `R-RNDR-41`, `R-RNDR-64` | An element's `to` is `[16,32.0000001,16]`, which the game reads as the `float` 32 and a run does not |
| `corner-of-a-parent-below-the-bound` | `R-RNDR-64` | `R-RNDR-41`, `R-RNDR-54`, `R-RNDR-64` | The face of `block/stone` needs `#all`, which only its parent defines, and the parent has an element whose `from` is `[-16.5,0,0]`, though the elements drawn are `block/stone`'s own |
| `corners-at-the-bounds` | none | `R-RNDR-41`, `R-RNDR-64` | An element goes from `[-1.6e1,-16,-16.0]` to `[32,3.2e1,32]` |
| `gui-light-upper-case` | `R-RNDR-65` | `R-RNDR-41`, `R-RNDR-65` | `block/stone` has the `gui_light` `"FRONT"`, since the game compares it exactly |
| `gui-light-of-a-parent-unknown` | `R-RNDR-65` | `R-RNDR-41`, `R-RNDR-54`, `R-RNDR-65` | The face of `block/stone` needs `#all`, which only its parent defines, and the parent has the `gui_light` `"x"` |
| `gui-light-front` | none | `R-RNDR-41`, `R-RNDR-65` | `block/stone` has the `gui_light` `"front"`, the other value to the `"side"` of the archive's own `block/block` |
| `parent-upper-case` | `R-RNDR-66` | `R-RNDR-41`, `R-RNDR-54`, `R-RNDR-66` | `block/stone`, which defines its own elements and textures, names the parent `minecraft:block/Absent`, which the archive does not hold either |
| `parent-of-a-parent-not-a-location` | `R-RNDR-66` | `R-RNDR-41`, `R-RNDR-54`, `R-RNDR-66` | The face of `block/stone` needs `#all`, which only its parent defines, and the parent names the parent `a:b:c` |
| `override-model-upper-case` | `R-RNDR-66` | `R-RNDR-41`, `R-RNDR-66` | `block/stone` has an override whose `model` is `block/Upper` |
| `predicate-of-a-parent-upper-case` | `R-RNDR-66` | `R-RNDR-41`, `R-RNDR-54`, `R-RNDR-66` | The face of `block/stone` needs `#all`, which only its parent defines, and an override of the parent has a `predicate` named `Up` |
| `overrides-the-game-reads` | none | `R-RNDR-41`, `R-RNDR-66` | `block/stone` has overrides whose `model` is `5`, `""` and `true`, with `predicate`s named `""`, `":"` and `mymod:pull` |

## Bounds

| Case | Breaks | Requirements | What it shows |
|---|---|---|---|
| `at-the-bound` | none | `R-RNDR-51`, `R-RNDR-52` | A texture no model names inflates to exactly 67,108,864 bytes, which a run reads |
| `past-the-bound` | `R-RNDR-52` | `R-RNDR-4`, `R-RNDR-6`, `R-RNDR-7`, `R-RNDR-51`, `R-RNDR-52` | The same texture inflates to one byte more, so the run refuses after `started` |
| `recorded-size-understated` | `R-RNDR-52` | `R-RNDR-4`, `R-RNDR-6`, `R-RNDR-7`, `R-RNDR-52` | The texture of `past-the-bound`, whose central directory and data descriptor record a size of 1 byte |
| `not-read-past-the-bound` | none | `R-RNDR-51`, `R-RNDR-52` | `assets/minecraft/lang/en_us.json` inflates past the bound, but a run does not read it |

## Totals

| Case | Breaks | Requirements | What it shows |
|---|---|---|---|
| `at-the-total` | none | `R-RNDR-51`, `R-RNDR-53` | Sixteen textures no model names inflate to exactly 536,870,912 bytes together, which a run reads |
| `past-the-total` | `R-RNDR-53` | `R-RNDR-4`, `R-RNDR-6`, `R-RNDR-7`, `R-RNDR-51`, `R-RNDR-53` | The same textures and a model of one byte inflate to one byte more, so the run refuses after `started` |
| `recorded-sizes-understated` | `R-RNDR-53` | `R-RNDR-4`, `R-RNDR-6`, `R-RNDR-7`, `R-RNDR-53` | The entries of `past-the-total`, whose central directory and data descriptors record a size of 1 byte each |
| `not-read-past-the-total` | none | `R-RNDR-51`, `R-RNDR-53` | `assets/minecraft/lang/en_us.json` of 33,554,432 bytes, which a run does not read, and after it the textures of `at-the-total` |

## Colors

| Case | Content | Tintindex | Color | Requirements | What it shows |
|---|---|---|---|---|---|
| `grass-block` | `minecraft:grass_block[snowy=false]` | 0 | `91BD59` | `R-RNDR-68` | A grass block takes the plains grass color, on its top and on its sides, under the light of each side |
| `grass-block-any-other-tintindex` | `minecraft:grass_block[snowy=false]` | 7 | `91BD59` | `R-RNDR-68` | A `tintindex` other than -1 selects no other color |
| `grass-block-tintindex-minus-one` | `minecraft:grass_block[snowy=false]` | -1 | none | `R-RNDR-69` | A face whose `tintindex` is -1 takes no color, though the block has one |
| `oak-leaves` | `minecraft:oak_leaves[distance=7,persistent=false,waterlogged=false]` | 0 | `77AB2F` | `R-RNDR-68` | Oak leaves take the plains foliage color |
| `spruce-leaves` | `minecraft:spruce_leaves[distance=7,persistent=false,waterlogged=false]` | 0 | `619961` | `R-RNDR-68` | Spruce leaves take their own color, whatever the biome |
| `birch-leaves` | `minecraft:birch_leaves[distance=7,persistent=false,waterlogged=false]` | 0 | `80A755` | `R-RNDR-68` | Birch leaves take their own color, whatever the biome |
| `water` | `minecraft:water[level=0]` | 0 | `3F76E4` | `R-RNDR-68` | Water with a model that draws it takes the plains water color |
| `redstone-wire-powered` | `minecraft:redstone_wire[east=side,north=none,power=15,south=none,west=side]` | 0 | `FF3200` | `R-RNDR-68` | Redstone wire takes the color of its `power` 15 |
| `redstone-wire-unpowered` | `minecraft:redstone_wire[east=side,north=none,power=0,south=none,west=side]` | 0 | `4C0000` | `R-RNDR-68` | Redstone wire takes the color of its `power` 0 |
| `pumpkin-stem` | `minecraft:pumpkin_stem[age=3]` | 0 | `60E70C` | `R-RNDR-68` | A stem takes the color of its `age` 3 |
| `attached-melon-stem` | `minecraft:attached_melon_stem[facing=north]` | 0 | `E0C71C` | `R-RNDR-68` | An attached stem takes the one color of a stem attached |
| `lily-pad` | `minecraft:lily_pad` | 0 | `208030` | `R-RNDR-68` | A lily pad takes its own color |
| `pink-petals-first-tintindex` | `minecraft:pink_petals[facing=north,flower_amount=1]` | 0 | none | `R-RNDR-69` | Pink petals take no color at `tintindex` 0, though they have one at every other |
| `pink-petals-second-tintindex` | `minecraft:pink_petals[facing=north,flower_amount=1]` | 1 | `91BD59` | `R-RNDR-68` | Pink petals take the plains grass color at `tintindex` 1, which the game's models give the faces of their stems |
| `block-without-a-color` | `minecraft:dirt` | 0 | none | `R-RNDR-69` | A block the table does not name takes no color, though its faces have a `tintindex` |

## Overlays

| Case | Content | Requirements | What it shows |
|---|---|---|---|
| `grass-block-side-overlay` | `minecraft:grass_block[snowy=false]` | `R-RNDR-70` | A cube and a second element of one model on its planes with a partly clear overlay on the sides draw as the cube alone whose side texture is the overlay over the cube, so the later face shows and the earlier shows through its clear pixels |
| `grass-block-multipart-overlay` | `minecraft:grass_block[snowy=false]` | `R-RNDR-70` | The same, with the cube and the overlay the models of the two parts of a `multipart`, each face with the `cullface` of its side, so the face of the later part shows |
| `grass-block-cullface-overlay` | `minecraft:grass_block[snowy=false]` | `R-RNDR-70` | The same, with the overlay the first element of one model and no `cullface` on its faces, and the cube the second with a `cullface` on each face, so the face with no `cullface` is drawn after the cube's and shows |
