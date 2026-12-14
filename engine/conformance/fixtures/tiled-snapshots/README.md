# Tiled snapshots fixtures

These conformance fixtures cover tiled snapshots. A case states one of five things
and its expected result: a list of regions cut into tiles, a fetch of tiles from the
stream of a streamed fetch, a site and the snapshots selected in it, a script of
editor compiles, or a prune. The files a site holds are in the pool, a directory of real stored
snapshots, manifests, journals and plans, and a case names the ones its site has. Every file here is
exact bytes, so `.gitattributes` turns off line-ending conversion for the directory.

A frame of a mod of protocol 0.2.0 holds `biomes` on every `ok` chunk, and a fetch refuses a frame
that does not (`R-STREAM-21`), so the frame of every fetch case holds them, and so does every tile a
fetch case stores. Those cases fetch the End, so that the journal a case writes is named by a request
that no other case's journal shares. The snapshots the other cases use (a site that is selected, a
prune, a script of compiles) are files stored before biomes existed, which a stored file may lack
(`R-BIOME-12`), and hold none. The `tiledSnapshotsFixtures` task reads each frame of a fetch case as
`R-STREAM-21` does, by its canonical form, the frame schema, and then its chunks and biomes, and
works out from that reading what the fetch stores and which finding it ends with, so a case whose
files say another thing fails. It reads a stored tile as the reader of stored snapshots does, with
the rule of `R-BIOME-12`, so a tile whose biomes break the rules is not reused.

## Layout

The directory `pool/` holds the files cases use, so that a file is written once:

| Entry | Holds |
|---|---|
| `pool/snapshots/<name>.json` | A stored snapshot, a tile or an untiled snapshot, named by its digest. `tampered-tpp.json`, `tampered-box.json` and `tampered-end-fb.json` are files whose bytes were changed after they were stored, the second one with another box than the tile's, and `notes.json` is a file whose name is no digest |
| `pool/manifests/<name>.json` | A manifest, named by its digest, except `bbbb...bbbb.json`, whose name is not the digest of its bytes |
| `pool/fetches/<name>.json` | A journal, named by the digest of its request, except `dddd...dddd.json`, which is not a journal, and `earlier-0-16-end.json` and `stopped-at-last-end.json`, journals that a case puts in a site under the digest of its request |
| `pool/plans/<name>/manifest.json` | The `manifest.json` of a plan, with the `info.snapshot` it names, which is all prune reads of a plan. `p-5555...` is JSON and not canonical JSON, `p-6666...` to `p-9999...` name no digest, the last one a digest in capitals, and `publish0.tmp` and `publish1.tmp` are the scratch directories of two killed `ae plan` runs, the first with a `manifest.json` that is whole and names a tile, the second with one cut short |

Every other directory is a case. A case is a directory holding `case.txt`, which says what it shows
and cites the requirements it verifies, `expected.txt`, `findings.txt` when the case has findings,
and the files of its kind:

| Kind | Files | Expected |
|---|---|---|
| Regions | `regions.txt` | The tiles in key order, their totals, the request, and the coverage of the design cells |
| Fetch | `regions.txt`, `frames.txt`, and `site.txt` when the site holds files before the fetch | What the fetch asks for, reuses, stores and writes |
| Site | `site.txt`, `select.txt`, and `cells.txt` when the case reads cells | For each selector, what it selects, the view and the cells |
| Compiles | `events.txt` | One line for each compile |
| Prune | `site.txt`, `prune.txt` | The files prune removes in order |

A line of `site.txt` is `snapshot`, `manifest` or `journal`, the name the site gives the file and,
when the pool file has another name, that name, or `plan` and the name of an entry of `.ae/plans/`,
or `dimension` and the dimension of the site. A site of a prune case may also say `link` and
`snapshots`, `manifests` or `fetches`, once each, which makes that directory of `.ae/` a symbolic
link to a directory of its own, where the files the site names for it are laid. A site that a fetch starts
from lists the files before it, and may hold the line `server not_listed`, for a server whose entry
in `servers.json` does not list the site, and the line `protocol` with the version the mod speaks;
without them the server lists the site and the mod speaks 0.2.0. Every fetch runs with
`--servers servers.json --server main`. A line of `regions.txt` is `dimension` and a resource location (the
Overworld when absent), `region` and a value of `--region`, `option` and a box option of the
single-box form with its value, `design` and the x and z of a cell the design sets, `resume` alone,
or `summary` alone, which leaves the tiles out of the expected file. A case of regions alone may hold several groups of lines, separated by a
line of three hyphens, and its expected files separate their answers the same way. A line of
`frames.txt` is `frame` and the name of a pool snapshot whose bytes are the line of a frame, in the
order the frames arrive, and as its last line `end complete`, `end complete open` (a response that
stays open after the end frame), `end failed fault` or `end failed stopped` for the end frame the
mod sent, which is absent for a stream that has none, as after a closed connection; or
the one line `none` when the fetch sends no stream request. A line of `select.txt` is a selector, and a line of
`cells.txt` is `x,y,z`. A line of `events.txt` puts a file (`snapshot name stamp` or
`manifest name stamp tile,tile`), changes its stamp (`touch name stamp`), removes it (`remove name`)
or compiles (`compile selector`), where a name is shortened to a few hexadecimal digits that stand
for a digest and a stamp stands for the size and modification time of the file. A line of
`prune.txt` is `keep` and a selector, `abandon-fetches`, `dry-run`, or the one line `plain` for no
option, and `lock held prune`, `lock held fetch` or `lock held plan` for a lock that another
running prune, a fetch or a plan holds when the prune starts.

The expected file of each kind:

| Kind | Lines |
|---|---|
| Regions | `tiles` and a count, one tile as `cx,cz,count_x,count_z` for each, `chunks`, `largest` (the most chunks of a tile), `request` and the digest of the stream request that names every tile as a box, then for a design `design`, `unknown` (cells in no tile) and `margin gaps` (cells with a cell in no tile within 16 steps), or `refused` alone |
| Fetch | `info` for the `GET /v1/info` the fetch sends, then `ask` and a count and the tiles asked for, `reused` and a count and the tiles reused, `result` (`complete` or `failed`), `snapshot` and a digest for each tile stored, `manifest` and its digest when written, `journal` and its name when left, and `journal removed` and its name when the fetch removed one; or `info` and `refused` for a mod whose protocol is refused, or `refused` alone for a fetch refused before it sends a request, for a server that does not list the site or a journal that cannot be read |
| Site | For each selector `select`, then `selected manifest` or `selected snapshot` and a digest, `tick`, `tiles` for a manifest, `chunks`, `other dimension` when the site has another dimension, `view` and its fingerprint, and `cell` and its content, or `refused` and `candidates`; then `views agree` or `views differ` when two were selected |
| Compiles | `compile` and the selector, then `reuse`, `load` with the kind and name, or `refused` and `ambiguous`, `unknown` or `missing_tile` |
| Prune | `remove` (`would remove` for a dry run) and `manifest`, `journal` or `snapshot` with the name, or `nothing to remove`, or `refused` |

The view fingerprint is the fingerprint of the canonical JSON object with `chunks`, `dimension`,
`height` and `min_y`, where `chunks` lists `[cx, cz, status, content]` for every chunk of the
snapshot in key order, and `content` is the fingerprint of the canonical object with the chunk's
`palette` and `runs`, empty for a chunk that is not `ok`. Two snapshots with the same view have the
same fingerprint whatever their tiles, digests and ticks. The contents of the cells are block ids with
the properties in brackets. `findings.txt` has one line for each finding the case raises: the code, the
cause, the name the finding gives (the selector as written, the server, the command that holds a
lock, or `-`) and the place (a path, or `-`).

The `tiledSnapshotsFixtures` task checks each case with a validator of its own,
independent of every implementation:

- it parses each value of `--region` and refuses invalid values, in the
  order syntax, range, overlap, then the bound on the number of tiles, counted from the regions, then
  cuts the regions on the grid itself, with floor division, and works out the body of the stream
  request and its digest;
- it reads every stored snapshot, every manifest with the
  expected causes in order, and every journal and plan, and works out the
  manifest and the journal that a fetch writes from the frames it is given, which must be the bytes of a
  file of the pool, after the checks of the server, the journal and the protocol in that order;
- it works out the view of each selected snapshot, the content of each cell read, and whether two
  views agree;
- it runs the compiles against the rules for reusing a load, and the prune against the locks it takes
  and the rules for what is kept and removed;
- it reads the rows for `AE8017`, `AE8018` and `AE8023` against the finding catalog, and the causes of
  the order table against the catalog's;
- it fails on a case it cannot place in one of the five kinds, on a file of the pool that no case
  names, on a case that cites a requirement it does not exercise, when the table and the directories
  differ, on a requirement with no case, on a situation no case shows that a wrong
  implementation would pass without, and when there are no cases.

## Cases

| Case | Requirements | What it shows |
|---|---|---|
| `tile-grid-cell` | `R-TILE-4` | A region that is one cell of the grid is one tile of 1,024 chunks, and a region that shares an edge with it is allowed |
| `tile-offset-region` | `R-TILE-4` | A region that starts at chunk 20 is cut at 32 and 64, where the grid is, not 32 chunks from its start |
| `tile-negative` | `R-TILE-4`, `R-TILE-5` | A region over negative coordinates is cut by floor division, at -32 and at 0, and its tiles are listed by cz and then cx |
| `tile-order` | `R-TILE-5` | Regions given out of order are listed in key order, the tile at cx 50 before the tile at cz 40 |
| `tile-regions-one-cell` | `R-TILE-4` | Two regions in one cell are two tiles, never joined |
| `tile-qs6` | `R-TILE-4` | The 100 by 100 region of QS-6 is 16 tiles of at most 1,024 chunks |
| `corridor-diagonal-origin` | `R-TILE-4`, `R-TILE-35` | A diagonal road across the corner at chunk 0,0, padded by a chunk, has no cell outside a tile and no margin gap |
| `corridor-diagonal-grid` | `R-TILE-4`, `R-TILE-35` | A diagonal road across the corner at chunk 32,32, where the tiles on either side of it meet at a corner |
| `corridor-unpadded` | `R-TILE-35` | A road whose regions are the chunks it crosses is in tiles all the same and has margin gaps |
| `corridor-gap` | `R-TILE-35` | A row of chunks left out leaves cells in no tile |
| `region-refused-syntax` | `R-TILE-1`, `R-TILE-3` | Eight values that are no region, each a usage error |
| `region-refused-range` | `R-TILE-1`, `R-TILE-3` | Regions past the range of a chunk coordinate on each of its four edges are refused, and one at its last chunk is not |
| `region-refused-overlap` | `R-TILE-2`, `R-TILE-3` | Regions that share a chunk are refused, also a first and a third region with one between them, and regions that share an edge are not |
| `region-refused-bound` | `R-TILE-3`, `R-TILE-45` | One tile more than the bound of 4,096 is refused, and so is a region of 117,188 by 117,188 cells of the grid, which is counted and not cut, and a region of 2,048 by 2,048 chunks off the grid, which crosses 65 by 65 cells |
| `tile-bound` | `R-TILE-45` | A region of exactly 4,096 tiles is allowed |
| `region-refused-mixed` | `R-TILE-48` | A box option of the single-box form beside --region is AE1003 unknown_option, which names no option, and found before any region value is read |
| `fetch-complete` | `R-TILE-6`, `R-TILE-7`, `R-TILE-15` | The stream of three boxes ends complete: frame i is the tile of box i, and the manifest lists them in key order with the least tick |
| `fetch-interrupted` | `R-TILE-7`, `R-TILE-11`, `R-TILE-12` | A stream the mod closed with no end frame, as after a stalled write, leaves the tiles and a journal and no manifest |
| `fetch-failed` | `R-TILE-12` | An end frame with a fault leaves the tiles and a journal, and AE6017 fault |
| `fetch-short-complete` | `R-TILE-12` | An end frame that says complete before every box has a frame leaves the tiles, and AE6017 miscounted |
| `fetch-trailing` | `R-TILE-12` | A response that stays open after a complete end frame is AE6017 trailing, and no manifest is written |
| `fetch-short-open` | `R-TILE-12` | An end frame that breaks two rules, complete too early and open after it, gets miscounted, the first in the order |
| `fetch-header-first` | `R-TILE-9`, `R-TILE-10` | A frame with another min_y that is also out of place gets AE6002, since the header rule comes before the place |
| `fetch-extra-frame` | `R-TILE-8`, `R-TILE-10` | A frame after the frame of the last box is AE6017 misordered, and no manifest is written |
| `fetch-resume` | `R-TILE-13`, `R-TILE-15` | A resumed fetch asks only for the tile the journal does not list |
| `fetch-swapped` | `R-TILE-8`, `R-TILE-10` | Two tiles of the fetch arriving in the other order than the boxes are AE6017 misordered |
| `fetch-resume-missing-tile` | `R-TILE-13` | A tile the journal lists whose file is gone is asked for again |
| `fetch-resume-other-box` | `R-TILE-13` | A journal entry whose file holds another box is asked for again |
| `fetch-resume-other-dimension` | `R-TILE-13` | A journal entry whose file is of another dimension is asked for again |
| `fetch-fresh` | `R-TILE-14`, `R-TILE-15` | A fetch without --resume asks for every tile whatever a journal lists, and leaves the old tiles |
| `fetch-fresh-fails` | `R-TILE-11`, `R-TILE-14` | A fetch that starts over and fails after one tile leaves a journal that lists only that tile, so the earlier tile is listed by nothing |
| `fetch-fresh-unreadable` | `R-TILE-14`, `R-TILE-15` | A fetch without --resume does not read the journal at its request digest, so one that is not a journal does not stop it |
| `fetch-resume-unreadable` | `R-TILE-46` | A resumed fetch whose journal is not a journal ends with AE8018 journal_unreadable before any request |
| `fetch-refused-site-fresh` | `R-TILE-53` | A fetch without --resume from a server that does not list the site is AE8002 site_not_listed with no request |
| `fetch-refused-site-all-reused` | `R-TILE-53` | A resumed fetch whose tiles are all stored, from a server that does not list the site, is AE8002 site_not_listed with no request, though the mod is too old, and the journal and tiles stay |
| `fetch-refused-protocol-all-reused` | `R-TILE-53` | A resumed fetch whose tiles are all stored still sends GET /v1/info, and a mod of protocol 0.1.0 is AE6018 too_old |
| `fetch-refused-site-before-journal` | `R-TILE-53` | A server that does not list the site is reported before a journal that is not a journal |
| `fetch-refused-journal-before-info` | `R-TILE-46`, `R-TILE-53` | A journal that is not a journal is reported before a mod that is too old, with no request |
| `fetch-resume-first-box` | `R-TILE-13`, `R-TILE-15`, `R-TILE-20` | A resumed fetch asks again for its first two boxes and reuses the last tile, and the manifest lists the tiles in key order |
| `fetch-resume-refused-header` | `R-TILE-9`, `R-TILE-13` | The first frame of a resumed fetch is held to the header of the tile it reused |
| `fetch-resume-all-stored` | `R-TILE-13`, `R-TILE-15`, `R-TILE-53` | A resumed fetch with every tile stored sends GET /v1/info, asks for no box and writes the manifest |
| `fetch-refused-box` | `R-TILE-8`, `R-TILE-10` | A frame whose box is not the box asked for next is AE6017 misordered and the tile before it stays |
| `fetch-refused-duplicate` | `R-TILE-8`, `R-TILE-10` | A second frame for a stored tile is AE6017 misordered |
| `fetch-refused-header` | `R-TILE-9`, `R-TILE-10` | A frame with another min_y than the tiles stored is refused |
| `fetch-refused-height` | `R-TILE-9`, `R-TILE-10` | A frame with another height than the tiles stored is refused |
| `fetch-resume-tampered-tile` | `R-TILE-13` | A tile the journal lists whose file the reader refuses is asked for again |
| `fetch-refused-chunks` | `R-TILE-10` | A frame whose runs cover too few cells is refused as AE6002 invalid_chunks |
| `fetch-refused-canonical` | `R-TILE-10` | A frame that is not canonical JSON is refused as AE6002 not_canonical |
| `fetch-refused-members` | `R-TILE-10` | A frame with a member the schema lacks is refused as AE6002 invalid_members |
| `fetch-refused-dimension` | `R-TILE-8`, `R-TILE-10` | A frame of another dimension is AE6017 misordered |
| `view-corner` | `R-TILE-16`, `R-TILE-26`, `R-TILE-28`, `R-TILE-31`, `R-TILE-32` | The cells around the corner of four tiles, negative coordinates, cells in no tile, outside the height and in an unsafe chunk |
| `identity-tilings` | `R-TILE-26`, `R-TILE-31`, `R-TILE-34` | One world as four tiles, two tiles and one untiled snapshot at three ticks has one view |
| `identity-differs` | `R-TILE-26`, `R-TILE-31` | One chunk changed makes the views differ and a cell read differently |
| `select-lookup` | `R-TILE-26`, `R-TILE-27`, `R-TILE-28`, `R-TILE-29` | A whole digest, a prefix after sha256:, a snapshot prefix, a prefix of both kinds with the manifest between two snapshots in the candidates, of two snapshots and of none |
| `select-other-dimension` | `R-TILE-33`, `R-TILE-47` | A manifest and a stored snapshot of the Nether in an Overworld site are AE8003 other_dimension, placed at the manifest and at the snapshot, and give the site's cells no content |
| `view-min-y` | `R-TILE-33` | A manifest whose min_y is -16 gives the view of its tile, with the cells from -16 to -1 and none at 0 |
| `tick-least` | `R-TILE-22`, `R-TILE-33` | A manifest of tiles at ticks 200, 100 and 300 has the tick 100 |
| `manifest-refused-form` | `R-TILE-17`, `R-TILE-18`, `R-TILE-19`, `R-TILE-25` | A misnamed manifest, one that is not canonical and one with a member the schema lacks |
| `manifest-refused-order` | `R-TILE-20`, `R-TILE-21`, `R-TILE-25` | Tiles out of key order, a box listed twice, and tiles that share a chunk |
| `manifest-refused-missing` | `R-TILE-23`, `R-TILE-25`, `R-TILE-30` | A tile that is not in the store, refused at load with the path it would have |
| `manifest-refused-tampered` | `R-TILE-23`, `R-TILE-25`, `R-TILE-30` | A tile whose bytes changed after they were stored |
| `manifest-refused-tiles` | `R-TILE-22`, `R-TILE-24`, `R-TILE-25`, `R-TILE-30` | A tile whose box is not its key, a height the tiles lack and a tick that is not the least |
| `manifest-refused-first` | `R-TILE-17`, `R-TILE-18`, `R-TILE-19`, `R-TILE-20`, `R-TILE-25` | Manifests that break two rules of the table are refused with the first |
| `manifest-refused-tile-loop` | `R-TILE-24`, `R-TILE-25` | A first tile that differs and a third that is missing: the tiles are tried in manifest order |
| `manifest-refused-tile-pair` | `R-TILE-23`, `R-TILE-24`, `R-TILE-25` | A tile that is refused and holds another box, and a tile that differs under a wrong tick |
| `manifest-refused-tile-members` | `R-TILE-23`, `R-TILE-24`, `R-TILE-25`, `R-TILE-30` | A tile named by its digest whose chunks the reader refuses, a tile of another dimension and a tile of another min_y |
| `manifest-refused-overlap` | `R-TILE-21`, `R-TILE-25` | Tiles that overlap though no two neighbors do, and two boxes with one key, are an overlap |
| `cache-tiled` | `R-TILE-36` | A load reused while no stamp changes and loaded again for a tile's stamp and for the manifest's |
| `cache-one-entry` | `R-TILE-36`, `R-TILE-37` | A load replaces the entry, so the first file is loaded again after the second |
| `cache-refusals` | `R-TILE-36`, `R-TILE-38` | A refused selector leaves the entry, which a later compile reuses |
| `cache-load-refused` | `R-TILE-38` | A load the reader refuses, a manifest whose tile is not in the store, leaves the entry, which a later compile reuses |
| `prune-unreferenced` | `R-TILE-39`, `R-TILE-40`, `R-TILE-41`, `R-TILE-42` | A manifest and the files nothing reaches go, manifest first, and a kept manifest and its tiles stay |
| `prune-shared-tile` | `R-TILE-40`, `R-TILE-41` | A manifest goes and its tiles stay, since a kept manifest lists them |
| `prune-unlisted-removed` | `R-TILE-41` | Stored snapshots no root reaches go, and a file named otherwise than a digest stays |
| `prune-journal-keeps` | `R-TILE-39` | The tiles an interrupted fetch has stored are kept |
| `prune-abandon-fetches` | `R-TILE-41`, `R-TILE-42` | With --abandon-fetches the journal and the tiles it lists go |
| `prune-keep-option` | `R-TILE-39`, `R-TILE-41`, `R-TILE-42` | A --keep keeps a manifest and its tiles |
| `prune-plan-names-tile` | `R-TILE-39`, `R-TILE-41` | A plan that names a tile keeps it though its manifest goes |
| `prune-two-plans` | `R-TILE-39`, `R-TILE-41`, `R-TILE-43` | Two plans keep their two manifests whichever comes first, and a plan that is JSON and not canonical JSON is read |
| `prune-two-keeps` | `R-TILE-39`, `R-TILE-41` | Two --keep selectors keep their two manifests whichever comes first |
| `prune-journal-shares-tile` | `R-TILE-39`, `R-TILE-41` | A manifest goes and a journal keeps the two tiles it also lists |
| `prune-abandon-shared-tile` | `R-TILE-40`, `R-TILE-41` | With --abandon-fetches a journal goes and the tiles a kept manifest also lists stay |
| `prune-abandon-order` | `R-TILE-41`, `R-TILE-42` | A manifest, two journals and four files of the store go in that order, each kind in order of digest |
| `prune-after-stopped-prune` | `R-TILE-41` | The tiles a prune left after it removed their manifest are removed by the next prune |
| `prune-after-fresh-fetch` | `R-TILE-41` | The tiles of an earlier fetch, left by a fetch that started over, are removed |
| `prune-after-failed-fresh-fetch` | `R-TILE-39`, `R-TILE-41` | The journal of a failed fetch that started over keeps its tile, and the earlier tile goes |
| `prune-ignores-entries` | `R-TILE-41`, `R-TILE-49` | Scratch directories of .ae/plans/, one whole and one cut short, and files of .ae/manifests/ and .ae/fetches/ that no digest names are neither read nor removed, and the tile a scratch directory names goes |
| `prune-dry-run` | `R-TILE-44` | --dry-run lists what would go, in the same order |
| `prune-refused-plan` | `R-TILE-43` | A plan with no snapshot stops prune |
| `prune-refused-plan-text` | `R-TILE-43` | A plan whose snapshot is a string that is no digest stops prune |
| `prune-refused-plan-prefix` | `R-TILE-43` | A plan whose snapshot is a digest without sha256: stops prune |
| `prune-refused-plan-length` | `R-TILE-43` | A plan whose snapshot is sha256: and 63 digits stops prune |
| `prune-refused-plan-uppercase` | `R-TILE-43` | A plan whose snapshot is sha256: and 64 digits in capitals stops prune |
| `prune-refused-journal` | `R-TILE-43` | A journal that is not a journal stops prune |
| `prune-refused-manifest` | `R-TILE-43` | A misnamed manifest stops prune |
| `prune-refused-manifest-canonical` | `R-TILE-43` | A manifest that is not canonical JSON stops prune |
| `prune-refused-manifest-members` | `R-TILE-43` | A manifest with a member the schema lacks stops prune |
| `prune-refused-keep` | `R-TILE-43` | A --keep that names nothing stops prune |
| `prune-refused-order-keep` | `R-TILE-43` | A --keep that names nothing is reported before a bad manifest |
| `prune-refused-order-manifest` | `R-TILE-43` | A bad manifest is reported before a bad journal |
| `prune-refused-order-journal` | `R-TILE-43` | A bad journal is reported before a bad plan |
| `prune-refused-fetch-running` | `R-TILE-50`, `R-TILE-52` | A fetch that has stored a tile its journal does not list yet holds its lock, so prune is AE8023 fetch_running and removes nothing |
| `prune-refused-plan-running` | `R-TILE-51`, `R-TILE-52` | A plan that reads a manifest no plan names holds its lock, so prune with --dry-run is AE8023 plan_running and lists nothing |
| `prune-refused-order-lock` | `R-TILE-52` | A held lock is reported before a --keep that names nothing |
| `prune-refused-order-locks` | `R-TILE-52` | With the fetch and plan locks held, the fetch lock is reported, since prune tries it before the plan lock |
| `prune-refused-prune-running` | `R-TILE-52` | Another prune holds the prune lock, so prune is AE8023 prune_running, before the fetch lock that is held too |
| `prune-refused-linked-fetches` | `R-TILE-54` | A .ae/fetches that is a symbolic link is AE8025 store_is_link, with --abandon-fetches too |
| `prune-refused-linked-first-of-several` | `R-TILE-54` | With .ae/manifests and .ae/fetches both links, the finding is at .ae/manifests, the first checked, and the manifest and its tiles stay |
| `prune-refused-linked-before-lock` | `R-TILE-54` | A .ae/snapshots that is a symbolic link is AE8025 store_is_link, reported before a held fetch lock, and nothing is removed |
| `prune-refused-linked-before-keep` | `R-TILE-54` | A link is reported before a --keep that names nothing |
