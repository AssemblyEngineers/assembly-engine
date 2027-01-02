# Query fixtures

These conformance fixtures cover queries. A case is one run of `ae info`, of `ae query`
or of the help of one of them: the command line, the site the run starts from, what a fake mod
answers, and the expected standard output, standard error and
exit status. Every file here is exact bytes, so `.gitattributes` turns off line-ending conversion
for the directory.

## Layout

The info cases with a server file also run before world creation. They
use the same expected output, requests and unchanged files. The JSON
success case also runs in an empty destination with an absolute path to
the server file outside it. See [Checking a server before creation](../../../../contracts/worlds.md#checking-a-server-before-creation).

`findings.txt` is read by the finding catalog check, which wants a fixture that expects each code:
it holds one line for each cause of `AE8024` that some case refuses a run with, without a path or a
position. The fixture check holds it to the cases.

The directory `pool/` holds the stored files the sites of cases are made from, so that a file is
written once. Every other directory is a case, and holds one file, `case.txt`.

| Entry | Holds |
|---|---|
| `pool/snapshots/<digest>.json` | A stored snapshot, a tile or an untiled one, named by the digest of its bytes, except `bbbb...bbbb.json`, a copy of the first snapshot below whose name is not its digest, which stands for a stored file changed after it was stored |
| `pool/manifests/<digest>.json` | A manifest, named by its digest, except `cccc...cccc.json`, a copy of the manifest below whose name is not its digest |
| `case.txt` | The sections below |

`case.txt` is a list of sections. A section starts at a line `== name` and holds the lines up to the
next such line, each with its line feed.

| Section | Holds |
|---|---|
| `shows` | What the case shows, citing the requirements it verifies; required |
| `command` | The arguments after `ae`, one per line; required. `--json` first or not at all |
| `exit` | The exit status; required |
| `stdout` | Standard output, byte for byte; absent when empty. For `ae --help` it is absent, since the help of `ae` is the business of other contracts, and `line` stands in its place |
| `stderr` | Standard error, byte for byte; absent when empty |
| `site` | For `ae query`, the stored files the site holds, one to a line: `snapshot` or `manifest`, a space, and the first characters of the name of a file of the pool, as many as name one file. A site with no line has no `.ae` directory |
| `servers` | For `ae info`, the `servers.json` in the site. Absent when the file is not there. `{port}` is the port of the fake mod, `{closed}` is a port nothing listens on, and `{site}` is the absolute path of the directory the command runs in, written as in a JSON string. In the output of a case `{version}` is the version of `ae` |
| `status` | The status of the fake mod's answer; 200 when absent |
| `answer` | The body of the fake mod's answer, which is the section without its last line feed; absent for an empty body |
| `request` | The request the fake mod must receive, a request line, a line feed and the `Authorization` line; absent when the command must contact no server |
| `line` | For the help of `ae`, the lines it must hold for these commands |

A conformance test in `cli` runs every case in a copy of the site the sections make: the snapshots
and manifests of `site` in `.ae/snapshots/` and `.ae/manifests/`, and `servers.json`. It starts a
fake mod on a free port of 127.0.0.1 for a case that has a `servers` section and a reachable port,
and compares the standard output, the standard error, the exit status and the request. Every run
must leave the site as it began, and a run of `ae query` must open no connection.

## The pool

All of the snapshots are in the dimension `minecraft:overworld` and have 16 layers from `min_y` 0
unless they say otherwise. Their names start with the characters a `site` line uses.

| File | Holds |
|---|---|
| `a04f...` (`flat`) | One chunk, tick 1000. Layer 0 is stone. Layer 1 has oak stairs at x 0 to 2 of row z 0, two chests of one block and state with different payloads at x 5 and 6 of row z 2, and air elsewhere. The layers above are air. The snapshot's palette lists stone first |
| `ab36...` (`east`) | The chunk east of `flat`, tick 1500. Layer 0 is dirt and the rest is air. It is the second tile of the manifest |
| `be2a...` (manifest) | The manifest of `flat` and `east`: tick 1000, the least of its tiles, which is the first tile's |
| `e1e2...` | `flat` at tick 1500, a tile |
| `a8fa...` | `east` at tick 1000, a tile |
| `d744...` (manifest) | The manifest of `e1e2` and `a8fa`: tick 1000, the least of its tiles, which is the second tile's, and the same view as `be2a` |
| `8d44...` (`whole`) | One snapshot of two chunks, tick 2000, with the cells of `flat` and `east`: the same view as the manifest |
| `c807...` (`partial`) | `flat` and, east of it, a chunk with the status `ungenerated`, tick 3000 |
| `5af2...` (`deep`) | One chunk in the dimension `minecraft:the_end` at chunk -1,-1, with `min_y` -16 and 32 layers, tick 500: bedrock at its lowest layer, air above, and obsidian at x -1, y 0, z -1, the last cell of the chunk in its layer |
| `4d5e...` (`column`) | One chunk, tick 4000, with iron at x 0, y 0, z 1, gold at x 0, y 1, z 0, stone elsewhere in layer 0, air elsewhere in layer 1 and above |
| `bbbb...` | The bytes of `flat` under a name that is not their digest |
| `cccc...` | The bytes of the manifest under a name that is not their digest |

## Cases

The `shows` section of each case cites the requirements of its row and no others. The gate refuses
a case that cites a requirement its run does not exercise.

| Case | Requirements | What it shows |
|---|---|---|
| `info-text` | `R-QUERY-1`, `R-QUERY-5`, `R-QUERY-6`, `R-QUERY-8`, `R-QUERY-9`, `R-QUERY-10` | A finished info as text, the dimensions in the order of the info, one request with the key |
| `info-predicting-text` | `R-QUERY-1`, `R-QUERY-5`, `R-QUERY-6`, `R-QUERY-8`, `R-QUERY-9`, `R-QUERY-10` | A mod of protocol 0.3.0 is taken too (`R-SYNC-309`), and the protocol printed is the server's |
| `info-json` | `R-QUERY-1`, `R-QUERY-5`, `R-QUERY-7`, `R-QUERY-8` | The same as a JSON stream, with the options in the other order, and without the tick, settings, scratch box and protection version |
| `info-refused-unauthorized` | `R-QUERY-5`, `R-QUERY-9`, `R-QUERY-10` | A 401 refusal is `AE6001` `unauthorized` |
| `info-refused-too-old` | `R-QUERY-5`, `R-QUERY-7` | An info of protocol 0.1.0 is `AE6018` `too_old`, as a JSON refusal |
| `info-refused-too-new` | `R-QUERY-5`, `R-QUERY-9` | An info of protocol 0.10.0 is `AE6018` `too_new`: versions compare as numbers |
| `info-refused-invalid-members` | `R-QUERY-5`, `R-QUERY-9` | A 200 of protocol 0.2.0 that is not an `Info` is `AE6005` `invalid_members` |
| `info-refused-unexpected-status` | `R-QUERY-5`, `R-QUERY-9` | A 503 with no body is `AE6005` `unexpected_status` |
| `info-refused-other-status` | `R-QUERY-5`, `R-QUERY-9` | An unauthorized refusal on a 403 is `AE6005` `unexpected_status` |
| `info-refused-dimensions-unordered` | `R-QUERY-5`, `R-QUERY-9` | Dimensions not ascending by id make the info no `Info`: `AE6005` `invalid_members`, not sorted. The break is between the second and third of four |
| `info-refused-dimensions-repeated` | `R-QUERY-5`, `R-QUERY-9` | A dimension listed twice is no `Info` either, between the second and third of four |
| `info-refused-fault` | `R-QUERY-5`, `R-QUERY-9` | A 500 `fault` refusal is `AE6001` `fault` |
| `info-refused-invalid-json` | `R-QUERY-5`, `R-QUERY-9` | A 400 `invalid_json` refusal is `AE6001` `invalid_json` |
| `info-refused-bad-members` | `R-QUERY-5`, `R-QUERY-9` | A 400 `invalid_members` refusal is `AE6001` `invalid_members` |
| `info-refused-not-json` | `R-QUERY-5`, `R-QUERY-9` | A 200 whose body is not JSON is `AE6005` `invalid_members` |
| `info-refused-not-canonical` | `R-QUERY-5`, `R-QUERY-9` | A valid `Info` of 0.2.0 with a space after a colon is not canonical JSON: `AE6005` `invalid_members` |
| `info-refused-not-canonical-old` | `R-QUERY-5`, `R-QUERY-9` | The same body of protocol 0.1.0 is `AE6005` `invalid_members`, not `AE6018` `too_old`: the canonical reading comes first |
| `info-refused-protocol-not-version` | `R-QUERY-5`, `R-QUERY-9` | A protocol of 0.01.0 is no version: `AE6005` `invalid_members` |
| `info-refused-created` | `R-QUERY-5`, `R-QUERY-9` | A 201 with a valid `Info` is `AE6005` `unexpected_status` |
| `info-servers-missing` | `R-QUERY-4`, `R-QUERY-10` | A `servers.json` that is not there is an I/O failure with exit status 4 |
| `info-servers-not-a-value` | `R-QUERY-4` | A `servers.json` that is not a JSON value is `AE8001` `not_a_value` |
| `info-servers-members` | `R-QUERY-4` | A server without its port is `AE8001` `invalid_members` |
| `info-unknown-server` | `R-QUERY-4` | A server name the file does not list is `AE8002` `unknown` |
| `info-site-not-listed` | `R-QUERY-4` | A server that lists other sites is `AE8002` `site_not_listed` |
| `info-unreachable-text` | `R-QUERY-9`, `R-QUERY-10` | A server that is not listening is an I/O failure at its address |
| `info-unreachable-json` | `R-QUERY-7`, `R-QUERY-10` | The same as a `failed` event |
| `info-usage-unexpected-argument` | `R-QUERY-2`, `R-QUERY-3` | A word where an option is due |
| `info-usage-unknown-option` | `R-QUERY-2`, `R-QUERY-3` | An option `info` does not take |
| `info-usage-repeated-option` | `R-QUERY-2`, `R-QUERY-3` | A second `--servers` with no value |
| `info-usage-option-without-value` | `R-QUERY-2`, `R-QUERY-3` | An option at the end with no value |
| `info-usage-missing-option` | `R-QUERY-2`, `R-QUERY-3` | A line without `--server` |
| `info-usage-json-help` | `R-QUERY-2`, `R-QUERY-3`, `R-HELP-3` | With `--json`, `--help` is an unknown option |
| `info-help` | `R-QUERY-24`, `R-HELP-1`, `R-HELP-2` | The help of `ae info` |
| `info-help-after-options` | `R-QUERY-24`, `R-HELP-1`, `R-HELP-2` | `--help` after other options asks for help |
| `query-help` | `R-QUERY-25`, `R-HELP-1`, `R-HELP-2` | The help of `ae query` |
| `root-help` | `R-QUERY-26`, `R-HELP-2` | The lines `ae --help` holds for the two commands |
| `query-text-runs` | `R-QUERY-11`, `R-QUERY-15`, `R-QUERY-16`, `R-QUERY-18`, `R-QUERY-19`, `R-QUERY-21`, `R-QUERY-22` | Runs along x that stop at the end of a row, two chests whose payloads differ, a palette in the order of first use that leaves stone out |
| `query-json-digest` | `R-QUERY-11`, `R-QUERY-15`, `R-QUERY-16`, `R-QUERY-20` | The same box as a JSON stream, by a whole digest, with the options in another order |
| `query-single-cell` | `R-QUERY-15`, `R-QUERY-18`, `R-QUERY-19` | A box of one cell, a selector after `sha256:`, a payload |
| `query-order-yz` | `R-QUERY-18` | The cells are taken y first and then z |
| `query-unknown-not-ok` | `R-QUERY-17` | Cells of a chunk that is not ok are unknown |
| `query-unknown-no-chunk` | `R-QUERY-17` | Cells in no chunk are unknown, with a negative x |
| `query-unknown-below` | `R-QUERY-17` | Cells below the lowest layer are unknown |
| `query-unknown-above` | `R-QUERY-17` | Cells above the top layer are unknown, the top layer known |
| `query-unknown-above-deep` | `R-QUERY-17` | The same in a snapshot that starts at y -16, whose top is y 15 |
| `query-unknown-json` | `R-QUERY-17`, `R-QUERY-20` | Unknown cells in a JSON stream: a null run and the count |
| `query-unknown-all` | `R-QUERY-17` | A box wholly outside the snapshot |
| `query-tiled-json` | `R-QUERY-15`, `R-QUERY-17`, `R-QUERY-20`, `R-QUERY-23` | A box across two tiles of a manifest |
| `query-tiled-least-tick` | `R-QUERY-15`, `R-QUERY-20` | The tick of a manifest is its least tick, the second tile's here |
| `query-untiled-json` | `R-QUERY-20`, `R-QUERY-23` | The same box in an untiled snapshot of the same view |
| `query-deep-json` | `R-QUERY-20` | The dimension of the snapshot, a lowest layer below zero, negative coordinates |
| `query-size-at-cap` | `R-QUERY-14`, `R-QUERY-21` | A box of exactly 262,144 cells |
| `query-size-past-cap` | `R-QUERY-14`, `R-QUERY-21`, `R-QUERY-22` | One cell more than the bound along x is `AE8024` |
| `query-size-past-cap-y` | `R-QUERY-14` | One cell more than the bound along y |
| `query-size-past-cap-z` | `R-QUERY-14` | One cell more than the bound along z |
| `query-size-product-json` | `R-QUERY-14`, `R-QUERY-20` | The count is the product of the sides, each counted as max minus min plus one; a corner written `-0,00,0` is named and printed as `0,0,0` |
| `query-size-overflow-64` | `R-QUERY-13`, `R-QUERY-14` | 2 to the 96 cells, at the limits of the coordinates: a count kept in 32 bits or in 64 bits wraps to zero |
| `query-size-before-selector` | `R-QUERY-14` | The size is decided before the selector is looked up |
| `query-selector-unknown` | `R-QUERY-15`, `R-QUERY-22` | A selector no file starts with |
| `query-selector-no-store` | `R-QUERY-15` | A site with no `.ae` directory |
| `query-selector-ambiguous` | `R-QUERY-15` | A prefix of two stored snapshots |
| `query-selector-ambiguous-both` | `R-QUERY-15` | A prefix of a stored snapshot and a manifest |
| `query-selector-misnamed` | `R-QUERY-15` | A stored snapshot whose name is not its digest is `AE8003` `misnamed`, placed at its file |
| `query-selector-sha256-refused` | `R-QUERY-15`, `R-QUERY-20` | A refused selector after `sha256:` is named by its digits, and `started` gives it as written |
| `query-manifest-misnamed` | `R-QUERY-15`, `R-QUERY-20` | A manifest whose name is not its digest is `AE8017` `misnamed`, placed at its file |
| `query-manifest-missing-tile` | `R-QUERY-15`, `R-QUERY-20` | A manifest whose tile is not in the site |
| `query-usage-unexpected-argument` | `R-QUERY-3`, `R-QUERY-12` | A word where an option is due |
| `query-usage-unknown-option` | `R-QUERY-3`, `R-QUERY-12` | An option `query` does not take |
| `query-usage-repeated-option` | `R-QUERY-3`, `R-QUERY-12` | A second `--max` with no value |
| `query-usage-option-without-value` | `R-QUERY-3`, `R-QUERY-12` | An option at the end with no value |
| `query-usage-missing-option` | `R-QUERY-3`, `R-QUERY-12` | A line without `--max` |
| `query-usage-bad-snapshot` | `R-QUERY-3`, `R-QUERY-12`, `R-QUERY-13` | A selector in capitals |
| `query-usage-snapshot-too-long` | `R-QUERY-3`, `R-QUERY-12`, `R-QUERY-13` | A selector of 65 digits |
| `query-usage-snapshot-prefix-only` | `R-QUERY-3`, `R-QUERY-12`, `R-QUERY-13` | `sha256:` with no digit |
| `query-usage-bad-coordinate-count` | `R-QUERY-3`, `R-QUERY-12`, `R-QUERY-13` | A corner of two coordinates, with `--json` and no event |
| `query-usage-bad-coordinate-digits` | `R-QUERY-3`, `R-QUERY-12`, `R-QUERY-13` | A space inside a corner |
| `query-usage-coordinate-plus` | `R-QUERY-3`, `R-QUERY-12`, `R-QUERY-13` | A plus sign in a coordinate |
| `query-usage-coordinate-out-of-range` | `R-QUERY-3`, `R-QUERY-12`, `R-QUERY-13` | A coordinate past the largest 32-bit integer, on x |
| `query-usage-coordinate-above-range-y` | `R-QUERY-3`, `R-QUERY-12`, `R-QUERY-13` | The same on y |
| `query-usage-coordinate-below-range` | `R-QUERY-3`, `R-QUERY-12`, `R-QUERY-13` | A coordinate below the smallest 32-bit integer, on z |
| `query-usage-min-greater-x` | `R-QUERY-3`, `R-QUERY-12`, `R-QUERY-13` | The lowest corner past the highest on x alone |
| `query-usage-min-greater-y` | `R-QUERY-3`, `R-QUERY-12`, `R-QUERY-13` | The same on y alone |
| `query-usage-min-greater-z` | `R-QUERY-3`, `R-QUERY-12`, `R-QUERY-13` | The same on z alone |
| `query-usage-value-before-missing` | `R-QUERY-3`, `R-QUERY-12`, `R-QUERY-13` | A bad value is found before the missing options |
| `query-usage-help-as-value` | `R-QUERY-3`, `R-QUERY-12`, `R-QUERY-13`, `R-HELP-1` | `--help` after an option is its value |

## What the fixtures do not show

- That a run writes no file, takes no lock and reads no other file (`R-QUERY-6`, `R-QUERY-16`), and
  that `ae query` sends no request. The conformance test compares the site before and after each
  run and sees every connection a run opens.
- The exit status 3 of an engine fault, and the exit status 4 of `ae query` when a file of the
  snapshot cannot be read (`R-QUERY-22`), which a folder of fixtures cannot bring about.
- A reader refusal of a stored snapshot or a manifest other than the ones above: `ae query` gives
  the reader's finding.
