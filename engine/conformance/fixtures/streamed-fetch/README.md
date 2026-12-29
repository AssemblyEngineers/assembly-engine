# Streamed fetch fixtures

These conformance fixtures cover streamed fetches. A case is one thing the mod sends or
one thing the engine reads, with the files that say what is expected. Every file here is exact
bytes, so `.gitattributes` turns off line-ending conversion for the directory.

## The server

Every case that needs a server is answered by one server: the one whose info is the `info` case and
whose registry is the `registry` case. It has the dimensions `minecraft:overworld` (height 384, from
y -64), `minecraft:the_end` and `minecraft:the_nether` (height 256, from y 0), and it has no
dimension `example:moon`. Every request carries the configured key except one whose case is answered
401.

## Layout

A case is a directory, and the `Kind` column of the table below says which files it holds.

| Kind | Files | Holds |
|---|---|---|
| `version` | `response.json`, and optionally `status.txt` and `findings.txt` | The body of the answer to `GET /v1/info`, its status when it is not 200, and the finding `ae fetch` raises on reading it; `findings.txt` is left out when the fetch goes on |
| `registry` | `response.json`, and optionally `game.json` | The body of the answer to `GET /v1/registry`, and the colors the game holds for some biomes, as whole numbers of any size and sign, which the registry writes as their low 24 bits |
| `snapshot` | `query.txt`, `response.json` | The query string of a `GET /v1/snapshot` and the body of its answer |
| `stored-snapshot` | `stored.json`, `findings.txt` | A stored snapshot, and the finding a reader raises on it; `findings.txt` is left out when the reader accepts it |
| `stored-registry` | `stored.json`, `findings.txt` | The same for a stored registry dump |
| `stream` | `request.json`, `response.ndjson`, `stored.txt`, `findings.txt`, and optionally `ending.txt`, `headers.txt`, `sources.json` | The request of `POST /v1/snapshot/stream`, the body of the 200 answer, the digests of the frames the engine stores, and the finding it raises; each is left out when empty |
| `refusal` | `request.json`, `status.txt`, `response.json` | A request refused before any stream, its status, and the `Refusal` body; a case answered 413 has no `request.json`, because the body is too large to keep. A case answered 401 is sent without the key, whatever its body holds |
| `trace` | `request.json`, `trace.txt` | A request and the steps the mod takes serving it |

`response.ndjson` is the body byte for byte, every line ending in a line feed except one a case cuts
short. `stored.txt` has one fingerprint (`sha256:` and 64 hexadecimal digits) of the bytes of a frame's
line without its line feed for each frame the engine keeps, in order. `findings.txt` has the finding
lines in the form of the `fetch` fixtures: the code, the cause, a path or `-`, and a line and column
or `-`. `ending.txt` is `idle` when the connection stays open and delivers nothing more, and
`headers.txt` gives the response headers the mod sends, one line each. When the body of a stream
case ends in a complete end frame, `idle` means the response stays open after it.

`trace.txt` has one step on each line:

| Step | Meaning |
|---|---|
| `status 200` | The mod sends the status line. It is the first step. |
| `read i` | The mod begins reading box i of the request, counting from 1 |
| `write i` | The mod has written frame i in full to the connection |
| `end complete` or `end failed` | The mod writes the end frame with that outcome |
| `closed` | A write fails because the client closed the connection, which is how the mod learns of it |
| `stalled` | The client stops reading and the mod waits to write a frame |
| `timed out` | The wait has lasted 60 seconds, and the mod closes the connection with no end frame |
| `server stopped` | The server stops during the wait, and the mod closes the connection with no end frame |

A `stalled` step is followed by `timed out` or `server stopped`, and by nothing else. The last step
of a trace is an `end`, `closed`, `timed out` or `server stopped`.

A client that closes the connection in the ordinary way, with a FIN, is not noticed by the first
write after it: the operating system takes that write, and the client's reset in answer fails the
next one. So after a close the mod writes one more frame, and the `closed` step is that of the write
after it.

`sources.json` gives what the game holds for chunks of a case, at the boundary of the mod. A chunk
has a `held` copy, a saved `record`, or both. Each is one `block` that fills the chunk, a `default`
biome, and `spots`, each a biome cell `at` `[x, y, z]` (x and z from 0 to 3, and y counted from 0 at
`min_y`) that holds another biome. The frame's chunk is made from the held copy when there is one
and from the record otherwise.

## How the cases are checked

Run the Engine's stream and stored biome checks and the sync core's route and exchange
checks from `engine/`.

```sh
./gradlew :engine:conformance --tests '*StreamedFetchEngineConformanceTest' --tests '*StoredBiomesConformanceTest'
./gradlew :sync-core:conformance --tests '*StreamedFetchConformanceTest'
```

Use the case files to verify the expected outcome.

- A `stream` case is read line by line: which frames the
  engine stores, with the fingerprints of their lines, and which finding it raises. The frames it
  accepts must also hold what the mod must write: the dimension's height and lowest y, ticks that do
  not decrease, and only biomes that the `registry` case lists. A chunk of `sources.json` must be
  made from its source, with its biomes worked out from the spots in the expected order.
- A `refusal` case's status, code and places are worked out from the request, the dimension and the
  expected order: a case answered 401 is refused for its key before anything of its body is
  read, and a case answered 500 is a valid request met by a broken invariant.
- A `trace` case must follow these steps: a box is read only after the frame before it has
  been written, nothing happens after the connection closes, and an `end complete` follows a frame
  for every box.
- A `version` case's finding is worked out from the three protocols the client takes, 0.2.0,
  0.3.0 and 0.4.0 (`R-SYNC-309`): a version before 0.2.0, compared as numbers, is `too_old`, and any other
  outside that list is `too_new`. The info must match the sync protocol's `Info`, with `protocol` the
  case's own. A case with a status other than 200 is worked out as the fetch maps the same answer to
  its other requests.
- A `registry` case must match the registry schema, which holds `biomes` as an optional member, and
  the schema of `biomes`. A stored file must match the stored schemas, which hold `biomes` the same
  way, and hold `biomes` on all of the `ok` chunks of a snapshot or on none, and each must follow
  the stream and biome rules.

The [fetch command cases](../fetch/README.md) exercise the CLI, and the
[tiled snapshot guide](../tiled-snapshots/README.md) gives the command for the streamed
`--region` path. For the game-dependent registry values, run
`./gradlew :sync-mod-1.20.1:conformance --tests '*BiomeRegistryConformanceTest'`.
The test checks the `colormap` of every `minecraft:` biome against game version 1.20.1.
For example, the game places `minecraft:taiga` at y 203, while arithmetic in floats
would put it at 204.

## Cases

| Case | Kind | Requirements | What it shows |
|---|---|---|---|
| `info` | `version` | `R-STREAM-19` | The info of a mod at protocol 0.2.0: `ae fetch` goes on to its request |
| `version-mod-differs` | `version` | `R-STREAM-19` | A mod whose own version is 0.1.5 and whose protocol is 0.2.0: the protocol is read, not the mod's version, so the fetch goes on |
| `version-older-mod-current` | `version` | `R-STREAM-19` | A mod whose own version is 0.2.0 and whose protocol is 0.1.0: the fetch is refused as `too_old`, because the protocol is read and not the mod's version |
| `version-refused-key` | `version` | `R-STREAM-26` | The info is answered 401: `AE6001` `unauthorized`, as the fetch gives the same answer to its other requests |
| `version-unexpected-status` | `version` | `R-STREAM-26` | The info is answered 503: `AE6005` `unexpected_status`, and nothing else is sent |
| `version-invalid-members` | `version` | `R-STREAM-26` | The info is answered 400 `invalid_members`, which the route lists: `AE6001` `invalid_members`, and nothing else is sent |
| `version-fault` | `version` | `R-STREAM-26` | The info is answered 500 `fault`, which the route lists: `AE6001` `fault`, and nothing else is sent |
| `version-older` | `version` | `R-STREAM-19` | The info of a mod at 0.1.0, which is a valid info of its own version: the fetch is refused as `too_old`, not as an invalid info |
| `version-predicting` | `version` | `R-STREAM-19` | A mod at 0.3.0: `ae fetch` goes on to its request |
| `version-newer` | `version` | `R-STREAM-19` | A mod at 0.5.0 is refused as `too_new` |
| `version-ten` | `version` | `R-STREAM-19` | A mod at 0.10.0 is later than 0.4.0, compared as numbers, so `too_new` and not `too_old` |
| `version-not-a-version` | `version` | `R-STREAM-20` | A protocol of `0.2` is no version, so the info is an invalid info |
| `version-info-invalid` | `version` | `R-STREAM-20` | An info at 0.2.0 with no `tick` is an invalid info |
| `registry` | `registry` | `R-BIOME-7`, `R-BIOME-8`, `R-BIOME-9`, `R-BIOME-10`, `R-BIOME-11`, `R-BIOME-14` | Eight biomes, a modded one among them. Swamp sets its foliage color and has the swamp modifier, dark forest has its modifier and no color, and the modded biome sets both colors. Desert and the modded biome sit at x 0, frozen peaks at x 255, and taiga at y 203 where arithmetic in floats gives 204 |
| `registry-wide-colors` | `registry` | `R-BIOME-8` | A biome whose water color the game holds as `0xFF3F76E4` (-12,618,012), its grass color as `0x1FF0000` and its foliage color as -1: the registry writes the low 24 bits, 4,159,204, 16,711,680 and 16,777,215 |
| `stored-registry-old` | `stored-registry` | `R-BIOME-13` | A dump stored before this change, with no `biomes`, is accepted |
| `stored-registry-bad-color` | `stored-registry` | `R-BIOME-13` | A dump with `biomes` holds to the rules of the section: a color past 16,777,215 is refused |
| `snapshot-get` | `snapshot` | `R-BIOME-1` | `GET /v1/snapshot` carries `biomes` on its `ok` chunk and none on the `unsafe` one beside it |
| `stored-snapshot-old` | `stored-snapshot` | `R-BIOME-12` | Two `ok` chunks with no `biomes`, stored before this change, are accepted |
| `stored-snapshot-new` | `stored-snapshot` | `R-BIOME-12` | Two `ok` chunks that both hold `biomes` are accepted |
| `stored-snapshot-mixed` | `stored-snapshot` | `R-BIOME-12` | One `ok` chunk with `biomes` and one without is refused as `invalid_chunks` |
| `stored-snapshot-bad-runs` | `stored-snapshot` | `R-BIOME-12` | Biome runs that cover 1,535 of 1,536 biome cells are refused as `invalid_chunks` |
| `stream-corridor` | `stream` | `R-STREAM-1`, `R-STREAM-2`, `R-STREAM-3`, `R-STREAM-4`, `R-STREAM-9`, `R-STREAM-13`, `R-STREAM-14`, `R-STREAM-16`, `R-STREAM-23`, `R-BIOME-1`, `R-BIOME-6` | Three boxes of different sizes in a corridor, listed out of the order of position: the frames come in the order of the list, not of the position, the ticks rise, the second frame holds a chunk that is `unsafe` and has no biomes, and the end frame counts three. The `unsafe` chunk is far from the `ok` ones, because every neighbor of an `ok` chunk is full and an `unsafe` chunk needs a neighbor that is not |
| `stream-one-box` | `stream` | `R-STREAM-1`, `R-STREAM-2`, `R-STREAM-3`, `R-STREAM-4`, `R-STREAM-23`, `R-BIOME-3`, `R-BIOME-6` | One box in the end, whose height is 256: one frame and the end frame, with 1,024 biome cells in one run |
| `stream-ticks-equal` | `stream` | `R-STREAM-14` | Two frames read in one tick have the same `tick` |
| `biomes-order` | `stream` | `R-BIOME-1`, `R-BIOME-2`, `R-BIOME-3`, `R-BIOME-4`, `R-BIOME-6` | Five biomes of a chunk, one a spot along x, one along z, one along y and one off every axis: the palette is in the order the cells first hold the biomes, not in the order of their ids, and x runs fastest, then z, then y |
| `biomes-source` | `stream` | `R-BIOME-5` | A held chunk whose copy and saved record differ takes its cells and biomes from the copy, and a chunk with only a record takes both from it |
| `end-failed-fault` | `stream` | `R-STREAM-4`, `R-STREAM-5`, `R-STREAM-8`, `R-STREAM-22`, `R-STREAM-23` | Two frames and then a fault in the third box, named by its member: the two frames are stored and the finding is `fault` |
| `end-failed-first-box` | `stream` | `R-STREAM-2`, `R-STREAM-4`, `R-STREAM-5`, `R-STREAM-8`, `R-STREAM-12` | A valid request whose first box fails after the 200: the end frame alone, with no frame |
| `end-failed-stopped` | `stream` | `R-STREAM-4`, `R-STREAM-5`, `R-STREAM-8`, `R-STREAM-22` | The server begins to stop after one frame: `stopped`, with no place |
| `no-end-frame` | `stream` | `R-STREAM-7`, `R-STREAM-22`, `R-STREAM-23` | Two whole frames and then nothing: the stream failed and the frames are kept |
| `cut-mid-line` | `stream` | `R-STREAM-1`, `R-STREAM-7` | The second frame is cut in the middle, with no line feed: it is no frame |
| `stalled` | `stream` | `R-STREAM-7`, `R-STREAM-24` | One frame and then silence on an open connection: the engine gives up after 10 minutes |
| `trailing-bytes` | `stream` | `R-STREAM-6`, `R-STREAM-22` | A frame after the end frame |
| `end-count-low` | `stream` | `R-STREAM-4`, `R-STREAM-22` | An end frame that counts two frames after three arrived |
| `end-then-silence` | `stream` | `R-STREAM-22` | A complete end frame after which the response stays open: the body never ends, which is `trailing` |
| `end-failed-count-wrong` | `stream` | `R-STREAM-27` | An end frame that counts three frames after two arrived and says `fault`: the count is checked first, so `miscounted` and not `fault` |
| `frame-out-of-order-no-biomes` | `stream` | `R-STREAM-27` | The frame of the third box comes second and its `ok` chunk has no `biomes`: the members are checked first, so `invalid_members` and not `misordered` |
| `end-failed-trailing` | `stream` | `R-STREAM-27` | A `fault` end frame followed by a frame: the failure is checked before the bytes after it, so `fault` and not `trailing` |
| `end-invalid-count-wrong` | `stream` | `R-STREAM-27` | An end frame that counts three frames after two arrived and has no failure: the schema is checked before the count, so `invalid_members` and not `miscounted` |
| `frame-members-before-chunks` | `stream` | `R-STREAM-27` | A frame whose chunks are listed east before west and whose second chunk has no `biomes`: the members are checked before the chunks, so `invalid_members` and not `invalid_chunks` |
| `frame-chunks-before-order` | `stream` | `R-STREAM-27` | The frame of the third box comes second with biome runs that cover 1,535 cells: the biomes are checked before the place, so `invalid_chunks` and not `misordered` |
| `end-count-high` | `stream` | `R-STREAM-4`, `R-STREAM-22` | An end frame that counts three frames after two arrived |
| `frame-other-dimension` | `stream` | `R-STREAM-22` | The second frame has the box asked for, in another dimension: it is not the frame asked for |
| `complete-short` | `stream` | `R-STREAM-4`, `R-STREAM-22` | An end frame that says complete after two frames of three boxes |
| `frame-out-of-order` | `stream` | `R-STREAM-22` | The frame of the third box comes second |
| `frame-extra` | `stream` | `R-STREAM-22` | A fourth frame for three boxes |
| `frame-not-canonical` | `stream` | `R-STREAM-21` | A space after a colon in a frame |
| `frame-padded` | `stream` | `R-STREAM-1`, `R-STREAM-21` | A space before a frame on its line: a line is the value and its line feed, and nothing else |
| `frame-no-biomes` | `stream` | `R-STREAM-21`, `R-BIOME-1` | An `ok` chunk with no `biomes` |
| `frame-biomes-on-unsafe` | `stream` | `R-STREAM-21`, `R-BIOME-1` | A chunk that is `unsafe` with `biomes` |
| `frame-biome-runs-short` | `stream` | `R-STREAM-21`, `R-BIOME-3` | Biome runs that cover 1,535 of 1,536 biome cells |
| `frame-chunk-order` | `stream` | `R-STREAM-21` | The chunks of a box listed east before west |
| `end-invalid` | `stream` | `R-STREAM-3`, `R-STREAM-4`, `R-STREAM-21` | An end frame with outcome `failed` and no failure |
| `refusal-over-cap` | `refusal` | `R-STREAM-10`, `R-STREAM-12` | Three boxes, the first and the third over 2,112 chunks: 422 `too_many_chunks` names those two, by their members, and not the second |
| `refusal-unknown-dimension` | `refusal` | `R-STREAM-10` | A dimension the server does not have: 422, named by `/dimension` |
| `refusal-unknown-dimension-at-cap` | `refusal` | `R-STREAM-11` | A box of exactly 2,112 chunks in a dimension the server does not have is answered by the dimension |
| `refusal-over-cap-unknown-dimension` | `refusal` | `R-STREAM-11` | A box of 2,160 chunks in a dimension the server does not have is answered by the count |
| `refusal-invalid-json` | `refusal` | `R-STREAM-9` | A space after a colon: 400 `invalid_json` |
| `refusal-invalid-members` | `refusal` | `R-STREAM-9` | A count of 0 in the second box, named by its member |
| `refusal-empty-boxes` | `refusal` | `R-STREAM-9` | An empty list of boxes |
| `refusal-members-before-dimension` | `refusal` | `R-STREAM-11` | A count of 0 in a dimension the server does not have is answered by the member |
| `refusal-members-before-cap` | `refusal` | `R-STREAM-11` | A count of 0 in the first box and a box of 2,115 chunks after it is answered by the member, not the count |
| `refusal-body-too-large` | `refusal` | `R-STREAM-10` | A body over 64 MiB, not kept |
| `refusal-unauthorized` | `refusal` | `R-STREAM-10` | A valid request without the key is answered 401 |
| `refusal-unauthorized-not-json` | `refusal` | `R-STREAM-11` | A body that is not canonical JSON, without the key, is answered 401 and not 400 |
| `refusal-unauthorized-bad-members` | `refusal` | `R-STREAM-11` | A count of 0, without the key, is answered 401 and not 400 |
| `refusal-unauthorized-too-large` | `refusal` | `R-STREAM-11` | A body over 64 MiB, without the key, is answered 401 and not 413 |
| `refusal-over-cap-many` | `refusal` | `R-STREAM-10` | 65 boxes over the limit: the refusal lists the first 64 by their members and counts one more in `unlisted` |
| `refusal-fault` | `refusal` | `R-STREAM-12` | A valid request met by a broken invariant while it is validated: 500, and no stream |
| `trace-complete` | `trace` | `R-STREAM-15`, `R-STREAM-17` | Three boxes, each read after the frame before it is written, and the end frame |
| `trace-slow-client` | `trace` | `R-STREAM-8`, `R-STREAM-17`, `R-STREAM-25` | The client stops reading after the first frame: the mod reads the second box and waits, reads no third, and closes the connection with no end frame when 60 seconds have passed |
| `trace-stop-while-stalled` | `trace` | `R-STREAM-8`, `R-STREAM-25` | The server stops while the mod waits to write: the mod closes the connection with no end frame |
| `trace-cancel-between-frames` | `trace` | `R-STREAM-15`, `R-STREAM-18` | The client closes after the second frame: the mod writes the third, which the system takes, and learns of the close when it writes the end frame, which it does not complete |
| `trace-cancel-during-read` | `trace` | `R-STREAM-18` | The client closes while the second box is read: the mod writes the second frame, which the system takes, reads the third box and learns of the close when it writes that frame, which it does not complete |
| `trace-failed` | `trace` | `R-STREAM-8`, `R-STREAM-15` | A failure while the second box is read ends the stream with a failed end frame |
| `trace-total-over-cap` | `trace` | `R-STREAM-14` | Two boxes of exactly 2,112 chunks and one of 100: 4,324 chunks in a stream, all served, because the limit is on a frame |
| `trace-overlapping-boxes` | `trace` | `R-STREAM-13` | Two boxes that overlap, one repeated, and one that touches: four boxes, four frames, in order |
