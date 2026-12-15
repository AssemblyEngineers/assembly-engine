# Tool placement fixtures

From `engine/`, run `./gradlew :cli:conformance --tests '*ToolPlacementConformanceTest'`.
The test matches the row IDs in `cases.jsonl` to the table and compares the recorded
outcomes with the declaration, client input, front or worker behavior exercised by each row.
The fixtures project the wire and callback outcomes for a test tool on `route item`. The tool
copies the ordered cell positions to a POSITIONS member named `shape` and draws them. A box
or open sequence draws a line, a closed sequence draws an outline, and one point draws no mark.
`raw` holds exact coordinates before the named client input source snaps them. A closed sequence
submits only its vertices. Closure adds no point and does not consume the maximum count.
`keys` replays a typed sequence through Enter and Finish, including an unsubmitted coordinate.

Declarations project `gesture` out of the tool list; an empty object means the field is omitted.
An accepted request records the callback, the exact framed JSON-RPC response and the empty list of
notifications from that request. The fixture's root is `file:///site`; the only normalization
when replaying the real worker is replacing its temporary root. The terminal result projects the
committed replacement text or null for cancel. `called` distinguishes a callback refusal from a
refusal before invocation.
`retained` means the refusal did not close an open session, if any. A failed callback reports the
ended session id. Queue labels `move N` represent successive pending moves of the same point.

The finite validation checklist is: (1) declaration defaults and inclusive bounds; (2) client
snapping, cell units and input order; (3) refusal precedence and retention; (4) proposal, overlay,
commit, cancel and callback failure; (5) move coalescing.

## Cases

| Case | What it verifies |
|---|---|
| `four-argument` | Legacy constructor omits placement. |
| `six-argument` | Pick and range constructor omits placement. |
| `kernel-tool` | The handles factory omits placement. |
| `kernel-with-gesture` | Kernel sessions cannot declare placement. |
| `null-declaration` | A null optional declaration is refused. |
| `box-declaration` | A box declaration needs no position settings. |
| `open-minimum` | An open sequence can require exactly one point. |
| `closed-minimum` | A closed sequence can require exactly three points. |
| `zero-minimum` | An open sequence cannot require zero points. |
| `closure-minimum` | A closed sequence cannot require fewer than three vertices. |
| `reversed-bounds` | The maximum cannot precede the minimum. |
| `transport-maximum` | The minimum and maximum can equal the 4096-point transport bound. |
| `above-transport-maximum` | A maximum of 4097 would exceed the declared transport policy. |
| `null-first-corner` | A box input needs its first corner. |
| `null-second-corner` | A box input needs its second corner. |
| `null-point-list` | Sequence input needs a list. |
| `null-sequence-point` | Every position in that list must exist. |
| `copy-sequence` | An ordered snapshot survives clearing the source and rejects mutation. |
| `drawn-box-commit` | Pointer input snaps negative and positive halves and retains corner order. |
| `typed-box-commit` | Typed corners give the same callback and canonical edit as the pointer. |
| `closed-sequence-cancel` | Enter adds a vertex; Finish leaves unentered coordinates out and sends no closing copy. |
| `open-sequence-commit` | Open paths keep supplied order and repeats. |
| `single-point` | One point at both inclusive boundaries needs no line. |
| `coordinate-limits` | Signed 64-bit cell coordinates survive the session unchanged. |
| `coincident-corners` | A box can occupy one cell. |
| `invalid-position` | A cell position needs exactly three coordinates. |
| `extra-field` | The client cannot set closure on a submitted sequence. |
| `decimal-frame` | An integral-looking decimal still fails frame parsing. |
| `notification` | A notification does not run a placement callback. |
| `before-initialize` | Readiness wins over malformed parameters. |
| `job-before-params` | A running job wins over malformed parameters. |
| `shape-before-session` | A malformed gesture wins over an unknown session. |
| `session-before-type` | An unknown session wins over declaration checks. |
| `no-gesture` | A legacy tool cannot receive placement input. |
| `type-before-count` | A mismatched declaration wins over count and stale text. |
| `count-before-stale` | The point count is checked before file changes. |
| `above-maximum` | Too many points do not call the extension. |
| `stale` | Changed text prevents a callback and keeps the session open. |
| `default-callback` | The default refusal leaves the old state intact. |
| `callback-fails` | An exception takes the ordinary worker-failure path. |
| `invalid-proposal` | A rejected printable proposal ends the worker. |
| `move-barrier` | Pending moves coalesce on each side but not across gesture input. |
