# Sync protocol fixtures

These conformance fixtures cover the sync protocol. Each case is one request
and the mod's answer to it. Every file here is exact bytes, so `.gitattributes` turns off
line-ending conversion for the directory.

The `info`, `transaction-water-unknown` and `state-inverse-unavailable` cases send
`Assembly-Protocol: 0.4.0`. All other cases omit the header. With no header or an
explicit 0.3.0 the `info` answer has `protocol` 0.3.0 and all other bytes match.
The two inverse cases then receive 400 `invalid_members` for the unsupported cell
member or query parameter respectively. [R-SYNC-317, R-SYNC-319]

## Layout

A case is a directory holding:

- `response.json`, the body of the answer, as canonical JSON;
- `request.json`, the request body, for an operation that takes one. Only a case answered 413
  `body_too_large` or 422 `too_many_cells` leaves it out, because such a body is too large to
  keep.

`region-storage.json` gives the region header and storage inputs for snapshot cases that test
saved-record precedence. Its scenarios are checked independently against the snapshot answers.
The core route conformance test supplies the resulting chunk classifications at the game boundary
and checks the complete answers. Storage conformance requires those inputs to be exercised against
the version-specific storage implementation as well.

The `snapshot-storage-fault` case supplies an operational failure with its cause at the game
boundary. The core route conformance test checks the response; it does not classify failures from
the version-specific storage implementation.

A snapshot of protocol 0.2.0 or later gives each `ok` chunk its `biomes`, which the protocol leaves optional
in a document. `snapshot-queued-full` and `snapshot-held-corrupt-entry` hold them. The `snapshot`
case does not: the snapshot stored for the plan directories and the fetch cases is its answer byte
for byte, and the digest of that file is in many records, so the core route conformance test
compares the answer to that case without its biomes and checks them in a test of their own.

The server holds one protection list, the site `harbor`'s, at version 3, which is the greatest
version the `info` case reports, and a case of `PUT /v1/protections` is answered as the first
request of that operation to this server would be. A site other than `harbor` holds no list, so
its version is 0.

The table below gives each case's request line and status. Every request carries the configured
key except one answered 401, and query values are written without percent-encoding. Every case
but `registry-support`, `registry-partner`, `registry-sturdy`, `registry-exception` and
`transaction-no-scratch-box` is answered by one server: the one whose info is the `info` case and
whose registry is the `registry` case. `registry-support`, `registry-partner`, `registry-sturdy` and
`registry-exception` are each answered by a server with that server's blocks and three more, and `transaction-no-scratch-box` by that server with no
scratch box.

A case of `POST /v1/transactions/{id}/restore` is answered by the server holding the transactions
the state cases show: `restore-not-fidelity` names the transaction of `state-done`,
`restore-not-awaiting` that of `state-cleanup-restored`, and `restore-accepted` that of
`state-awaiting-cleanup`, whose request is the one of `transaction-fidelity-accepted`.
`restore-fault` names another fidelity run awaiting cleanup, whose journal the mod cannot read.

A conformance test of the mod sends each case's request and expects its status and body. A
conformance test of the client reads each answer and expects the outcome the case shows.

The `syncProtocolFixtures` task checks each case with a validator of its own,
independent of every implementation:

- the answer is canonical JSON and matches the schema of its operation and status;
- the status follows from the request: a body that is not canonical JSON is answered 400
  `invalid_json`, a request its schemas refuse, whose masks are not symmetric (`R-SYNC-44`) or
  name a property under both `properties` and `predicted` (`R-SYNC-308`), or that holds a
  protection whose `min` exceeds its `max` is answered 400 `invalid_members`, and any other
  request is answered with neither;
- these rules a schema cannot state, and no others:
  - a transaction's id (`R-SYNC-28`), and that a state read by id or restored by id has that id;
  - that an accepted transaction echoes the request's key, is queued with nothing written, and
    counts the request's cells (`R-SYNC-49`), and that `written` never exceeds `cells`;
  - that an accepted transaction holds `purpose` exactly when the request does (`R-SYNC-121`);
  - that every transaction state holds `request`, and that an accepted transaction's `request`
    is the fingerprint of the request's body (`R-SYNC-86`);
  - that skipped cells are ascending by y, z and x (`R-SYNC-70`), and so are the differing
    cells of a cleanup (`R-SYNC-124`);
  - that a restored transaction is a fidelity run that is `done` with cleanup `restoring`
    (`R-SYNC-125`);
  - that a plan transaction is answered 422 `scratch_region` only when a cell lies in the `info`
    case's scratch box, naming each such cell and nothing else, and that an accepted plan
    transaction has no such cell (`R-SYNC-133`);
  - that a fidelity run is answered 422 `outside_scratch_box` only when a cell lies outside the
    `info` case's scratch box, naming each such cell and nothing else, and that an accepted
    fidelity run has no such cell (`R-SYNC-119`);
  - that `no_scratch_box` answers only a fidelity run, naming its member `/purpose` and nothing
    else (`R-SYNC-118`), `outside_scratch_box` only a fidelity run and `scratch_region` only a
    plan transaction;
  - that a snapshot echoes its dimension and box, lists its chunks in order (`R-SYNC-23`), and
    gives each `ok` chunk distinct palette entries in first-use order, all used, and runs that
    are pairs of a palette index and a count of at least 1, with no repeated adjacent index,
    covering the chunk (`R-SYNC-53` to `R-SYNC-55`);
  - that queued records override zero and corrupt complete-header entries (`R-SYNC-26`), a nonzero entry
    with no record is unreadable (`R-SYNC-302`), held chunks keep their precedence (`R-SYNC-83`),
    and short headers are unreadable without a storage lookup (`R-SYNC-80`), from
    `region-storage.json`;
  - that a box is answered 422 `too_many_chunks` exactly when it has more than 2,112 chunks
    (`R-SYNC-21`), in a dimension the `info` case does not list as well (`R-SYNC-73`);
  - that a transaction request is answered 422 `too_many_chunks` only when a unit's reach holds
    more than 1,024 chunks, the chunks within the range of `ChunkCoordinate` that hold a column
    within 8 of one of its cells in x and in z, that the refusal names each such unit by its
    member `/units/i` and nothing else, listed and unlisted together, and that an accepted
    request has no such unit (`R-SYNC-89`);
  - that a `neighbor_unavailable` failure names only chunks, ascending by cz and then by cx
    (`R-SYNC-90`);
  - that a transaction request is answered 422 `invalid_cells` only when it has a cell outside
    its dimension's height in the `info` case, a cell in a chunk whose cx or cz is outside the
    range of `ChunkCoordinate`, a position twice, or a content that does not hold
    for the `registry` case by `R-SYNC-50` and `R-SYNC-51`, that each cell the refusal names is
    one of those, and that an accepted request has none (`R-SYNC-39`);
  - that dimensions are ascending by id (`R-SYNC-16`), forceloaded chunks ascending by cz and
    cx, and each registry default one of its property's values;
  - that the rules of a registry block's `support` name the same properties of the block, each
    with one of its values, exactly those for which two states that differ in that property alone
    differ in the support the rules give them (`R-SYNC-95`), and come in strictly ascending
    product order (`R-SYNC-96`), and the same of its `partner` and the partner the rules give
    (`R-SYNC-135`, `R-SYNC-136`) and of its `sturdy` and the faces the rules give (`R-SYNC-222`,
    `R-SYNC-223`), each rule's faces in the order down, up, north, south, west, east
    (`R-SYNC-221`);
  - that an inverted protection is named by its member `/protections/i`, each one and nothing
    else (`R-SYNC-110`);
  - that a protection list is answered 422 `unknown_dimension` exactly when a box's dimension
    is one the `info` case does not list, naming each such box's `dimension` member and nothing
    else (`R-SYNC-111`);
  - that a protection list in known dimensions is answered 409 `stale_version` exactly when its
    version is not greater than the version its site holds, which is the `info` case's
    `protection_version` for `harbor` and 0 for any other site, and 200 only when it is
    (`R-SYNC-113`), and that a 200 answer is the request's body (`R-SYNC-107`);
  - that each member a refusal of a request with a body names, a 400 or a 401 included, is a node
    of the body (`R-SYNC-11`);
  - that each cell a refusal of a request with a body names is a position the request writes
    (`R-SYNC-11`);
  - that the members, cells and chunks a refusal of a request with a body names come in the
    order the request names them, a cell or a chunk by the first cell of the request at that
    position or in that chunk (`R-SYNC-11`);
  - that a 400 `invalid_members` refusal whose `unlisted` is 0 names each object of the body
    that lacks a required member, by that object's pointer (`R-SYNC-74`);
  - that a refusal of a request to an operation that takes no body names no member;
  - that `unlisted` is 0 unless 64 places are listed (`R-SYNC-11`);
  - that a refusal's or failure's message holds no number of a place it lists and no run of two
    or more numbers apart by only whitespace, commas, semicolons or brackets, which is how a
    coordinate would appear, so a message writes 2112 and not 2,112 (`R-SYNC-10`).

In the place rules, a request with a body is a case whose `request.json` is canonical JSON. So
the places of a case that leaves out `request.json` or keeps a body that is not canonical are
not checked. For an operation that takes no body, the cells and chunks a refusal names are not
checked at all: not their order, and not whether a chunk lies in the box. A chunk no cell of the
request lies in, a parameter, and a place listed twice are not checked either. A state read by id
has no request body in its case, so its `request` is checked for presence and form only.

It also checks that the table lists exactly the case directories, that each requirement a row
cites is recognized, that every status of every operation and every refusal and
failure code has a case, that a case answers `too_many_chunks` for a unit whose cells lie in at
most 1,024 chunks but whose reach holds more (`R-SYNC-89`), and it fails when there are no cases.

## Cases

| Case | Request | Status | Requirements | What it shows |
|---|---|---|---|---|
| `info` | `GET /v1/info` | 200 | `R-SYNC-13`, `R-SYNC-14`, `R-SYNC-16`, `R-SYNC-104`, `R-SYNC-105` | Three dimensions by id, the settings set, a scratch box and protection list version 3 |
| `info-unknown-parameter` | `GET /v1/info?x=1` | 400 | `R-SYNC-7`, `R-SYNC-11` | A parameter the operation does not take, named as a parameter |
| `info-unauthorized` | `GET /v1/info` | 401 | `R-SYNC-2`, `R-SYNC-3`, `R-SYNC-8` | A request without the key |
| `info-fault` | `GET /v1/info` | 500 | `R-SYNC-12` | A broken invariant of the mod |
| `registry` | `GET /v1/registry` | 200 | `R-SYNC-18` | A server with six blocks, one with a block entity. Bedrock, dirt, grass block and stone each have all six faces sturdy, in one rule with no property, and air and the chest have none, so their traits leave `sturdy` out |
| `registry-sturdy` | `GET /v1/registry` | 200 | `R-SYNC-220`, `R-SYNC-221`, `R-SYNC-222`, `R-SYNC-223`, `R-SYNC-224` | The `registry` server with glass, an oak slab and an oak fence. Glass and stone have six sturdy faces. A slab's rules name `type` and not `waterlogged`: set to the top it has only its top face sturdy and set to the bottom only its bottom face, and a double slab has all six. The fence and air have none, so their traits leave `sturdy` out, though the fence's state has four side properties |
| `registry-exception` | `GET /v1/registry` | 200 | `R-SYNC-220`, `R-SYNC-300` | The `registry` server with an oak fence, oak leaves and a pumpkin. The game excepts leaves and a pumpkin from connection, so their traits hold `connection_exception` true, while the fence and the six other blocks leave it out. The pumpkin keeps its six sturdy faces, in one rule with no property, which the exception does not take away, and the leaves have none |
| `registry-support` | `GET /v1/registry` | 200 | `R-SYNC-95`, `R-SYNC-96`, `R-SYNC-137` | The `registry` server with a cocoa pod, a lever and a lantern. A lever's support follows its face and facing, so its rules name those two and not `powered`, and a wall lever facing north is held by the cell to its south. A cocoa pod's follows its facing and not `age`, and one facing north is held by the cell to its north. A lantern's follows `hanging` alone. The six other blocks have no support, so their traits leave `support` out |
| `registry-partner` | `GET /v1/registry` | 200 | `R-SYNC-134`, `R-SYNC-135`, `R-SYNC-136`, `R-SYNC-137`, `R-SYNC-280` | The `registry` server with grass, an oak door and tall grass. Each half of the door and of the tall grass has the other half as its partner, up from the lower half and down from the upper, so the partner rules name `half` alone. The lower half stands on the block below it and has it as its support, though its upper half keeps it too, while the upper half, which stands only on its lower half, its partner, has none (`R-SYNC-137`). Grass stands on the cell below it and has no partner, so its traits leave `partner` out, and the six other blocks leave out both. Grass and tall grass are replaceable, so their traits hold `replaceable` true, while air, which the game counts replaceable too, and the five other blocks leave it out (`R-SYNC-280`) |
| `registry-unknown-parameter` | `GET /v1/registry?x=1` | 400 | `R-SYNC-7`, `R-SYNC-11` | A parameter the operation does not take, named as a parameter |
| `registry-unauthorized` | `GET /v1/registry` | 401 | `R-SYNC-3` | A request without the key |
| `registry-fault` | `GET /v1/registry` | 500 | `R-SYNC-12` | A broken invariant of the mod |
| `snapshot` | `GET /v1/snapshot?dimension=minecraft:overworld&cx=0&cz=0&count_x=4&count_z=1` | 200 | `R-SYNC-23`, `R-SYNC-26`, `R-SYNC-27`, `R-SYNC-53`, `R-SYNC-54`, `R-SYNC-55` | One chunk of each status, the `ok` one with a payload in its palette |
| `snapshot-queued-full` | `GET /v1/snapshot?dimension=minecraft:overworld&cx=0&cz=0&count_x=1&count_z=1` | 200 | `R-SYNC-26` | A complete header entry of `ffffffff` whose queued storage record is full |
| `snapshot-zero-entry-queued-record` | `GET /v1/snapshot?dimension=minecraft:overworld&cx=0&cz=0&count_x=1&count_z=1` | 200 | `R-SYNC-26` | A zero complete header entry whose queued full record has a below-full neighbor |
| `snapshot-queued-below-full-neighbor` | `GET /v1/snapshot?dimension=minecraft:overworld&cx=0&cz=0&count_x=1&count_z=1` | 200 | `R-SYNC-26` | A neighboring complete header entry of `ffffffff` whose queued storage record is below full, making the target unsafe |
| `snapshot-queued-record-absent` | `GET /v1/snapshot?dimension=minecraft:overworld&cx=0&cz=0&count_x=1&count_z=1` | 200 | `R-SYNC-302` | A nonzero complete header entry whose corrupt entry has no storage record |
| `snapshot-held-corrupt-entry` | `GET /v1/snapshot?dimension=minecraft:overworld&cx=0&cz=0&count_x=1&count_z=1` | 200 | `R-SYNC-83` | A held full chunk with a corrupt complete header entry and no storage record |
| `snapshot-short-header-no-storage-read` | `GET /v1/snapshot?dimension=minecraft:overworld&cx=0&cz=0&count_x=1&count_z=1` | 200 | `R-SYNC-80` | A short region header, unreadable without consulting storage |
| `snapshot-malformed-record` | `GET /v1/snapshot?dimension=minecraft:overworld&cx=0&cz=0&count_x=1&count_z=1` | 200 | `R-SYNC-26` | A saved record that does not decode is unreadable |
| `snapshot-invalid-count` | `GET /v1/snapshot?dimension=minecraft:overworld&cx=0&cz=0&count_x=0&count_z=1` | 400 | `R-SYNC-7`, `R-SYNC-11` | A count below 1, named as a parameter |
| `snapshot-unauthorized` | `GET /v1/snapshot?dimension=minecraft:overworld&cx=0&cz=0&count_x=1&count_z=1` | 401 | `R-SYNC-3` | A request without the key |
| `snapshot-too-many-chunks` | `GET /v1/snapshot?dimension=minecraft:overworld&cx=0&cz=0&count_x=48&count_z=45` | 422 | `R-SYNC-21` | 2,160 chunks, over the limit of 2,112 |
| `snapshot-unknown-dimension` | `GET /v1/snapshot?dimension=example:moon&cx=0&cz=0&count_x=1&count_z=1` | 422 | `R-SYNC-22` | A dimension the server does not have |
| `snapshot-too-many-chunks-unknown-dimension` | `GET /v1/snapshot?dimension=example:moon&cx=0&cz=0&count_x=48&count_z=45` | 422 | `R-SYNC-73` | 2,160 chunks in a dimension the server does not have, answered by the count |
| `snapshot-unknown-dimension-at-limit` | `GET /v1/snapshot?dimension=example:moon&cx=0&cz=0&count_x=48&count_z=44` | 422 | `R-SYNC-21`, `R-SYNC-22`, `R-SYNC-73` | 2,112 chunks, at the limit and not over it, in a dimension the server does not have, answered by the dimension |
| `snapshot-fault` | `GET /v1/snapshot?dimension=minecraft:overworld&cx=0&cz=0&count_x=1&count_z=1` | 500 | `R-SYNC-12` | A broken invariant of the mod |
| `snapshot-storage-fault` | `GET /v1/snapshot?dimension=minecraft:overworld&cx=0&cz=0&count_x=1&count_z=1` | 500 | `R-SYNC-303` | An operational device I/O failure while reading snapshot storage |
| `protections-accepted` | `PUT /v1/protections` | 200 | `R-SYNC-106`, `R-SYNC-107`, `R-SYNC-115` | Two boxes in two dimensions as the list of `harbor` at version 4, one more than the `info` case's, held and echoed |
| `protections-other-site` | `PUT /v1/protections` | 200 | `R-SYNC-106`, `R-SYNC-107`, `R-SYNC-113`, `R-SYNC-141` | One box as the list of `quarry`, a site that holds none, at version 1: it is below the 3 that `harbor` holds, and is held and echoed all the same, because a version is judged against its own site's |
| `protections-invalid-json` | `PUT /v1/protections` | 400 | `R-SYNC-6` | A body with a space after a colon |
| `protections-inverted-box` | `PUT /v1/protections` | 400 | `R-SYNC-110`, `R-SYNC-11` | A second box whose `min` is above its `max` in y, named by its member |
| `protections-unauthorized` | `PUT /v1/protections` | 401 | `R-SYNC-3`, `R-SYNC-9` | A request without the key |
| `protections-transaction-active` | `PUT /v1/protections` | 409 | `R-SYNC-112` | A transaction is running |
| `protections-stale-version` | `PUT /v1/protections` | 409 | `R-SYNC-113`, `R-SYNC-9` | Version 3 as the list of `harbor`, which that site already holds, named by its member |
| `protections-body-too-large` | `PUT /v1/protections` | 413 | `R-SYNC-109` | A body over 64 MiB, not kept |
| `protections-unknown-dimension` | `PUT /v1/protections` | 422 | `R-SYNC-111` | A first box in a dimension the server does not have, named by its `dimension` member |
| `protections-fault` | `PUT /v1/protections` | 500 | `R-SYNC-12` | A broken invariant of the mod |
| `transaction-accepted` | `POST /v1/transactions` | 202 | `R-SYNC-28`, `R-SYNC-29`, `R-SYNC-49`, `R-SYNC-63`, `R-SYNC-86` | Two units with symmetric masks, queued with nothing written and the body's fingerprint |
| `transaction-invalid-json` | `POST /v1/transactions` | 400 | `R-SYNC-4`, `R-SYNC-6` | A body with a final newline, which canonical JSON does not have |
| `transaction-invalid-key` | `POST /v1/transactions` | 400 | `R-SYNC-7`, `R-SYNC-11` | A key with a space, named by its member |
| `transaction-missing-member` | `POST /v1/transactions` | 400 | `R-SYNC-7`, `R-SYNC-74` | A cell without its `expect`, named by the cell that lacks it |
| `transaction-asymmetric-mask` | `POST /v1/transactions` | 400 | `R-SYNC-44` | A transition to dirt with no mask for dirt |
| `transaction-predicted-accepted` | `POST /v1/transactions` | 202 | `R-SYNC-86` | A grass block written over a grass block, its mask naming `snowy` under `predicted`, queued with nothing written |
| `transaction-predicted-kept` | `POST /v1/transactions` | 400 | `R-SYNC-308` | A mask that names `snowy` under `properties` and `predicted`, named by the predicted one |
| `transaction-unauthorized` | `POST /v1/transactions` | 401 | `R-SYNC-3`, `R-SYNC-9` | A request without the key |
| `transaction-active` | `POST /v1/transactions` | 409 | `R-SYNC-43` | Another transaction is running |
| `transaction-key-used` | `POST /v1/transactions` | 409 | `R-SYNC-30` | The key of `transaction-accepted` again |
| `transaction-body-too-large` | `POST /v1/transactions` | 413 | `R-SYNC-35` | A body over 64 MiB, not kept |
| `transaction-too-many-cells` | `POST /v1/transactions` | 422 | `R-SYNC-36` | More than 2,000,000 cells, not kept |
| `transaction-too-many-chunks` | `POST /v1/transactions` | 422 | `R-SYNC-89` | A second unit whose 1,025 cells lie in 1,025 chunks, named by its member |
| `transaction-too-many-chunks-reach` | `POST /v1/transactions` | 422 | `R-SYNC-89`, `R-SYNC-65` | A second unit whose cells lie in 1,024 chunks but whose reach holds 1,089 |
| `transaction-expired` | `POST /v1/transactions` | 422 | `R-SYNC-37` | A `not_after_tick` the game time has passed |
| `transaction-unknown-dimension` | `POST /v1/transactions` | 422 | `R-SYNC-38` | A dimension the server does not have |
| `transaction-invalid-cells` | `POST /v1/transactions` | 422 | `R-SYNC-39`, `R-SYNC-10` | A cell above the dimension's height, named as a cell |
| `transaction-water-unknown` | `POST /v1/transactions` | 422 | `R-SYNC-313` | A rollback of an unknown transaction expects air or running water. The server has no completed plan to reverse, so it refuses the cell before reserving the key |
| `transaction-protected` | `POST /v1/transactions` | 422 | `R-SYNC-40`, `R-SYNC-11` | Two cells in a protection, listed in request order |
| `transaction-scratch-region` | `POST /v1/transactions` | 422 | `R-SYNC-133` | A plan transaction with a cell in the scratch box |
| `transaction-fidelity-accepted` | `POST /v1/transactions` | 202 | `R-SYNC-119`, `R-SYNC-121`, `R-SYNC-86` | A fidelity run of one chest in the scratch box, queued with its purpose |
| `transaction-no-scratch-box` | `POST /v1/transactions` | 422 | `R-SYNC-118` | A fidelity run sent to the server with no scratch box, named by its `purpose` |
| `transaction-outside-scratch-box` | `POST /v1/transactions` | 422 | `R-SYNC-119`, `R-SYNC-11` | A fidelity run whose second unit lies outside the scratch box, that cell named |
| `transaction-awaiting-cleanup` | `POST /v1/transactions` | 409 | `R-SYNC-120` | A plan transaction while the run of `state-awaiting-cleanup` awaits its cleanup |
| `transaction-chunk-unavailable` | `POST /v1/transactions` | 422 | `R-SYNC-42` | A chunk that is not `ok`, named as a chunk |
| `transaction-fault` | `POST /v1/transactions` | 500 | `R-SYNC-12` | A broken invariant of the mod |
| `state-running` | `GET /v1/transactions/tx-4a4bf1e5308ef99696a19f3addd552f1da0bd339fad42d9414b7973caac05ede` | 200 | `R-SYNC-28`, `R-SYNC-45`, `R-SYNC-67`, `R-SYNC-86` | A running transaction with two cells written |
| `state-done` | `GET /v1/transactions/tx-16ab3fd7c81fdc98edd7796ec971b51c768e34f68bdb2a5ef347b4c9ad281901` | 200 | `R-SYNC-45`, `R-SYNC-46`, `R-SYNC-86` | A finished transaction and its tick |
| `state-inverse-unavailable` | `GET /v1/transactions/tx-16ab3fd7c81fdc98edd7796ec971b51c768e34f68bdb2a5ef347b4c9ad281901?inverse=true` | 409 | `R-SYNC-316` | The state of the completed plan is known but its request file is missing |
| `state-restoring` | `GET /v1/transactions/tx-748b0c01986b66ab91a53e5390fc6238144b848a0fd8874bc21cf51b76553c5d` | 200 | `R-SYNC-45`, `R-SYNC-61`, `R-SYNC-69` | A failure found at a batch, being restored |
| `state-expectation-failed` | `GET /v1/transactions/tx-315632831df46f19dffee8f1c62fcdf918ccc5d65c73a72218ab7cacd218d1e8` | 200 | `R-SYNC-60` | A cell that did not hold its `expect` before the first write |
| `state-no-safe-position` | `GET /v1/transactions/tx-73c4df68686362e437b4f7e27ac3ddb004f1766092ba4995558b68f767f9eb57` | 200 | `R-SYNC-66`, `R-SYNC-75`, `R-SYNC-76` | An entity with nowhere to go within the reach |
| `state-chunk-unavailable` | `GET /v1/transactions/tx-632010bd43b6675ffbf713224ac9b4c3490cff3345fc4b3a44609a164139723f` | 200 | `R-SYNC-69`, `R-SYNC-70`, `R-SYNC-91` | A chunk lost during the run, and two cells the restore skipped |
| `state-neighbor-unavailable` | `GET /v1/transactions/tx-026386221d674fa46ba58f6e0d75f4638c04fdd2a44da385873ebc9bea69420a` | 200 | `R-SYNC-87`, `R-SYNC-90`, `R-SYNC-92` | A neighbor chunk not safe to load as the first unit is about to be written, named as a chunk |
| `state-support-removed` | `GET /v1/transactions/tx-30415655168f44df21df8069de31da944c849a188a417a5091bb43d876d1decd` | 200 | `R-SYNC-180`, `R-SYNC-181` | A block beside a changed cell, in a chunk the plan's snapshot did not read, that would lose its support, named as a cell before anything was written |
| `state-support-removed-vertical` | `GET /v1/transactions/tx-c98ab63fc58abdf114a5aa4c672ef2ab144f31904ecffd2245109027c1a21026` | 200 | `R-SYNC-181`, `R-SYNC-260` | A lantern below a changed cell and a torch above it, in the cell's own column, that would lose their support, named as cells ascending by y before anything was written |
| `state-durability-stalled` | `GET /v1/transactions/tx-3c5241bb28c497f991085cd7673da9cf65ccb177517942a99fe06d9e4ffb8bea` | 200 | `R-SYNC-68` | A durable update stalled for 30 seconds |
| `state-stopped` | `GET /v1/transactions/tx-84a7869f33286ca9367df125de25980b77316ac81d961d684ade6d6594db6aa5` | 200 | `R-SYNC-71`, `R-SYNC-79` | A transaction the server stopped during, as it reads after the restart |
| `state-fault` | `GET /v1/transactions/tx-5ce9364e32943eddc0630fa3f429b2bbeab4b43f5df932a1556425e4e762e58e` | 200 | `R-SYNC-12`, `R-SYNC-69` | A broken invariant during the run |
| `state-invalid-id` | `GET /v1/transactions/tx-1234` | 400 | `R-SYNC-7` | An id that is not 64 hexadecimal digits |
| `state-unauthorized` | `GET /v1/transactions/tx-4a4bf1e5308ef99696a19f3addd552f1da0bd339fad42d9414b7973caac05ede` | 401 | `R-SYNC-3` | A request without the key |
| `state-unknown` | `GET /v1/transactions/tx-c897af7aac679bc013ddd3faeb65cddb7d9283e38c88591bbbea830001e5f38b` | 404 | `R-SYNC-48` | An id the mod never accepted |
| `state-fault-lookup` | `GET /v1/transactions/tx-4a4bf1e5308ef99696a19f3addd552f1da0bd339fad42d9414b7973caac05ede` | 500 | `R-SYNC-12` | A broken invariant of the mod |
| `state-awaiting-cleanup` | `GET /v1/transactions/tx-b6899e3fd1ad2089d28875f02e0ce34cee54cdb7017f6e919bf234f7bee26522` | 200 | `R-SYNC-121`, `R-SYNC-122`, `R-SYNC-123` | The fidelity run of `transaction-fidelity-accepted`, done and awaiting its cleanup |
| `state-cleanup-restoring` | `GET /v1/transactions/tx-24d9cb3eed27dbd84682d29b9c714d46353bfe8de96e28362cb9a0ec4d22bed0` | 200 | `R-SYNC-123` | A fidelity run whose cleanup is under way |
| `state-cleanup-restored` | `GET /v1/transactions/tx-311fe645fd89784739b3a14b51bf97b7f0c06f363a6679146f5bce18ab1417f6` | 200 | `R-SYNC-123`, `R-SYNC-124`, `R-SYNC-127` | A cleaned-up fidelity run whose readback found two cells that do not hold what they held before, ascending by y |
| `restore-accepted` | `POST /v1/transactions/tx-b6899e3fd1ad2089d28875f02e0ce34cee54cdb7017f6e919bf234f7bee26522/restore` | 202 | `R-SYNC-125` | The run of `state-awaiting-cleanup`, its cleanup now restoring |
| `restore-invalid-id` | `POST /v1/transactions/tx-1234/restore` | 400 | `R-SYNC-7` | An id that is not 64 hexadecimal digits |
| `restore-unauthorized` | `POST /v1/transactions/tx-b6899e3fd1ad2089d28875f02e0ce34cee54cdb7017f6e919bf234f7bee26522/restore` | 401 | `R-SYNC-3` | A request without the key |
| `restore-unknown` | `POST /v1/transactions/tx-c897af7aac679bc013ddd3faeb65cddb7d9283e38c88591bbbea830001e5f38b/restore` | 404 | `R-SYNC-130` | An id the mod never accepted |
| `restore-not-awaiting` | `POST /v1/transactions/tx-311fe645fd89784739b3a14b51bf97b7f0c06f363a6679146f5bce18ab1417f6/restore` | 409 | `R-SYNC-132` | The run of `state-cleanup-restored`, already cleaned up |
| `restore-not-fidelity` | `POST /v1/transactions/tx-16ab3fd7c81fdc98edd7796ec971b51c768e34f68bdb2a5ef347b4c9ad281901/restore` | 422 | `R-SYNC-131` | The plan transaction of `state-done` |
| `restore-fault` | `POST /v1/transactions/tx-1682cce25ece82d9a6603da7a2fca8ef02225dd611d481c13149de0ac7f37655/restore` | 500 | `R-SYNC-12` | A fidelity run awaiting cleanup whose journal cannot be read |
