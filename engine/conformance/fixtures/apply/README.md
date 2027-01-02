# Apply fixtures

Behavior fixtures for `ae apply`, which applies a plan of the site in the working directory to a
sandbox server after comparing the sandbox's protocol version and settings with those of its live
servers, the entries of `servers.json` not marked as a sandbox that serve a site the sandbox serves,
and warning of a difference, or to a live server after the live gate, and keeps a receipt of
the transaction in `receipts/`. A dry run, an apply whose
command line gives `--dry-run`, stops before payload sampling, sends only reads and leaves the site as it was.
The fixtures show the event stream, the finding lines, the exit status, the
requests each server receives and the receipt store the run leaves. Every file here is exact
bytes, so `.gitattributes` turns off line-ending conversion for the directory.

An apply compares a sandbox with its live servers or checks the live gate, takes the index lock, reads the receipt
store and reconciles each receipt without `index`. A dry run takes no lock and settles no receipt.
The apply checks ownership and `.ae/protections.json` before contacting the server for family
checks, `confirm` cells, and supports the current stage needs that earlier stages wrote.
Apply samples payload fidelity and publishes the protection list. A dry run stops after the
support check of the first unapplied stage. The fixtures in `../fidelity/` show payload sampling.
Once the receipt is done, the apply merges it into the ownership index under the lock.

## Layout

A case is a directory holding:

| Entry | Holds |
|---|---|
| `case.txt` | What the case shows, with the requirement IDs it exercises |
| `command.txt` | The arguments after `ae`, one per line |
| `site.base` | The plan directory fixture case the site starts from; absent when it is `one-box` |
| `site/` | Files laid over the starting site; absent when the starting site is enough |
| `receipts.base` | The receipt fixture case whose `receipts/` the site starts with; absent for a site with no receipts |
| `receipts.from` | The receipt fixture case whose `receipts/` the run must leave, byte for byte; it also gives the mod's answers (below). Absent for a run that changes no receipt |
| `index.base` | The index fixture case whose `index/` the site starts with, as `index/<case>`; absent for a site with no index |
| `index.from` | The index fixture case whose `index/` the run must leave, byte for byte, as `index/<case>`; absent for a run that changes no index |
| `index.lock` | An empty file, present exactly when the run leaves the empty lock file `.ae/index/lock` |
| `live.down` | An empty file, present when the live mod is stopped before the run, so that a request to its port is refused without an answer |
| `live.silent` | An empty file, present when the live server takes connections and never answers, so that a request to its port is not answered at all |
| `live.stalled` | An empty file, present when the live server sends the status line, the headers and the start of the body of its answer and then stops, so that a request to its port is answered in part and never in full |
| `sandbox-info.json`, `live-info.json` | The body of that server's answer to `GET /v1/info`; absent when the answer is the `info` case of the streamed fetch fixtures, a mod of protocol 0.2.0 |
| `sandbox-info.status`, `live-info.status` | The status of that answer; absent when it is 200 |
| `sandbox-info.<n>.json`, `live-info.<n>.json` | The body of that server's answer to its `n`th `GET /v1/info`, `n` counting from 1, instead of `sandbox-info.json` or `live-info.json`; the last is given to every later request too |
| `sandbox-lookup.<id>.json`, `live-lookup.<id>.json` | The body of that server's answer to the lookup of the receipt `<id>` of the store `receipts.base` names, which reconciliation sends; absent when that server gets no such lookup |
| `sandbox-lookup.<id>.status`, `live-lookup.<id>.status` | The status of that answer; absent when it is 200 |
| `sandbox-registry.json`, `live-registry.json` | The body of that server's answer to `GET /v1/registry`; absent when the answer is the starting site's stored registry dump, which the plan's `registry.json` is a copy of |
| `sandbox-registry.status`, `live-registry.status` | The status of that answer; absent when it is 200 |
| `sandbox-snapshot.<n>.json`, `live-snapshot.<n>.json` | The body of that server's answer to its `n`th `GET /v1/snapshot`, `n` counting from 1; the last is given to every later request too. Absent for a case whose server gets no such request, and that server then answers it 404 |
| `sandbox-snapshot.<n>.status`, `live-snapshot.<n>.status` | The status of that answer; absent when it is 200 |
| `submit.status`, `submit.json` | The status and the body of the sandbox's answer to the submission, instead of the answer `receipts.from` gives |
| `publish.status`, `publish.json` | The status and the body of each mod's answer to `PUT /v1/protections`, instead of 200 with the list it was sent |
| `protection-list.json` | The body of each `PUT /v1/protections` a mod must receive, naming the site by its `site` block (`R-SYNC-142`); absent when it is the `protection-list.json` beside the cases |
| `sandbox.requests.txt`, `live.requests.txt` | The requests that server must receive, one to a line: method, path with its query as sent when it has one, and the `Authorization` header; absent when it must receive none |
| `stdout.txt` | Standard output, byte for byte; absent when empty |
| `stderr.txt` | Standard error, byte for byte; absent when empty |
| `exit.txt` | The exit status |
| `findings.txt` | For a case without `--json`, the finding lines it prints, in order: code, cause, path or `-`, line:column or `-` |

From `engine/`, run `./gradlew :cli:conformance --tests '*ApplyConformanceTest'`.
The test starts two scripted sync mods on free ports of 127.0.0.1, `sandbox` with
the key `sandbox-key` and `live` with the key `live-key`, and runs each case in a copy of the site
with these starting files:

- the `one-box` site of the plan directory fixtures, with its plan `p-fa33de085ac59a25`, its stored
  snapshot, its stored registry dump and its `.ae/protections.json`, which lists no protection, or
  the case of those fixtures that `site.base` names, with the same stored snapshot and registry dump
  and its own plan and `.ae/protections.json`;
- a `servers.json` naming the two servers, `sandbox` marked as a sandbox and `live` not, with the
  ports of the two mods, each serving the one site, the directory the case runs in, so that
  `live` is the live server of `sandbox`;
- the files of the case's `site/` and, when the case names one, the `receipts/` of its
  `receipts.base` and the `index/` of its `index.base`.

In each file of `site/`, the test replaces `{sandbox}` with the sandbox mod's port, `{live}` with
the live mod's port and `{site}` with the absolute path of the directory the case runs in, written
as in a JSON string, before laying it over the site. The ports are free ports chosen at each run,
and the directory is a new one, so this is how a case's own `servers.json` names the two mods and
the site it serves, as
`refused-same-server`, `refused-same-server-other-entry`, `applied-no-live`, `warned-several-live`,
`refused-same-server-no-live`, `refused-same-server-several-live`, `dry-run-sandbox-sites`,
`refused-site-not-listed`, `refused-live-site-not-listed` and `refused-reconcile-site-not-listed`
do.

Both mods answer `GET /v1/info` with the `info` case of the streamed fetch fixtures, whose `tick` is
1728000, unless the case gives its own. The masks of a request take the form of the protocol its
server gives there (`R-NEAR-17`, `R-NEAR-18`). Each mod answers `GET /v1/registry` 200 with the starting
site's stored registry dump unless the case gives its own answer, and `GET /v1/snapshot` with the
case's answers for it in order. For each receipt that `receipts.from` names and the starting
store does not hold, in the order of their ids, when it has a `result`, each mod answers the next
`POST /v1/transactions` with 202 and the transaction `queued` with nothing written and the
result's `request`, and a lookup of that transaction with that result; the case's `*.requests.txt` show which mod the apply sends to. Each mod answers
`PUT /v1/protections` with 200 and the list it was sent (`R-SYNC-107`), unless the case gives its
own answer. Each list a mod receives must be the case's `protection-list.json`, or else
`protection-list.json` beside the cases: the one-box site's empty list, named `hall` after its
`site` block (`R-SYNC-142`), with the version 4, one past the info's `protection_version` of 3
(`R-SYNC-115`). A request the case does not script is
answered 404. A mod answers the lookup of a receipt of the starting store, by the transaction id
of its request's `key`, with the case's `<mod>-lookup.<id>.json` and its status. The `<id>`
names a receipt in the store from `receipts.base`. After the run, the site must hold exactly
the files it started with, except that
`receipts/` is the `receipts/` of `receipts.from` when the case has one, that when the case has an
`index.from`, `index/` is that case's `index/`, or absent when it has none, and that when the case
has an `index.lock`, the site also holds the empty lock file `.ae/index/lock`. Step 3 takes the
lock (`R-INDEX-64`), so a run that reaches it leaves the lock file whether it applies, fails or is
refused, and a run that step 1 or step 2 refuses leaves none (`R-INDEX-65`). A case with an
`index.from` also has an empty `index.lock`, since a merge holds the lock (`R-INDEX-44`).
See the [receipt](../receipt/README.md) and [ownership index](../index/README.md) guides for
checks of those stores.

## Shapes

The shapes of `fmt`, `fetch` and `plan` hold, with these events for an apply. A stream is `started`,
then `warned` when a sandbox apply has warnings, then exactly one of `finished`, `refused` or
`failed`. An apply fires no progress: it waits on one transaction, and a count read at a poll would
make the stream depend on timing.

| Event | Members besides `event` |
|---|---|
| `started` | `command` (`apply`), `plan_id` (the plan as the command line named it, which can be a prefix), `server` (the server applied to) |
| `warned` | `findings` (a finding object for each warning, in the order of `R-APPLY-27`); fired once, directly after `started`, by a sandbox apply that has a warning, and by no other |
| `finished` | `cells` (the count of cells in the receipt's request), `path` (the receipt's directory relative to the site), `plan_id`, `receipt_id` |
| `finished` of a dry run | `cells` (the count of the cells in the plan's units), `plan_id` (`R-APPLY-20`) |
| `stage_finished` | `cells`, `path`, `plan_id`, `receipt_id` as `finished` has them for the receipt of one stage, and `stage` (its index in `stages.json`); fired for each stage of a staged plan that ends `done`, in order, before the event that ends the stream |
| `finished` of a staged plan | `cells` (the count of cells the run sent, over its stages), `plan_id`; it follows the `stage_finished` of the last stage, and a run that stops at a stage that does not end `done` ends with `refused` after the `stage_finished` of the stages before it |

Without `--json`, an apply that succeeds prints `applied: <path>`, one for each stage it sends for a
staged plan, and a dry run that passes prints
`dry run passed: <plan id>` (`R-APPLY-21`), each after the finding line of each warning (`R-APPLY-27`).
A refusal prints one finding line for each finding. A finding about a receipt is placed at the receipt's directory, whatever state the receipt is left
in.

## Changes since the snapshot

The engine reads write positions with a planned expectation of plain dirt,
grass block or mycelium with no property but `snowy`, or plain vanilla
leaves with `distance`. Only changes between those soils or in leaf distance
alone replace the planned expectation with the full observed block. Modded
leaves use the packs' masks. The plan and its ID stay fixed. The receipt
keeps the submitted expectation, and a first shared claim keeps it as its
original. A confirmation accepts the same changes without a write.

The mod checks the request under its masks before the first write and
again in the tick of each batch (R-SYNC-60 and R-SYNC-61). With
`expectation_failed`, settle the failed receipt and read the first named
cell again. AE6007 reports its current block or that the read failed. If
the mod restored every cell, the message advises running the same apply
again. An empty `skipped` list and zero `written` can also follow restoration
of a partial first batch. Never submit again in the same run.

## Cells that could not be put back

A transaction that ends `failed` lists in `skipped` the cells the mod could not put back
(`R-SYNC-70`).

`R-APPLY-28`. When a transaction of an apply ends `failed` and its `skipped` is not empty, the
`AE6007` finding is followed directly by one `AE6019` `changed` finding, placed at the same receipt
directory and named by the receipt id. Each stage of a staged plan gives its own. When `skipped`
is empty there is no `AE6019` finding, and the output is the same as without this rule.

`R-APPLY-29`. An apply whose lookup of a `prepared` receipt, of an apply or of a rollback, gives
`failed` with a `skipped` that is not empty records the receipt as `failed`, as `R-RCPT-22`
requires. Once every receipt is settled the apply is refused with the `AE6019` finding of each such
receipt, in ascending order of id, whichever server the receipt was sent to, and before it sends a
protection list or a transaction. When a later receipt is refused, the findings of that refusal
come first and the `AE6019` findings follow them. A later apply does not give them again. A dry run
settles no receipt, so it gives none.

`R-APPLY-30`. The `cells` of an `AE6019` finding are the lowest 16 cells of `skipped` by y, then z,
then x, and `cells_omitted` counts the rest when there are more. Without `--json`, the finding line
is followed by one line `left: <x> <y> <z> changed` for each of those cells, and then by
`cells omitted: <n>` when `<n>` cells are not listed.

## Cases

| Case | What it shows |
|---|---|
| `applied-text` | The live server's info, then the sandbox's, then the sandbox's registry, then the site's empty protection list is published, the receipt is prepared, the transaction is sent once and followed to its end, and the receipt is the receipt fixture `applied`, merged into a site with no index, which leaves the index fixture `merged` |
| `applied-turned-stairs` | The plan of the plan directory fixture `turned-stairs`, which turns one stair over itself and builds two on air, is applied: the transaction masks the four families of the locked pack, the stair's with no property, since a cell writes its block over the same block (`R-NEAR-17`), and the receipt is the receipt fixture `applied-turned-stairs`, merged into a site with no index, which leaves the index fixture `merged-turned-stairs` |
| `applied-turned-stairs-predicted` | The same apply to a sandbox of protocol 0.3.0, beside a live server of 0.3.0: the transaction lists the stair's `shape` and the wall's post `up` under `predicted` (`R-NEAR-18`), and the receipt is the receipt fixture `applied-turned-stairs-predicted`, merged into a site with no index, which leaves the index fixture `merged-turned-stairs` |
| `applied-vanilla-lines` | The fence, pane and wall lines of the plan directory fixture `vanilla-lines`, whose site locks the vanilla block pack, are applied as `applied-text` is applied: the transaction masks the pack's 138 families (`R-RCPT-83`), and the receipt is the receipt fixture `applied-vanilla-lines`, merged into a site with no index, which leaves the index fixture `merged-vanilla-lines` |
| `applied-protections` | A site with two protections that no cell of the plan lies in publishes both, in the file's order, as the list of the site `hall` that the file names, with the version one past the info's (`R-PLAN-43` to `R-PLAN-46`, `R-SYNC-115`, `R-SYNC-142`), and is applied as `applied-text` is |
| `refused-protected` | A plan with cells inside a box of the site's `.ae/protections.json`, as a plan made before the protection was added has, is `AE5002` `protected` after both infos, with no registry request, protection list, receipt or transaction sent |
| `refused-protections-file` | A `.ae/protections.json` that is not canonical JSON is `AE6012` `not_canonical`, placed at the file, and is never sent |
| `refused-protections-members` | A `.ae/protections.json` that is canonical JSON but not the protections schema is `AE6012` `invalid_members` in the same way, before the registry request of step 5 |
| `refused-protections-no-site` | A `.ae/protections.json` with boxes and no `site`, as an earlier `ae plan` wrote it, is `AE6012` `invalid_members` in the same way, so no list is published without the name of a site block (`R-PLAN-44`, `R-PLAN-393`, `R-SYNC-142`) |
| `refused-stale-version` | A sandbox that refuses the list with 409 `stale_version` (`R-SYNC-113`), as one whose list another client changed since its info would, is `AE6001` `stale_version`, with no receipt prepared and no transaction sent |
| `applied-json` | The same apply as a JSON event stream, with `--server` before `--servers` (`R-APPLY-10`) |
| `failed-transaction` | The transaction fails with `expectation_failed`: the receipt is the receipt fixture `failed` and the finding `AE6007` is placed at it |
| `failed-not-put-back` | The transaction fails and the mod could not put two cells back: `AE6007`, then `AE6019` with a `left` line for each cell; the receipt is the receipt fixture `failed-not-put-back` (`R-APPLY-28`, `R-APPLY-30`) |
| `failed-not-put-back-json` | The same apply as a JSON event stream, the two cells in the finding's `cells` (`R-APPLY-28`, `R-APPLY-30`) |
| `failed-not-put-back-capped` | The mod could not put 20 cells back: 16 `left` lines and `cells omitted: 4`; the receipt is the receipt fixture `failed-not-put-back-capped` (`R-APPLY-30`) |
| `failed-fence-line` | The fence line of the plan directory fixture `fence-line`, whose site locks a block pack, sends the mask of its one family (`R-RCPT-83`, `R-RCPT-84`), and its transaction fails as `failed-transaction`'s does: the receipt is the receipt fixture `failed-fence-line` |
| `refused-request-expired` | A refusal that reserves no key fails the receipt with no result, the receipt fixture `refused`, with the finding `AE6006` |
| `refused-key-used` | A 409 `key_used`, a key another site sent first, fails the receipt with no result in the same way (`R-RCPT-26`), with the finding `AE6006` |
| `refused-another-request` | A 202 whose state's `request` is the fingerprint of another body is not the receipt's answer (`R-RCPT-22`): the receipt stays the receipt fixture `prepared`, nothing is looked up, and the finding is `AE6005` `invalid_members` |
| `refused-without-request` | A 202 whose state holds no `request` is not the receipt's answer either (`R-RCPT-22`), since it cannot be told from another sender's state: the receipt stays the receipt fixture `prepared`, nothing is looked up, and the finding is `AE6005` `invalid_members` |
| `applied-prefix` | A prefix of the plan id that one plan has applies that plan, as `applied-text` does, and the receipt names the plan by its id |
| `applied-prefix-json` | The same apply as a JSON event stream: `started` gives the prefix as typed, `finished` the plan's id |
| `refused-unknown-plan` | A plan id with no directory is `AE5006` `unknown`, before any request |
| `refused-unknown-prefix` | A prefix that no plan directory has is `AE5006` `unknown`, naming the prefix as given, before any request |
| `refused-ambiguous-plan` | A prefix that two plan directories have is `AE5006` `ambiguous`, naming the prefix as given, before any plan file is opened and before any request |
| `refused-empty-plan` | A plan with no unit, laid over the site by the case's `site/`, is `AE5002` `empty` (`R-RCPT-46`), before any request, with no receipt written |
| `applied-staged` | The plan directory fixture `staged-door-and-floor`, made with `--stage 2`, is sent one stage to a transaction: the checks of the whole plan once, the door's receipt with `stage` 0, a second `GET /v1/info` for the floor's request, which expires 600 ticks after the tick it answers, and the floor's receipt with `stage` 1, each merged into the index as soon as it is `done` (`R-RCPT-161`, `R-RCPT-162`, `R-RCPT-163`, `R-RCPT-165`, `R-RCPT-169`, `R-RCPT-170`); the receipts are the receipt fixture `applied-staged` |
| `applied-staged-json` | The same apply as a JSON event stream: `started`, a `stage_finished` for each stage, and `finished` (`R-RCPT-165`) |
| `failed-staged` | The floor's transaction fails with `expectation_failed`: the door's stage is applied and merged, the floor's receipt is failed, no further request is made and the finding `AE6007` is placed at it (`R-RCPT-165`); the receipts are the receipt fixture `staged-failed` |
| `failed-staged-not-put-back` | The floor's transaction fails with `durability_stalled` and its cell is not put back: the floor's `AE6007` is followed by its `AE6019`; the receipts are the receipt fixture `staged-failed-not-put-back` (`R-APPLY-28`) |
| `failed-staged-not-put-back-json` | The same apply as a JSON event stream, after the door's `stage_finished` (`R-APPLY-28`) |
| `staged-sandbox-after-live-failed` | The staged plan of `applied-staged-live`, whose every stage is applied on the live server, applied to the sandbox: it is not refused as `applied`, the sandbox's run starts at its first stage, the door's stage is applied and merged over the live server's records, the floor's transaction fails with `expectation_failed`, and no further request is made (`R-RCPT-165`, `R-RCPT-166`, `R-RCPT-204`); the receipts are the receipt fixture `staged-sandbox-after-live` and the index the index fixture `merged-staged-sandbox-after-live` |
| `applied-staged-resumed` | An apply after `failed-staged` starts at the floor, the first stage that is not applied, and sends a new receipt with a new key and no request for the door (`R-RCPT-165`, `R-RCPT-166`, `R-RCPT-170`); the receipts are the receipt fixture `staged-resumed` |
| `refused-stage-order` | The door's receipt rolled back while the floor's is `done` is `AE5002` `stage_order` (`R-RCPT-167`), after the infos and before the registry request, with no receipt written |
| `refused-staged-applied` | A plan whose every stage is applied is `AE5002` `applied` (`R-RCPT-168`), in the same place, with no receipt written |
| `refused-block-pack-read` | The `fence-line` site with an `ae.lock` that locks a component the site does not hold: the read of its block pack data after step 1 is `AE8006` `missing`, and apply refuses with that finding before any request, with no receipt written (`R-RCPT-84`, `R-RCPT-85`) |
| `refused-no-record` | A server that `servers.json` does not mark as a sandbox, with no inspection record of the plan, is `AE6011` `no_record` at the record's path, before any request and with the site as it was (`R-APPLY-4`, `R-APPLY-6`): this is QS-5 |
| `refused-no-record-json` | The same refusal as a JSON event stream: `started` names the live server, then `refused` |
| `applied-no-live` | A sandbox whose `servers.json` has no entry, not marked as a sandbox, that serves a site the sandbox serves is applied to as `applied-text` is, with no warning and no request to the live mod (`R-APPLY-13`, `R-APPLY-24`) |
| `warned-several-live` | A sandbox whose site two entries not marked as a sandbox serve is compared with each, creative's name first, and warned of once for each (`R-APPLY-13`, `R-APPLY-15`, `R-APPLY-25`, `R-APPLY-27`) |
| `refused-same-server-no-live` | A sandbox with no live server, on the port of an entry not marked as a sandbox, is `AE6003` `same_server`, before any request (`R-APPLY-23`) |
| `refused-same-server-several-live` | A sandbox with two live servers, on their port, is `AE6003` `same_server`, before any request (`R-APPLY-23`) |
| `refused-record-not-canonical` | A record that is not canonical JSON is `AE6011` `invalid_record` (`R-REVIEW-2`, `R-APPLY-4`) |
| `refused-record-schema` | A record without `by` is `AE6011` `invalid_record` (`R-REVIEW-3`, `R-APPLY-4`) |
| `refused-record-other-plan` | A record that names another plan is `AE6011` `invalid_record` (`R-REVIEW-4`, `R-APPLY-4`) |
| `refused-record-other-snapshot` | A record that names another snapshot than the plan's is `AE6011` `invalid_record` (`R-REVIEW-5`, `R-APPLY-4`) |
| `refused-record-other-render` | A record that lists a render of another plan is `AE6011` `invalid_record` (`R-REVIEW-6`, `R-APPLY-4`) |
| `refused-record-out-of-order` | A record whose renders are out of order is `AE6011` `invalid_record` (`R-REVIEW-7`, `R-APPLY-4`) |
| `refused-render-changed` | A render that is missing and a render whose bytes changed are `AE6011` `render_changed` once each, in the record's order, each at the render, before any request (`R-REVIEW-8`, `R-APPLY-5`, `R-APPLY-6`) |
| `applied-live` | A record by `maintainer` with both renders unchanged passes the gate: the live server alone receives its info and registry requests, the site's empty protection list with the version one past its info's, the submission and the lookup, and the receipt is the receipt fixture `applied-live`, which holds the record as `review.json` (`R-APPLY-7`, `R-APPLY-8`), merged into the index as `applied-text` is |
| `refused-live-protected` | A live apply the gate passes, in a site whose `.ae/protections.json` has a box that four cells of the plan lie in, is `AE5002` `protected` at step 4 as a sandbox apply is: the live server alone receives its info request, with no registry request, protection list, receipt or submission (`R-APPLY-7`) |
| `refused-live-family` | A live apply the gate passes, to a live server that gives the chest another default state, is refused at step 5 as a sandbox apply is: the live server alone receives its info and registry requests, and the finding is `AE8004` `differs` with no receipt and no submission (`R-APPLY-7`) |
| `applied-sandbox-with-record` | A sandbox apply in a site that holds a record runs no gate and keeps no `review.json`: the receipt is the receipt fixture `applied`, merged into the index as `applied-text` is (`R-APPLY-9`) |
| `refused-same-server` | A sandbox entry whose port is that of an entry not marked as a sandbox, here the live entry, is `AE6003` `same_server`, before any request: `servers.json` holds no host, so it is that server |
| `refused-same-server-other-entry` | The same refusal when the live server is another entry on another port: the sandbox shares its port with an entry not marked as a sandbox that serves another site, and it is refused all the same |
| `warned-settings` | A sandbox whose `random_tick_speed` differs from the live server's is applied to with one `AE6004` `random_tick_speed` warning naming `live`; its `saving` also differs and is not compared (`R-APPLY-25`, `R-APPLY-27`, `R-SYNC-15`) |
| `warned-settings-json` | The same as a JSON event stream with two settings that differ: one `warned` event after `started` holds the two warnings in the order of the settings (`R-APPLY-25`, `R-APPLY-27`) |
| `warned-protocol` | A sandbox of protocol 0.3.0 beside a live server of 0.2.0, with another `random_tick_speed`, is applied to with an `AE6004` `protocol` warning naming `live`, output before the `random_tick_speed` warning (`R-APPLY-25`, `R-APPLY-27`) |
| `warned-live-down` | A sandbox whose live mod is stopped is applied to with one `AE6015` `unreadable` warning naming `live` (`R-APPLY-26`, `R-APPLY-27`) |
| `warned-live-silent` | The same when the live server takes the connection and never answers: the info request is given up after 5 seconds (`R-APPLY-26`, `R-APPLY-27`) |
| `warned-live-stalled` | The same when the live server sends the headers and part of the body and then stops: the answer is given up 5 seconds after the request, the body included (`R-APPLY-26`, `R-APPLY-27`) |
| `warned-live-status` | The same when the live server answers `GET /v1/info` 500 with a fault refusal (`R-APPLY-26`, `R-APPLY-27`) |
| `warned-live-key` | The same when the live server answers 401 with an unauthorized refusal, as for a key it does not accept (`R-APPLY-26`, `R-APPLY-27`) |
| `warned-live-members` | The same when the live server answers 200 with a body that is not an info (`R-APPLY-26`, `R-APPLY-27`) |
| `warned-then-refused` | A warning is output before the refusal of a later step, which keeps its exit status of 1 (`R-APPLY-25`, `R-APPLY-27`) |
| `warned-then-refused-info` | A live server that cannot be read and a sandbox whose own info is answered 401: the `AE6015` warning is output, then the `AE6001` refusal, with exit status 1 and no lock (`R-APPLY-26`, `R-APPLY-27`) |
| `refused-info-members` | An info that is not an info is `AE6005` `invalid_members` |
| `refused-family-states` | A sandbox that gives the chest another default state is `AE8004` `differs`, naming the block and placed at the plan, with no protection list, receipt or submission |
| `refused-family-traits` | A sandbox that gives the stone a block entity is `AE8004` `differs` in the same way |
| `refused-family-unlisted` | A sandbox that lists no stone is `AE8004` `unlisted_block` |
| `refused-family-plan-unlisted` | A plan, laid over the site by the case's `site/`, whose `registry.json` lists no chest is `AE8004` `unlisted_block` though the sandbox lists it. It is the one-box plan with the chest's family taken out of its `registry.json`, so its fingerprints and its id are new |
| `refused-families` | Three changed blocks give three `AE8004` findings in the code point order of their block ids |
| `applied-other-families` | Another game version, other mods, another mod registering the stone, and changed families of blocks the plan does not name refuse nothing: the plan is applied as `applied-text` applies it |
| `applied-over-merged` | The plan applied again to a site whose index merged the first apply: the receipt `r-000000000002` ends as the receipt fixture `applied-twice` has it, and the merge retires each record of the first apply and adds its own, leaving the index fixture `merged-twice` (`R-INDEX-27`) |
| `applied-released` | The plan of `tall-grass-stacked-released` applied to a site whose index is `merged-planted-far`: the plan releases `floor`, whose records are in three chunk files, so the apply reads every chunk file of the dimension (`R-INDEX-79`), the receipt `r-000000000003` keeps the three chunks, `[[0, 0], [0, 1], [1, 0]]`, as `release_chunks` (`R-RCPT-180`), and the merge retires the 258 records of `floor` and adds the record `floor` co-owned again without it, in a chunk the plan does not write, leaving the index fixture `merged-released` (`R-INDEX-186`) |
| `applied-staged-released` | The plan of `staged-released`, made with `--stage 200`, applied in two stages to a site whose index is `merged-planted-far`: only the first stage's receipt keeps `release_chunks` and carries out the release of `tuft` (`R-RCPT-180`), leaving the index fixtures `merged-staged-released-first` and then `merged-staged-released` |
| `refused-released-since` | The plan of `tall-grass-stacked-released`, made when the index reached `r-000000000002`, applied after the `one-box` plan was applied as `r-000000000003` and gave `floor`, which the plan releases, live records with a later `since`: `AE5002` `released_since`, placed at the plan, under the lock and before the registry is asked for, so no request that changes the server is sent (`R-INDEX-187`, `R-PLAN-272`) |
| `refused-dimension-path` | A plan, laid over the site by the case's `site/`, whose dimension has a path segment `..` is `AE5002` `dimension_path` after both infos and after step 3 has taken the lock and read the receipt store, so nothing is sent (`R-INDEX-43`, `R-INDEX-64`) |
| `refused-index` | An index whose chunk file for the chunk the plan writes is not the file the manifest fingerprints is refused by the partial read with the `AE5003` finding it gives, placed at the chunk file, under the lock and before the registry is asked for (`R-INDEX-79`) |
| `refused-role-changed` | An index whose roles hold the plan's role with another class is `AE5002` `role_changed`, placed at the plan, under the lock and before the registry is asked for (`R-INDEX-42`) |
| `refused-owned` | The one-box plan, made before the site's index held anything, applied after the plan of `adopt-partly-in-place` was merged: the index holds cells that the plan writes for `footing` and `wall`, which its `elements` do not name, so it is `AE5002` `owned`, placed at the plan, under the lock and before the registry is asked for (`R-INDEX-80`) |
| `refused-owned-claim` | The plan of a `piece` element of the lowering fixtures' base site whose scoped overlay under `shapes:glaze` sets the lower half of the door, applied over the index fixture `merged-claim`: the claim retains the record of `doorway` under `core:base` but replaces the record of `paint` under its own role, which the plan's `elements` do not name, so it is `AE5002` `owned`, placed at the plan (`R-INDEX-80`, `R-INDEX-180`) |
| `refused-claimed` | The plan of the same element with a scoped surface under `shapes:surface`, applied over the same index: the claim retains both records, but one is the cell's active claim under `shapes:glaze`, so it is `AE5002` `claimed`, placed at the plan, under the lock and before the registry is asked for (`R-INDEX-182`) |
| `refused-registry-members` | A registry answer that is not a registry is `AE6005` `invalid_members` |
| `refused-registry-fault` | A 500 `fault` refusal of the registry is `AE6001` `fault` |
| `refused-registry-status` | A 404 whose refusal code the registry route does not answer with is `AE6005` `unexpected_status` |
| `applied-adopted` | The plan of the plan directory fixture `adopt-partly-in-place`, whose element `footing` adopts two cells in place: after the registry, the sandbox is asked once for the box of chunk `[0, 0]`, the one region of its `confirm` cells, the cells still hold stone, the site's empty protection list is published, and the plan is applied with its three write cells, leaving the receipt fixture `applied-adopted` with the chunk of the `confirm` cells as its `confirm_chunks`, merged into a site with no index, which leaves the index fixture `merged-adopted` with records of the write cells and the `confirm` cells |
| `refused-confirm-differs` | The sandbox gives air at a cell `footing` adopts: one `AE8009` `differs` naming `footing`, placed at the plan, with no protection list, receipt or submission |
| `refused-confirm-unknown` | The sandbox gives the chunk of `footing`'s `confirm` cells as `unsafe`: one `AE8009` `unknown_content` in the same way |
| `refused-confirm-family` | A plan with `confirm` cells that step 5 refuses with `AE8004` sends no `GET /v1/snapshot` |
| `refused-confirm-regions` | A plan, laid over the site by the case's `site/`, with `confirm` cells in three regions: one request for each, by z then x, each for the smallest box of its chunks, and the `AE8009` findings of its elements in code point order, `differs` before `unknown_content` |
| `dry-run-confirm-masked` | A plan, laid over the `fence-line` site by the case's `site/`, whose element `post` adopts the oak fence at `[5, 0, 2]` in place: the sandbox answers the re-read with that fence's `north` true, a property the mask of `oak_fence` names, so the content is equal to the cell's `from` under the masks of the read of step 1 and the dry run passes (`R-RCPT-120`, `R-RCPT-121`) |
| `refused-confirm-masked-differs` | The same plan, applied, with an answer in which the fence also has `waterlogged` true, which no mask names: the content is not equal to the cell's `from`, so the plan is refused with one `AE8009` `differs` naming `post` (`R-RCPT-121`, `R-RCPT-61`) |
| `refused-confirm-malformed-payload` | A plan, laid over the `chest-payload` site by the case's `site/`, whose element `vault` adopts the chest at `[0, 0, 0]` in place: the sandbox answers the re-read with that chest holding a payload that is valid base64 but no NBT, which equals no payload, so it is not equal to the cell's `from` and the plan is refused with one `AE8009` `differs` naming `vault` and no fault (`R-RCPT-121`, `R-RCPT-61`) |
| `refused-snapshot-stops` | The plan of `refused-confirm-regions` with a second answer that is a 500 `fault`: no third request, and the one finding `AE6001` `fault`, without the `AE8009` the first answer gives |
| `refused-snapshot-fault` | A 500 `fault` refusal of the re-read is `AE6001` `fault` |
| `refused-snapshot-status` | A 404 whose refusal code the snapshot route does not answer with is `AE6005` `unexpected_status` |
| `refused-snapshot-box` | A 200 `Snapshot` of another box than the one asked for is `AE6005` `invalid_members` |
| `refused-snapshot-dimension` | A 200 `Snapshot` of another dimension than the plan's is `AE6005` `invalid_members` |
| `refused-adopted-only` | The plan of the plan directory fixture `adopt-all-in-place`, which only confirms and releases nothing, has no unit: `AE5002` `empty` before any request, so its `confirm` cells are not read |
| `applied-index-only` | The plan of `adopt-all-in-place-released`, which only confirms and releases `floor` and `tuft`, applied to a site whose index is `merged-planted-far`: it is not empty, so the sandbox gets the registry, the one snapshot read of the `confirm` cells and then the `PUT /v1/protections` of the site's list, with no fidelity transaction and no `POST /v1/transactions`, and the receipt `r-000000000003` is written with no `request.json`, kept `confirm_chunks` and `release_chunks`, `prepared`, then `done` and merged, leaving the index fixture `merged-index-only` (`R-RCPT-190` to `R-RCPT-193`) |
| `applied-index-only-staged` | The same plan made with `--stage 100`, which has no unit and so `"stages":[]`: it is applied as an index-only receipt, not refused as `applied`, with the same requests and index (`R-RCPT-168`, `R-RCPT-190`) |
| `applied-index-only-live` | The same plan applied to the live server with the record of the live gate: the live server gets its info, its registry, the one snapshot read and the `PUT /v1/protections`, and nothing after them, and the receipt keeps `review.json` (`R-APPLY-7`, `R-APPLY-8`, `R-RCPT-193`) |
| `applied-index-only-twice` | The same plan applied again over `merged-index-only`: it releases nothing, the receipt `r-000000000004` has no `release_chunks`, and the merge retires and records again the records of `footing`, leaving the index fixture `merged-index-only-twice` (`R-RCPT-181`) |
| `refused-receipt-store` | A receipt store the reader refuses is `AE6008` named in words by what is wrong with it, placed at `receipts`, at step 3 under the lock and before any receipt is reconciled: nothing is sent after both infos (`R-INDEX-64`, `R-INDEX-66`) |
| `reconciled-done` | A receipt of the starting store left `prepared` by an answer cut off is reconciled first: the sandbox, the server the receipt names, receives one more info and the lookup, which gives the receipt's state `done`, so the receipt is done and merged, and the request is never sent again. The plan is then applied as `r-000000000002`, leaving the receipt fixture `applied-twice` and the index fixture `merged-twice` (`R-RCPT-67`, `R-RCPT-68`, `R-INDEX-67`) |
| `reconciled-merge` | A receipt of the starting store `done` without `index`, the receipt fixture `applied-not-merged`, is merged with no request sent for it, then the plan is applied as in `reconciled-done` (`R-INDEX-67`) |
| `reconciled-failed` | The lookup gives the receipt's state `failed`: the receipt is the receipt fixture `failed` and is not merged. The plan is then refused at step 4 by a protection of the case's `site/`, so the store shows only what reconciliation did (`R-RCPT-22`) |
| `reconciled-not-put-back` | The lookup gives the receipt's state `failed` with two cells the mod could not put back: the receipt is the receipt fixture `failed-not-put-back`, and the apply is refused with its `AE6019` alone before it sends anything more (`R-APPLY-29`, `R-APPLY-30`) |
| `reconciled-not-put-back-json` | The same refusal as a JSON event stream (`R-APPLY-29`) |
| `reconciled-not-put-back-other-server` | The apply names a second sandbox and the prepared receipt was sent to the first: refused with its `AE6019` all the same (`R-APPLY-29`) |
| `reconciled-rollback-not-put-back` | The prepared receipt is a rollback's, and the lookup gives it `failed` with two cells left: the apply is refused with its `AE6019` alone (`R-APPLY-29`) |
| `reconciled-two-not-put-back` | Two prepared applies both settle as `failed` with cells left: one `AE6019` for each, in ascending order of id (`R-APPLY-29`) |
| `reconciled-not-put-back-then-not-ended` | The first of two prepared applies settles as `failed` with cells left and the second has not ended: `AE6014` `not_ended`, followed by the first's `AE6019` (`R-APPLY-29`) |
| `reconciled-another-request` | The lookup gives another request's state: the receipt is failed with no result, the receipt fixture `refused`, and the plan is refused at step 4 in the same way (`R-RCPT-72`) |
| `reconciled-expired` | An info whose `tick` is past the request's `not_after_tick` and a lookup answered 404 `transaction_unknown`: the receipt is failed with no result, the receipt fixture `refused`, and the plan is refused at step 4 in the same way (`R-RCPT-27`) |
| `reconciled-rollback` | A rollback a stop interrupted, the receipt fixture `rollback-interrupted` over the index fixture `merged`, is completed with no request sent: the receipt it names is `rolled_back` and the index is unmerged, leaving the receipt fixture `rolled-back` and the index fixture `unmerged`, and the plan is refused at step 4 in the same way (`R-RCPT-80`, `R-INDEX-68`) |
| `refused-not-ended` | A lookup that gives the receipt's state `queued` is `AE6014` `not_ended`, placed at the receipt and named by its id, with the receipt `prepared` and nothing else sent or changed (`R-RCPT-71`, `R-RCPT-76` to `R-RCPT-79`) |
| `refused-not-expired` | A lookup answered 404 `transaction_unknown` after an info whose `tick` is the request's `not_after_tick` is `AE6014` `not_expired` in the same way (`R-RCPT-73`) |
| `refused-reconcile-without-request` | A lookup that gives a state with no `request` settles nothing: `AE6005` `invalid_members` at the receipt, with the receipt `prepared` (`R-RCPT-74`) |
| `refused-reconcile-lookup` | A 500 `fault` refusal of the lookup is `AE6001` `fault` at the receipt (`R-RCPT-75`) |
| `refused-reconcile-info` | An info for the receipt that is not an `Info` is `AE6005` `invalid_members` at the receipt, and no lookup is sent (`R-RCPT-70`) |
| `refused-reconcile-server` | A receipt whose `server` the case's `servers.json` no longer names is `AE8002` `unknown` at `servers.json`, before any request for the receipt (`R-RCPT-69`) |
| `refused-reconcile-site-not-listed` | A receipt whose `server` the case's `servers.json` lists only for another site is `AE8002` `site_not_listed` at `servers.json`, before any request for the receipt (`R-RCPT-69`, `R-STORE-13`) |
| `refused-site-not-listed` | A sandbox target that `servers.json` lists only for another site is `AE8002` `site_not_listed` at `servers.json`, before any request (`R-STORE-13`) |
| `refused-live-site-not-listed` | A live target that `servers.json` lists only for another site is `AE8002` `site_not_listed` at `servers.json`, before the live gate and any request (`R-STORE-13`) |
| `refused-reconcile-plan` | A receipt `done` without `index` whose plan `.ae/plans` no longer holds is `AE5006` `unknown`, placed at the plan's directory and named by the plan, with the receipt unchanged (`R-INDEX-69`) |
| `refused-reconcile-index` | A rollback a stop interrupted over an index whose chunk file is not the file the manifest fingerprints is refused by the unmerge's partial read with the `AE5003` finding it gives, and the receipt the rollback names stays `done` (`R-INDEX-70`, `R-RCPT-80`) |
| `dry-run-sandbox` | A dry run of `applied-text`: the live server's info, then the sandbox's info and registry, and nothing else; it prints that it passed, exits 0 and leaves the site as it was (`R-APPLY-17`, `R-APPLY-19`, `R-APPLY-21`) |
| `dry-run-sandbox-json` | The same dry run as a JSON event stream, with `--dry-run` first and a prefix of the plan id: `started`, then `finished` with the plan's cells and id (`R-APPLY-20`) |
| `dry-run-adopted` | A dry run of `applied-adopted` reads the region of its `confirm` cells from the sandbox, a read before step 7, and sends no protection list (`R-APPLY-17`) |
| `dry-run-sandbox-sites` | A sandbox that serves two sites takes as its live server the one entry that serves one of them, and `creek`, an entry listed before it on the live mod's port with its own key, receives no request, so the settings are not compared with the first entry not marked as a sandbox (`R-APPLY-13`, `R-APPLY-15`) |
| `dry-run-warned` | A dry run of `warned-settings` prints the warning and then that it passed, exits 0 and sends the reads of `dry-run-sandbox` (`R-APPLY-17`, `R-APPLY-20`, `R-APPLY-21`, `R-APPLY-25`, `R-APPLY-27`) |
| `dry-run-live` | A dry run of `applied-live` runs the gate, which passes, then sends the live server its info and registry requests alone, and passes (`R-APPLY-4`, `R-APPLY-17`, `R-APPLY-20`, `R-APPLY-21`) |
| `dry-run-live-other-name` | The dry run of `dry-run-live` with a record by `site-lead`, beside a `live-appliers.json` that lists `maintainer` alone, passes the gate in the same way: the gate checks the name against no list and reads no such file (`R-REVIEW-27`, `R-APPLY-4`, `R-APPLY-17`, `R-APPLY-19`, `R-APPLY-20`, `R-APPLY-21`) |
| `dry-run-no-record` | A dry run of `refused-no-record` runs the gate and is refused as that apply is, before any request (`R-APPLY-4`, `R-APPLY-6`, `R-APPLY-18`) |
| `dry-run-prepared-receipt` | A dry run of `reconciled-done`, whose store holds a `prepared` receipt: step 3's reconciliation is not part of it, so the sandbox receives no second info request and no lookup, no lock file is left and the receipt stays `prepared` (`R-APPLY-17`, `R-APPLY-19`, `R-RCPT-67`) |
| `dry-run-staged-applied` | A dry run of a staged plan whose every stage is applied is `AE5002` `applied`, as `refused-staged-applied` is (`R-APPLY-18`, `R-RCPT-168`) |
| `dry-run-stage-order` | A dry run of a staged plan in which a stage is applied past one that is not is `AE5002` `stage_order`, as `refused-stage-order` is (`R-APPLY-18`, `R-RCPT-167`) |
| `dry-run-staged-resumed` | A dry run of a staged plan whose first stage is applied and whose second stage failed. It judges the stages from the stored receipts, and rereads the wall because the first stage wrote it and the second stage needs it (`R-APPLY-17`, `R-APPLY-18`, `R-RCPT-166`, `R-RCPT-169`) |
| `dry-run-staged-live-after-sandbox-failed` | The live dry run of the staged plan of `dry-run-staged-resumed`, whose receipts all name the sandbox: no stage counts as applied on the live server, so the dry run starts at the first stage and the live server receives the snapshot request of its `confirm` cells (`R-APPLY-4`, `R-RCPT-166`, `R-RCPT-169`, `R-RCPT-204`) |
| `dry-run-staged-live-after-sandbox-applied` | The live dry run of the staged plan of `dry-run-staged-applied`, whose every stage is applied on the sandbox: it is not refused as `applied`, since no stage is applied on the live server (`R-APPLY-4`, `R-RCPT-168`, `R-RCPT-204`) |
| `applied-staged-adopting` | The plan directory fixture `staged-adopt-lever`, made with `--stage 1`, adopts two cells and builds a wall and a lever in separate stages. Apply rereads the `confirm` cells for the first stage and the wall for the second. The second receipt records the wall as its support, and each stage's merge records its own cells (`R-RCPT-100`, `R-RCPT-163`, `R-RCPT-169`, `R-RCPT-170`). The receipts are the receipt fixture `applied-staged-adopting` |
| `usage-no-arguments` | `apply` with no argument after it is `missing_option` (`R-APPLY-12`) |
| `usage-missing-plan` | An apply without a plan (`R-APPLY-12`) |
| `usage-option-first` | A first argument that starts with `-` and is none of the three options is `unknown_option` (`R-APPLY-12`) |
| `usage-invalid-plan` | A plan that is not `p-` and one to 16 lowercase hexadecimal digits (`R-APPLY-12`) |
| `usage-live-option` | `--live`, which `ae apply` does not take, is `unknown_option`, though the site holds a record the gate would pass (`R-APPLY-11`, `R-APPLY-12`) |
| `usage-dry-run-twice` | `--dry-run` given twice is `unexpected_argument` (`R-APPLY-12`) |
| `usage-dry-run-value` | `--dry-run` followed by a value is `unexpected_argument` (`R-APPLY-10`, `R-APPLY-12`) |
| `usage-missing-server` | A dry run without `--server` is `missing_option` (`R-APPLY-10`, `R-APPLY-12`) |
| `usage-server-no-value` | `--server` as the last argument, with no value, is `missing_option` (`R-APPLY-10`, `R-APPLY-12`) |
| `usage-servers-no-value` | `--servers` as the last argument, with no value, is `missing_option` (`R-APPLY-10`, `R-APPLY-12`) |
| `refused-after-release-empty` | The newly compiled adopting plan after the release omits both release fields, so its confirm-only plan is `AE5002` `empty` with no receipt and no request. The index and receipts remain unchanged (`R-INDEX-190`, `R-PLAN-270`, `R-PLAN-272`, `R-RCPT-46`) |
| `applied-co-owner-only-release` | A far record held only as gone's co-ownership is released without writing cells or sending a transaction: receipt 3 keeps release_chunks [[2,0]], and keeper's replacement has no co-owner (`R-INDEX-11`, `R-INDEX-186`, `R-INDEX-190`, `R-RCPT-180`, `R-RCPT-190`) |
| `refused-co-owner-released-since` | The unchanged old release through 2 refuses after gone returns only as co-owner since 4, before registry lookup, receipt preparation, protection publication or world-changing requests (`R-INDEX-187`, `R-PLAN-271`, `R-PLAN-272`) |
| `release-dimension-applied` | release-dimension-live applied as index-only receipt3. Only Overworld gone retires. Nether bytes/fingerprint and persistent ID1 remain unchanged, with no snapshot or world transaction (`R-INDEX-186`, `R-RCPT-180`, `R-RCPT-190`) |
| `release-mixed-applied` | release-mixed-selected applied as index-only receipt3. Exactly [coowner,live] release, keeper survives co-ownership removal and confirms one cell. All IDs and Nether bytes/fingerprints persist; no world transaction (`R-INDEX-11`, `R-INDEX-186`, `R-RCPT-81`, `R-RCPT-180`, `R-RCPT-190`) |
