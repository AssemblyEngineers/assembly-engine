# Fetch fixtures

Behavior fixtures for `ae fetch`, which reads a machine's `servers.json`, fetches a snapshot of a
box or a registry dump from a sync mod, and stores the answer in the site. They show the event
stream, the finding lines and the exit status. Every file here is exact bytes, so `.gitattributes` turns off line-ending
conversion for the directory.

## Layout

A case is a directory holding:

| Entry | Holds |
|---|---|
| `case.txt` | What the case shows |
| `command.txt` | The arguments after `ae`, one per line |
| `site/` | The working directory before the run; left out when the command reads nothing from it |
| `answer.json` | The body of the fake mod's answer; absent for an empty body |
| `answer.from` | Instead of `answer.json`, the path of a file under `engine/conformance/fixtures` whose bytes are the body |
| `answer.status` | The status of the answer; 200 when absent |
| `info.from`, `info.status` | The answer to `GET /v1/info`, which every fetch asks for before any other request (`R-STREAM-19`): the path of a file under `engine/conformance/fixtures` whose bytes are the body, the info of the streamed fetch fixtures when absent, and the status, 200 when absent |
| `request.txt` | The requests the fake mod must receive, each a request line, a line feed and the `Authorization` line, the `GET /v1/info` first; absent when the command must contact no server |
| `stored.txt` | The path of the one stored file the run adds to the site, which holds the bytes of the answer; absent when the run stores nothing |
| `locks.txt` | The lock files of the snapshot store that the run creates with the store, one path per line, each empty; absent when the run creates none, which a fetch that stores nothing or stores a registry dump does |
| `stdout.txt` | Standard output, byte for byte; absent when empty |
| `stderr.txt` | Standard error, byte for byte; absent when empty |
| `exit.txt` | The exit status |
| `findings.txt` | For a case without `--json`, the finding lines it prints, in order: code, cause, path or `-`, line:column or `-` |

A conformance test in `cli` starts a fake mod on a free port of 127.0.0.1 for each case, runs the
command in a copy of `site/`, and compares everything above. Where a file holds `{port}`, the test
writes the fake mod's port, `{closed}` is a port nothing listens on, and `{site}` is the absolute
path of the directory the command runs in, written as in a JSON string, which a `servers.json`
lists as the site its server serves. `{version}` is the version of `ae`, which an address of its
documentation holds.

## Shapes

The shapes of `fmt` hold, with these events for a fetch. A stream is `started`, then exactly one of
`finished`, `refused` or `failed`. A fetch of a box or a registry dump is one request, so it has no
`progress`; a fetch of regions has one for each tile that comes to be in the store.

| Event | Members besides `event` |
|---|---|
| `started` | `command` (`fetch snapshot` or `fetch registry`), `server` |
| `progress` | `box` (`cx`, `cz`, `count_x`, `count_z` of the tile), `done` and `total` (the tiles in the store now, this one included, and the tiles of the fetch), `path` (the tile's stored file relative to the site), `reused` (whether an earlier fetch stored it and a resumed fetch did not ask for it) |
| `finished` | `path`, the stored file relative to the site: of a fetch of regions, the manifest |

The tiles a resumed fetch reuses come first, in key order, and then the ones its stream brings, in
the order they arrive, so `done` counts up from 1 to `total` and a person or Studio that wants a tile
fetched again asks for the `box` of the one it means. A fetch that ends early has the `progress` of
the tiles it stored and then `refused`, whose finding is placed at nothing.

Without `--json`, a fetch that stores prints `stored: <path>` and nothing for `progress`. When
chunks of a stored snapshot hold no blocks, a second line says how many of how many, and how many
of them for each reason. A refusal
prints one finding line, and a failure prints a fault line on standard error whose path is the file
or the address of the server without its query.

The cases that fetch regions through a stream, with the tiles they ask for, reuse, store and write,
are in `engine/conformance/fixtures/tiled-snapshots`, and the events of three of them are pinned by
`TiledFetchCommandConformanceTest` of `cli`, which streams its answers from a scripted mod.

## Cases

Every case that reaches the fake mod uses the server `main` of the `servers.json` in its `site/`.

| Case | What it shows |
|---|---|
| `snapshot-text` | A snapshot is requested with the key and the box, and its answer is stored under its digest, in a store made with its three lock files |
| `snapshot-json` | The same fetch as a JSON event stream |
| `wrong-dimension-box` | A box outside the assembly's dimension is refused before any request |
| `wrong-dimension-region` | The same check for a tiled fetch |
| `answer-dimension` | A snapshot of another dimension is refused after the request and never stored |
| `registry-json` | A registry dump is stored under its digest |
| `refused-unauthorized` | A 401 refusal is the finding `AE6001` with cause `unauthorized`, and nothing is stored |
| `refused-info-unauthorized` | A 401 refusal of the info is mapped as one of any other request, and nothing else is asked for |
| `refused-protocol-old` | A mod at protocol 0.1.0 is refused as `AE6018` `too_old` after its info, and nothing else is asked for |
| `refused-protocol-new` | A mod at protocol 0.10.0 is later than 0.4.0 as numbers, so `AE6018` `too_new` |
| `refused-unknown-dimension` | A 422 `unknown_dimension` refusal |
| `refused-too-many-chunks` | A 422 `too_many_chunks` refusal for a box of 10,000 chunks |
| `refused-fault-json` | A 500 `fault` refusal as a JSON event stream |
| `answer-not-canonical` | A 200 answer that is not canonical JSON is not stored |
| `answer-members` | A 200 answer that does not match the registry schema is not stored |
| `answer-chunks` | A 200 snapshot whose chunks are out of order is not stored |
| `answer-status` | A 503 with no body is not stored |
| `answer-created` | A 201 with a valid registry dump is not stored, since only a 200 is the answer |
| `answer-refusal-status` | A valid refusal on a status other than its code's is not taken as that refusal |
| `answer-redirect` | A 302 is not followed: the mod receives one request |
| `refused-invalid-json` | A 400 `invalid_json` refusal |
| `refused-invalid-members` | A 400 `invalid_members` refusal |
| `servers-not-a-value` | A `servers.json` that is not a JSON value is refused, and no server is contacted |
| `servers-members` | A `servers.json` that does not match its schema is refused |
| `unknown-server` | A server name `servers.json` does not list is refused |
| `refused-site-not-listed` | A server that `servers.json` lists only for another site is refused (`R-STORE-13`), and no server is contacted |
| `servers-file-missing` | A `servers.json` that cannot be read is an I/O failure with exit status 4 |
| `server-unreachable` | A server that is not listening is an I/O failure at its address |
| `usage-missing-command` | `ae fetch` alone |
| `usage-unknown-command` | A word after `fetch` that names no file to fetch |
| `usage-missing-option` | A fetch without one of its options |
| `usage-repeated-option` | An option given twice |
| `usage-invalid-value` | A coordinate that is not a whole number |
| `usage-unknown-option` | An option the command does not take, with a word after it |
| `usage-option-without-value` | An option at the end of the line with no value |
| `usage-unexpected-argument` | A word where an option should be |
