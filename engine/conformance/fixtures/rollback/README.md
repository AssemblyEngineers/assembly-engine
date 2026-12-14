# Rollback fixtures

These conformance fixtures cover `ae rollback`, which
rolls back one apply receipt of the site in the working directory, on a sandbox server or on the
live server it was applied to, and keeps a receipt of the rollback in `receipts/` as
the receipt records. They show the event
stream, the finding lines, the exit status, the requests each server receives and the receipt store
the run leaves. Every file here is exact bytes, so `.gitattributes` turns off line-ending
conversion for the directory.

## Layout

A case is a directory holding:

| Entry | Holds |
|---|---|
| `case.txt` | What the case shows |
| `command.txt` | The arguments after `ae`, one per line |
| `receipts.base` | The receipt fixture case whose `receipts/` the site starts with; absent for a usage error |
| `receipts.from` | The receipt fixture case whose `receipts/` the run must leave, byte for byte; it also gives the mod's answers (below). Absent for a run that changes no receipt |
| `index.base` | The index fixture case whose `index/` the site starts with; absent for a site with no index, and for a run that does not reach the index |
| `index.settled` | The index fixture case whose `index/` reconciliation leaves before the rollback decides, when reconciliation merges or unmerges and the rollback then goes on to its own unmerge; absent for every other run |
| `index.from` | The index fixture case whose `index/` the run must leave, byte for byte; absent for a run that leaves the index as it was |
| `site.base` | The plan directory fixture case the site starts from, without its `.ae/plans/`; absent when it is `one-box` |
| `site/` | Files laid over that site, such as an `ae.lock`; absent when there are none |
| `site.plans` | The plan directory fixture cases whose `.ae/plans/` the site keeps, one to a line, so that reconciliation can merge a done apply; absent when the site holds no plan |
| `sandbox-info.json` | The body of the sandbox's answer to `GET /v1/info`; absent when the answer is the `info` case of the sync protocol fixtures |
| `sandbox-info.<n>.json` | The body of the sandbox's answer to the nth `GET /v1/info` of the run, for n from 1 and the last repeated, instead of `sandbox-info.json`, for a run that asks for the info more than once; absent otherwise |
| `sandbox-lookup.<id>.json` | The body of the sandbox's answer to the lookup of the receipt `<id>` of the store `receipts.base` names, which reconciliation sends (`R-RCPT-68`); absent when the sandbox gets no such lookup |
| `sandbox-lookup.<id>.status` | The status of that answer; absent when it is 200 |
| `submit.status`, `submit.json` | The status and the body of the answer to the submission, instead of the answer `receipts.from` gives |
| `live-snapshot.<n>.json` | The body of the live server's answer to the nth `GET /v1/snapshot` of the run, for n from 1; absent for a run that sends none |
| `live-snapshot.<n>.status` | The status of that answer; absent when it is 200 |
| `sandbox.requests.txt` | The requests the sandbox must receive, one to a line: method, path and the `Authorization` header; absent when it must receive none |
| `live.requests.txt` | The requests the live server must receive, in the same form; absent when it must receive none |
| `stdout.txt` | Standard output, byte for byte; absent when empty |
| `stderr.txt` | Standard error, byte for byte; absent when empty |
| `exit.txt` | The exit status |
| `findings.txt` | For a case without `--json` that prints findings, the finding lines it prints, in order: code, cause, path or `-`, line:column or `-` |

A conformance test starts two scripted sync mods on free ports of 127.0.0.1, `sandbox` and `live`,
neither of which checks a key, and runs every case in a copy of the site with these starting files:

- the site of the plan directory fixture case `site.base` names, which is `one-box` when the case
  has none, without its `.ae/plans/` directory, so that a rollback that read a plan to build its
  own request would fail (`R-RCPT-37`), and with the `.ae/plans/` of the plan directory fixture
  cases the case's `site.plans` names, which only a reconciliation that merges a done apply reads
  (`R-INDEX-67`), and then the files of the case's `site/`;
- a `servers.json` naming five servers: `sandbox` marked as a sandbox with the sandbox mod's port
  and the key `sandbox-key`, `sandbox-copy` marked as a sandbox with the sandbox mod's port and the
  key `sandbox-copy-key`, `live` not marked as a sandbox with the live mod's port and the key
  `live-key`, `live-copy` marked as a sandbox with the live mod's port and the key
  `live-copy-key`, so that only its port makes it the live server, and `elsewhere` marked as a
  sandbox with the sandbox mod's port and the key `elsewhere-key`. Each serves the one site, the
  directory the case runs in, except `elsewhere`, which serves `/home/maintainer/sites/dock`;
- the `receipts/` of the case's `receipts.base`;
- the `index/` of the case's `index.base`.

The mod the command line's `--server` reaches, the live mod for `live` and `live-copy` and the
sandbox mod for any other, answers `GET /v1/info` with the `info` case of the sync protocol fixtures
unless the case gives its own. For each rollback receipt that `receipts.from` holds and
`receipts.base` does not and that has a `result`, that mod answers `POST /v1/transactions`, in the
order of the receipt ids, with 202 and the transaction `queued` with nothing written, and a lookup
of the transaction with that result. It answers `GET /v1/snapshot` with the case's
`live-snapshot.<n>.json` in the order of the requests. It answers the
lookup of a receipt of the store the case starts with as the case's `sandbox-lookup.<id>.json`
says. A request the case does not script is answered 404. Each mod must receive exactly the requests
the case's file for it gives. After the run, the site must hold exactly the files it started with, except that
`receipts/` is the `receipts/` of `receipts.from` when the case has one, that a case with
`index.from` leaves the `index/` of that case, and that every case but a usage error leaves the
empty `.ae/index/lock` that the rollback takes before it reads the store (`R-INDEX-150`).

## Shapes

The shapes of `fmt`, `fetch` and `apply` hold, with these rollback events:

| Event | Members besides `event` |
|---|---|
| `started` | `command` (`rollback`), `receipt_id` (the id the command line names), `server` |
| `finished` | `cells` (the count of cells in the rollback receipt's request), `path` (the rollback receipt's directory relative to the site), `receipt_id` (the rollback receipt's id), `rolls_back` |
| `stage_finished` | `cells`, `path`, `receipt_id` as `finished` has them for the rollback receipt of one stage, `rolls_back` (the stage receipt it undid) and `stage` (that receipt's `stage`); fired with `--stage` for each rollback receipt that ends `done`, in order, before the event that ends the stream |
| `finished` with `--stage` | `cells` (the count of cells over the rollback receipts the run sent), `rolls_back` (the id the command line names); a run that stops at a receipt it cannot roll back ends with `refused` or `failed` after the `stage_finished` of the stages before it |

`finished` without `--stage` and `stage_finished` also hold `left`, that member of the rollback
receipt, when it has one. Without `--json`, a rollback that succeeds prints `rolled back: <path>`,
one for each rollback receipt that ends `done` with `--stage`, each followed by one line
`left: <x> <y> <z> <cause>` for each member of that receipt's `left`.

## The check

The `rollbackFixtures` task checks every case with a validator of its own, independent of every
implementation. It reads the command line. For a command line it accepts
it first settles the receipts of the store of `receipts.base` that have no `index` and are
`prepared` or `done`, one at a time in order of id: for a prepared
receipt the requests of `R-RCPT-68` and its outcome from the info of the case and the case's
`sandbox-lookup` answer, `AE6014`, `AE6005` or the new state; for a done apply receipt a merge,
which needs a plan among those `site.plans` names, and for a done rollback receipt an unmerge after
the partial read of the named receipt's chunks of the index of `index.base`. It does not compute
the manifest a merge or an unmerge writes: a receipt that gains `index` has the one `receipts.from`
gives it, and an index that reconciliation leaves must be read by the index reader against the
settled store. It then computes the decision from the settled store, the receipt id
and the server. A store is one the reader refuses exactly when its receipt fixture case breaks a
requirement `R-RCPT-45` lists. It makes ownership decisions with the
reference model of the index that the `indexFixtures` task uses: the positions of each request
from its `request.json`, and the partial read of the index reconciliation leaves (`index.settled`,
or `index.from`, or `index.base`) over the chunks of the named receipt's request, with its
acceptance files. A run that sends no rollback must leave the settled store and index, in
`receipts.from` and `index.from`. For a rollback that ends `done`, it checks that `index.from`
names the index that the model's unmerge of the whole index before it leaves, and that the new
receipt's `index.after` is the fingerprint of that index's manifest. For a rollback that is sent,
it checks that the store of `receipts.from` is the settled store with one new rollback receipt
naming the receipt, whose request expires 600 ticks after the sandbox's info and whose `masks` are
the named request's with the post property of each family that the site's block pack data declares
a post for added (`R-ROLLBACK-160`), and with the named receipt `rolled_back` exactly when the new
receipt is `done`. It reads the block pack data of the case's site, the `site.base` case's lock and
component jars with the files of `site/` over them, with the reader of the `blockPacksFixtures`
task, and a read that gives findings is the refusal of `R-ROLLBACK-161`, which comes after the
sandbox is chosen and before the sandbox's first request. For a refused submission, it checks that `submit.json` is a `Refusal`,
that `submit.status` is the status the protocol's `POST /v1/transactions` gives the refusal's
code, and that the new receipt is `failed` after a refusal of `R-SYNC-31` or `key_used` and
`prepared` after any other. With `--stage` it lists the stage receipts of the named receipt's plan
and server that are done from the settled store, last stage first, and rolls them back one after another: it
decides each receipt after the first from the store with the rollback receipts and the states
before it and from the index the unmerge before it left, takes the nth `GET /v1/info` for the nth
rollback receipt, and holds the store of `receipts.from` to one rollback receipt for each receipt it
sent, and `index.from` to the index of the last unmerge. For a server not marked as a sandbox it
makes the decisions of `R-ROLLBACK-202` and `R-ROLLBACK-203` from the case's `site/`, computes the
changed cells from the `live-snapshot` answers under the masks the rollback sends (`R-ROLLBACK-160`),
and holds each new receipt's `left` to what they and the `support_removed` failures before it give,
each request that is sent to expire 600 ticks after the info taken after the reads, and each
receipt to the bytes of the record as `review.json`. From the outcome and the catalog's message templates it computes the exact standard output,
standard error, exit status, findings and requests, and holds the case's files to them. It also
checks that the table below lists exactly the case directories, that each requirement a row cites
is recognized, that every requirement has a case, and that a case shows a refusal
outside `R-SYNC-31` and other than `key_used` leaving the new receipt `prepared`, which
`refused-fault` does and which its `R-ROLLBACK-14` alone does not keep, and it fails when there
are no cases.

## Cases

| Case | Requirements | What it shows |
|---|---|---|
| `rolled-back-text` | `R-ROLLBACK-1`, `R-ROLLBACK-2`, `R-ROLLBACK-5`, `R-ROLLBACK-10`, `R-ROLLBACK-11`, `R-ROLLBACK-12`, `R-ROLLBACK-19`, `R-ROLLBACK-20`, `R-ROLLBACK-80` | The applied receipt rolled back with no plan in the site; the store is the receipt fixture `rolled-back`. No refusal comes from a block beside, above or below a cell that keeps its support, and the rollback sends the cells of the applied request alone |
| `rolled-back-stage-last` | `R-ROLLBACK-12`, `R-ROLLBACK-141` | The last stage of the plan of `staged-door-and-floor`, the floor's receipt `r-000000000002`, rolled back with no `--stage` while the door's stage stays done: no stage comes after it, so `later_stage` does not hold, and the store is the receipt fixture `staged-last-rolled-back` over the index fixture `unmerged-staged-last` |
| `refused-later-stage` | `R-ROLLBACK-6`, `R-ROLLBACK-26`, `R-ROLLBACK-141` | The door's receipt, stage 0, with the floor's, stage 1, still done is `AE6009` `later_stage`, with no request: the stages are undone last first |
| `rolled-back-stages` | `R-ROLLBACK-140`, `R-ROLLBACK-143`, `R-ROLLBACK-144`, `R-ROLLBACK-145`, `R-ROLLBACK-150` | `--stage` with the door's receipt rolls back the floor's stage and then the door's: a `GET /v1/info` for each, which answers `tick` 1728000 and then 1728100, one rollback receipt and one transaction for each, and an unmerge for each, so the store is the receipt fixture `staged-rolled-back` and the index the index fixture `unmerged-staged-all`; the text output has a `rolled back:` line for each receipt |
| `rolled-back-stages-json` | `R-ROLLBACK-1`, `R-ROLLBACK-147`, `R-ROLLBACK-148`, `R-ROLLBACK-149` | The same rollback named by the floor's receipt as a JSON event stream: `started` with the id the command line names, a `stage_finished` for each rollback receipt with the stage it undid, and `finished` with the cells of both and the id the command line names |
| `rolled-back-stages-resumed` | `R-ROLLBACK-143`, `R-ROLLBACK-144` | `--stage` after the floor's stage was rolled back, naming the floor's receipt, which is `rolled_back`: the receipt only names the plan, so the stage that is still done, the door's, is rolled back alone, with the info answering `tick` 1728100, and the store is the receipt fixture `staged-rolled-back` |
| `rolled-back-stages-other-plan` | `R-ROLLBACK-143`, `R-ROLLBACK-144` | The store also holds a done stage of another plan, the stage 0 receipt `r-000000000003` of `staged-adopt-lever`, which the receipt fixture `staged-and-other-plan` merged into the index: `--stage` with the door's receipt rolls back the floor's stage and the door's and sends nothing for the other plan's, though it is done and has a stage 0 of its own; the store is the receipt fixture `staged-and-other-plan-rolled-back` and the index the index fixture `unmerged-staged-other-plan-all` |
| `rolled-back-stages-after-live-apply` | `R-ROLLBACK-143`, `R-ROLLBACK-144` | The staged plan is done in both stages on the live server and in its first stage on the sandbox, whose second stage failed (the receipt fixture `staged-sandbox-after-live`): `--stage` with the sandbox's door receipt rolls back the one stage the sandbox holds and nothing of the live server's, though its second stage is done, after a `GET /v1/info` that answers `tick` 1728100; the store is the receipt fixture `staged-sandbox-after-live-rolled-back` and the index the index fixture `unmerged-staged-sandbox-after-live` |
| `rolled-back-stage-after-live-apply` | `R-ROLLBACK-12`, `R-ROLLBACK-141` | The same store, with the sandbox's door receipt rolled back with no `--stage`: the live server's second stage is done after it and the sandbox's is not, so the receipt is not `later_stage`; the store and the index are those of `rolled-back-stages-after-live-apply` |
| `refused-stages-later-stage` | `R-ROLLBACK-6`, `R-ROLLBACK-144`, `R-ROLLBACK-146`, `R-ROLLBACK-151` | The door's receipt is still `done` though a done rollback with an index names it (the receipt fixture `staged-first-unmerged`): `--stage` rolls back the floor's stage, then decides the door's stage from the receipts that left and refuses it as `AE6009` `rolled_back`; the stream has the floor's `stage_finished` and then `refused`, the door's stage stays as it was, and the store is the receipt fixture `staged-first-unmerged-last-rolled-back` |
| `failed-stages` | `R-ROLLBACK-13`, `R-ROLLBACK-146`, `R-ROLLBACK-147`, `R-ROLLBACK-151` | The door's rollback fails with `expectation_failed` after the floor's was done: the stream has a `stage_finished` for the floor's, then `refused` with `AE6007` at the failed rollback receipt, no request follows, the door's stage stays `done` and the index is that of `unmerged-staged-last`; the store is the receipt fixture `staged-rollback-second-failed` |
| `refused-stages-all-rolled-back` | `R-ROLLBACK-6`, `R-ROLLBACK-26`, `R-ROLLBACK-143` | `--stage` with no stage of the plan done refuses the named receipt as a rollback of it alone would: `AE6009` `rolled_back`, before `servers.json` is read |
| `refused-not-staged` | `R-ROLLBACK-26`, `R-ROLLBACK-142` | `--stage` naming the apply receipt of a plan made without `--stage` is `AE6009` `not_staged`, before `servers.json` is read |
| `usage-stage-missing-receipt` | `R-ROLLBACK-4`, `R-ROLLBACK-140` | `--stage` and nothing after it: the arguments after the flag are none, so `missing_option` |
| `usage-stage-after-receipt` | `R-ROLLBACK-3`, `R-ROLLBACK-4`, `R-ROLLBACK-140` | `--stage` after the receipt id is an option rollback does not know: `unknown_option` |
| `rolled-back-vanilla-lines` | `R-ROLLBACK-5`, `R-ROLLBACK-10`, `R-ROLLBACK-11`, `R-ROLLBACK-12` | The fence, pane and wall lines of the plan directory fixture `vanilla-lines` rolled back with no plan in the site: the request carries the 138 masks of the applied receipt's request (`R-RCPT-33`), and the store is the receipt fixture `rolled-back-vanilla-lines` |
| `rolled-back-vanilla-walls-unset` | `R-ROLLBACK-5`, `R-ROLLBACK-10`, `R-ROLLBACK-11`, `R-ROLLBACK-12`, `R-ROLLBACK-160`, `R-ROLLBACK-161` | The wall of the plan directory fixture `vanilla-walls-unset` rolled back in a site that locks the vanilla block pack, with no plan in the site: the pack gives each of its 22 wall blocks the post `up`, which the apply left out of their masks, so the request carries the 211 masks of the applied receipt's request with `up` added after the four sides in each wall's, and the store is the receipt fixture `rolled-back-vanilla-walls-unset` |
| `rolled-back-vanilla-lines-newer-pack` | `R-ROLLBACK-5`, `R-ROLLBACK-10`, `R-ROLLBACK-11`, `R-ROLLBACK-12`, `R-ROLLBACK-160` | The lines of `vanilla-lines`, which a pack that masked a wall's `up` applied, rolled back in a site that locks the vanilla block pack as it is, which declares `up` as the post of each wall block: the masks of the applied request already name it, so the request carries them unchanged and no member for the pack's other families, and the store is the receipt fixture `rolled-back-vanilla-lines` |
| `rolled-back-json` | `R-ROLLBACK-1`, `R-ROLLBACK-16`, `R-ROLLBACK-17`, `R-ROLLBACK-18`, `R-ROLLBACK-20` | The same rollback as a JSON event stream, with the options in the other order |
| `rolled-back-fewer-changed` | `R-ROLLBACK-12`, `R-ROLLBACK-18` | A rollback that ends `done` with `written` 255, below its 256 cells: `finished` counts the cells of the request, and the store is the receipt fixture `rolled-back-fewer-changed` |
| `rolled-back-sandbox-copy` | `R-ROLLBACK-10`, `R-ROLLBACK-21` | The rollback on `sandbox-copy`, a second sandbox on the sandbox's port: a sandbox sharing its port is no reason to refuse, and every request carries `sandbox-copy-key`. The run leaves the receipt fixture `rolled-back-sandbox-copy`, whose rollback receipt names `sandbox-copy` (`R-RCPT-65`) |
| `rolled-back-after-failure` | `R-ROLLBACK-6`, `R-ROLLBACK-11`, `R-ROLLBACK-12` | A failed rollback blocks nothing: a second one is the third receipt, and the store is the receipt fixture `rollback-retried` |
| `failed-transaction` | `R-ROLLBACK-13`, `R-ROLLBACK-19`, `R-ROLLBACK-20` | The rollback fails with `expectation_failed`: `AE6007` at the rollback receipt, and the applied receipt stays `done` |
| `failed-support-removed` | `R-ROLLBACK-13`, `R-ROLLBACK-19`, `R-ROLLBACK-20`, `R-ROLLBACK-80` | A block no receipt placed stands on a floor cell the rollback clears, so the mod fails the transaction with `support_removed` and writes nothing: `AE6007` at the rollback receipt, and the applied receipt stays `done`; the store is the receipt fixture `rollback-failed-support-removed` |
| `failed-neighbor-unavailable` | `R-ROLLBACK-13`, `R-ROLLBACK-19`, `R-ROLLBACK-20`, `R-ROLLBACK-81` | The chunks beside the cells the rollback clears are not safe to read, so the mod fails the transaction with `neighbor_unavailable`, since an unknown neighbor is never taken for air: `AE6007` at the rollback receipt, and the applied receipt stays `done`; the store is the receipt fixture `rollback-failed-neighbor-unavailable` |
| `refused-request-expired` | `R-ROLLBACK-14` | A refusal that reserves no key fails the rollback receipt with no result: `AE6006` |
| `refused-key-used` | `R-ROLLBACK-14` | A 409 `key_used`, a key another site sent first, fails the rollback receipt with no result as a refusal of `R-SYNC-31` does: `AE6006`, and the store is the receipt fixture `rollback-refused` |
| `refused-fault` | `R-ROLLBACK-14` | A refusal outside `R-SYNC-31` and other than `key_used`, 500 `fault`, leaves the rollback receipt `prepared`: `AE6006`, and the store is the receipt fixture `rollback-prepared` |
| `refused-info-members` | `R-ROLLBACK-15` | An info that is not an info is `AE6005` `invalid_members`, before any receipt |
| `refused-receipt-store` | `R-ROLLBACK-5`, `R-ROLLBACK-26` | A store the reader refuses is `AE6008`, named in words by what is wrong with it |
| `refused-unknown-receipt` | `R-ROLLBACK-6`, `R-ROLLBACK-26` | An id with no receipt is `AE6009` `unknown` |
| `refused-not-apply` | `R-ROLLBACK-6` | A rollback receipt is `AE6009` `not_apply` |
| `refused-live-receipt` | `R-ROLLBACK-26`, `R-ROLLBACK-200` | The done receipt of a live apply, the receipt fixture `applied-live`, is `AE6009` `live_apply` on the sandbox, which is decided once `servers.json` is read |
| `refused-live-receipt-accepted` | `R-ROLLBACK-200`, `R-ROLLBACK-201` | The done receipt of a live apply that also has accepted drift, the receipt fixture `applied-adopted-live` over the index fixture `drift-accepted`, is `live_apply` and not `accepted` on the sandbox |
| `refused-live-receipt-same-server` | `R-ROLLBACK-21`, `R-ROLLBACK-200` | The receipt of a live apply on `live-copy`, a sandbox on the live server's port, is `live_apply` and not `same_server` |
| `refused-not-done` | `R-ROLLBACK-6` | A failed apply receipt is `AE6009` `not_done` |
| `refused-rolled-back` | `R-ROLLBACK-6`, `R-ROLLBACK-26` | A receipt already rolled back is `AE6009` `rolled_back` |
| `refused-rollback-done-merged` | `R-ROLLBACK-6`, `R-ROLLBACK-26` | A receipt still `done` that a done rollback with `index` names, as the engine never leaves it but a reader accepts it (`R-RCPT-45`), is `AE6009` `rolled_back` with no request: reconciliation has no receipt to settle and the rollback is not sent a second time; the store is the receipt fixture `rollback-interrupted-unmerged`, and the case holds no index, which the decision comes before |
| `rolled-back-index-only` | `R-ROLLBACK-5`, `R-ROLLBACK-25`, `R-ROLLBACK-180`, `R-ROLLBACK-190`, `R-ROLLBACK-191` | The apply of `adopt-all-in-place-released`, an index-only receipt that sent no transaction, is rolled back: the sandbox receives no request at all, the rollback receipt `r-000000000004` has no `request.json` and is `done`, and the unmerge retires the four records of `footing` and makes the records of `floor` and `tuft` live again (`R-RCPT-197`); the store is the receipt fixture `rolled-back-index-only` and the index the fixture `unmerged-index-only` |
| `settled-index-only` | `R-ROLLBACK-5`, `R-ROLLBACK-25`, `R-ROLLBACK-100`, `R-ROLLBACK-190`, `R-ROLLBACK-191` | An index-only apply left `prepared`, the receipt fixture `prepared-index-only`, is settled with no request, no info and no lookup, and merged with its plan, which the site keeps (`R-RCPT-194`); the rollback of that receipt then goes ahead as in `rolled-back-index-only` and leaves the same store and index |
| `settled-index-only-staged` | `R-ROLLBACK-5`, `R-ROLLBACK-25`, `R-ROLLBACK-100`, `R-ROLLBACK-190`, `R-ROLLBACK-191` | An index-only apply of a staged plan with `stages` empty, left `done` without `index` (the receipt fixture `done-index-only-staged`), is merged by reconciliation with the plan the site keeps, which the receipt applied although it has no stage (`R-RCPT-161`, `R-RCPT-190`); the rollback then goes ahead and leaves the receipt fixture `rolled-back-index-only-staged` and the index fixture `unmerged-index-only` |
| `settled-index-only-rollback` | `R-ROLLBACK-6`, `R-ROLLBACK-100`, `R-ROLLBACK-191` | The rollback `r-000000000004` of an index-only apply left `prepared`, the receipt fixture `prepared-index-only-rollback`, is settled with no request (`R-RCPT-194`) and the apply receipt unmerged; the rollback of the apply receipt is then refused as `rolled_back`, and the store and index are those of `rolled-back-index-only` and `unmerged-index-only` |
| `refused-index-only-touched` | `R-ROLLBACK-6`, `R-ROLLBACK-25`, `R-ROLLBACK-191` | The index-only apply `r-000000000003` is rolled back after `r-000000000004`, the same plan again, retired and recorded again the records of `footing`: neither has a cell of a request, and the index holds a record of the first that is no longer live, so the rollback is refused as `touched` |
| `refused-index-only-other-server` | `R-ROLLBACK-190`, `R-ROLLBACK-202` | The index-only apply, sent to the sandbox, is rolled back on `live`: refused as `other_server`, although the rollback would send nothing |
| `refused-index-only-same-server` | `R-ROLLBACK-21`, `R-ROLLBACK-190` | The index-only apply is rolled back on `live-copy`, a sandbox with the port of `live`: refused as `same_server`, although the rollback would send nothing |
| `settled-apply-done` | `R-ROLLBACK-5`, `R-ROLLBACK-6`, `R-ROLLBACK-10`, `R-ROLLBACK-11`, `R-ROLLBACK-12`, `R-ROLLBACK-25`, `R-ROLLBACK-100` | A prepared apply, the receipt fixture `prepared`, is settled by the lookup of its transaction, which the mod ended `done`, and merged with its plan, which the site keeps; the rollback of that receipt then goes ahead and leaves the receipt fixture `rolled-back` and the index fixture `unmerged`, so a rollback settles a lost apply and undoes it in one run |
| `settled-apply-failed` | `R-ROLLBACK-6`, `R-ROLLBACK-100` | The same prepared apply whose transaction the mod ended `failed` is failed, as the receipt fixture `failed` has it, and is `AE6009` `not_done` |
| `settled-apply-expired` | `R-ROLLBACK-6`, `R-ROLLBACK-100` | The same prepared apply whose request never reached the mod, after the game time passed its last tick, is failed with no result, as the receipt fixture `refused` has it, and is `AE6009` `not_done` |
| `settled-rollback-done` | `R-ROLLBACK-6`, `R-ROLLBACK-100` | A prepared rollback of the receipt, the receipt fixture `rollback-prepared`, is settled by the lookup of its transaction, which the mod ended `done`: the rollback receipt is done, the receipt it names is rolled back and unmerged, and the receipt is `AE6009` `rolled_back`; the run leaves the receipt fixture `rolled-back` and the index fixture `unmerged` |
| `settled-rollback-failed` | `R-ROLLBACK-6`, `R-ROLLBACK-10`, `R-ROLLBACK-11`, `R-ROLLBACK-12`, `R-ROLLBACK-100` | The same prepared rollback, ended `failed` by the mod, is failed and blocks nothing, so the rollback of the receipt goes ahead as the third receipt and leaves the receipt fixture `rollback-retried` |
| `settled-rollback-interrupted` | `R-ROLLBACK-6`, `R-ROLLBACK-26`, `R-ROLLBACK-100` | A receipt still `done` that a done rollback names, a rollback a stop interrupted before `R-RCPT-40`, is set `rolled_back` and unmerged by reconciliation with no request, and is `AE6009` `rolled_back`; the store is the receipt fixture `rollback-interrupted` |
| `settled-unmerge-accepted` | `R-ROLLBACK-26`, `R-ROLLBACK-100`, `R-ROLLBACK-201` | The first apply, whose drifted record at the floor an acceptance retired, after a second apply was rolled back with a stop before its unmerge: reconciliation unmerges the second, so the records of it that held the first back are gone, and the first is `AE6009` `accepted` and not `touched`; the index fixture `overlap-accepted` over the receipt fixture `doorway-twice-unmerge-interrupted` becomes `overlap-unmerged` over `doorway-twice-rolled-back` |
| `settled-dependent` | `R-ROLLBACK-6`, `R-ROLLBACK-26`, `R-ROLLBACK-40`, `R-ROLLBACK-100` | The first of two applies is `AE6009` `dependent` once the second, a prepared apply whose transaction the mod ended `done`, is settled and merged with its plan, which the site keeps, and keeps in its `supports` the position `[7, 0, 1]` of a floor cell of the first's request, placed at the second receipt's directory; the store is the receipt fixture `planted-on-floor` and the run leaves `planted-on-floor-merged` and the index fixture `merged-planted-on-floor` |
| `refused-reconcile-plan` | `R-ROLLBACK-26`, `R-ROLLBACK-100` | An apply receipt with no `index`, the receipt fixture `applied-not-merged`, cannot be merged without its plan, which the site no longer holds: `AE5006` `unknown`, and no server is contacted |
| `refused-reconcile-not-ended` | `R-ROLLBACK-26`, `R-ROLLBACK-100` | A prepared rollback whose transaction the mod has not ended is `AE6014` `not_ended`, named by the rollback receipt, and nothing changes |
| `refused-reconcile-not-expired` | `R-ROLLBACK-26`, `R-ROLLBACK-100` | A prepared rollback the mod has no transaction for, before the request's last tick, is `AE6014` `not_expired`: the next rollback or apply looks it up again |
| `refused-reconcile-info` | `R-ROLLBACK-26`, `R-ROLLBACK-100` | A prepared apply whose server answers `GET /v1/info` with a body that is not an `Info` is `AE6005` `invalid_members` placed at the receipt, with no lookup |
| `refused-reconcile-index` | `R-ROLLBACK-26`, `R-ROLLBACK-100` | The interrupted rollback of the receipt fixture `rollback-interrupted` over an index whose chunk file is not the file the manifest fingerprints: the partial read of the unmerge refuses with that `AE5003` finding, and the receipt the rollback names stays `done` |
| `refused-reconcile-released-chunk` | `R-ROLLBACK-100`, `R-ROLLBACK-180` | The interrupted rollback of the apply that released, the receipt fixture `released-rollback-interrupted`, over the index fixture `released-far-chunk-broken`: the partial read of the unmerge includes the chunks of the receipt's `release_chunks`, one of which is a chunk of no request and is not the bytes its fingerprint names, so it refuses with that `AE5003` finding and the receipt the rollback names stays `done` |
| `refused-declined-before-servers` | `R-ROLLBACK-6`, `R-ROLLBACK-7`, `R-ROLLBACK-26` | A receipt already rolled back is `AE6009` `rolled_back` before `servers.json` is read: the servers file cannot be read, and it is not reached |
| `refused-declined-before-same-server` | `R-ROLLBACK-6`, `R-ROLLBACK-21`, `R-ROLLBACK-26` | A receipt already rolled back is `AE6009` `rolled_back` before the server is compared with the other entries: the server is `live-copy`, a sandbox on the live server's port, and it is not refused as `same_server` |
| `refused-touched` | `R-ROLLBACK-6`, `R-ROLLBACK-26` | The first of two applies over the same cells is `AE6009` `touched` while the second is `done` (`R-INDEX-38`); the store is the receipt fixture `applied-twice` |
| `rolled-back-released` | `R-ROLLBACK-5`, `R-ROLLBACK-10`, `R-ROLLBACK-11`, `R-ROLLBACK-12`, `R-ROLLBACK-180`, `R-ROLLBACK-182` | The apply of `tall-grass-stacked-released`, which released `floor`, is rolled back: the rollback reads and unmerges the chunks of the receipt's `release_chunks`, two of which are chunks of no request, beside the chunk of its request, so the records of `floor` are live again in all three and the record added again without it is gone (`R-INDEX-34` to `R-INDEX-36`); the store is the receipt fixture `applied-released-rolled-back` and the index the fixture `unmerged-released` |
| `refused-released-chunk-broken` | `R-ROLLBACK-180` | The apply that released, whose request is in the chunk `[0, 0]` alone, is refused with the `AE5003` finding of the partial read when the chunk file of `[0, 1]`, one of its `release_chunks` and a chunk of no request, is not the bytes its fingerprint names (`R-INDEX-77`); the decision comes before `servers.json` is read; the index is the fixture `released-far-chunk-broken` |
| `refused-released-touched` | `R-ROLLBACK-6`, `R-ROLLBACK-26`, `R-ROLLBACK-181` | The apply that released is `AE6009` `touched` while a later apply, `one-box`, owns a cell of a record the release retired, a cell in no request of the first and in no `supports`: only the index shows it (`R-INDEX-189`); the store is the receipt fixture `applied-released-later` |
| `refused-claimed` | `R-ROLLBACK-6`, `R-ROLLBACK-26`, `R-ROLLBACK-125` | The first of two applies over the same cells is `AE6009` `claimed` and not `touched` when the second apply's two records at the door are the active scoped claim of an element (`R-INDEX-183`), before `servers.json` is read; the store is the receipt fixture `doorway-twice-claimed` and the index is the index fixture `merged-claim` |
| `refused-touched-index-refused` | `R-ROLLBACK-6`, `R-ROLLBACK-26`, `R-ROLLBACK-126` | The first of two applies over the same cells is `AE6009` `touched` when the partial read of the index refuses, not the `AE5003` finding: the read that refuses leaves `claimed` unheld and the store decides first (`R-ROLLBACK-126`); the store is the receipt fixture `applied-twice` and the index is the index fixture `records-overlap` |
| `refused-index` | `R-ROLLBACK-25`, `R-ROLLBACK-26` | An index whose chunk file of the request's chunk is not the file the manifest fingerprints is the `AE5003` finding of the partial read (`R-INDEX-90`, `R-INDEX-77`), before `servers.json` is read |
| `refused-accepted` | `R-ROLLBACK-26`, `R-ROLLBACK-201` | An apply whose drifted record an acceptance retired, the index fixture `drift-accepted` over the receipt fixture `applied-adopted`, is `AE6009` `accepted` on the sandbox (`R-INDEX-118`), once `servers.json` is read |
| `refused-accepted-same-server` | `R-ROLLBACK-21`, `R-ROLLBACK-201` | The same receipt on `live-copy`, a sandbox on the live server's port, is `accepted` and not `same_server` |
| `refused-accepted-after-merge` | `R-ROLLBACK-26`, `R-ROLLBACK-201` | The first apply is `AE6009` `accepted` when the acceptance came after a second apply was merged: the acceptance file names the second apply's receipt as its `receipt`, and the record it holds has the first apply as its `since`, which `R-INDEX-118` matches; the second apply was rolled back and unmerged, so the index holds no record that a later receipt merged or retired; the index fixture `overlap-unmerged` over the receipt fixture `doorway-twice-rolled-back` |
| `refused-other-server` | `R-ROLLBACK-26`, `R-ROLLBACK-202` | A receipt sent to the sandbox, rolled back on a server not marked as a sandbox, is `AE6009` `other_server`, before any request and with no record read |
| `refused-same-server` | `R-ROLLBACK-21`, `R-ROLLBACK-26` | A server marked as a sandbox on the port of one that is not, `live-copy`, is `AE6003` `same_server`, and the live mod it reaches receives no request |
| `refused-block-pack-read` | `R-ROLLBACK-161` | A site whose `ae.lock` locks a component the site holds no file of: the read of its block pack data, after the sandbox is chosen, gives `AE8006` `missing`, and the rollback refuses with it before any request, even `GET /v1/info`, and writes no receipt |
| `refused-other-server-broken-lock` | `R-ROLLBACK-26`, `R-ROLLBACK-161`, `R-ROLLBACK-202` | The same broken `ae.lock` with a server that is not marked as a sandbox and is not the receipt's: the refusal of `R-ROLLBACK-202` comes first, so the rollback is `AE6009` `other_server` and the block pack data is never read |
| `live-rolled-back` | `R-ROLLBACK-12`, `R-ROLLBACK-203`, `R-ROLLBACK-204`, `R-ROLLBACK-207`, `R-ROLLBACK-210`, `R-ROLLBACK-212` | The live apply of `adopt-partly-in-place` rolled back on its server, with no file of the plan in the site but the render the record names: every cell holds what the apply wrote, so nothing is left, and the store is the receipt fixture `live-rolled-back` |
| `live-rolled-back-post` | `R-ROLLBACK-160`, `R-ROLLBACK-207`, `R-ROLLBACK-212` | A wall whose post `up` the game settled since the apply is no changed cell, since the rollback judges a cell under its own masks, which add the post: nothing is left and the cell goes back; the store is the receipt fixture `live-rolled-back-vanilla-walls-unset` |
| `live-rolled-back-left-json` | `R-ROLLBACK-18`, `R-ROLLBACK-207`, `R-ROLLBACK-208` | A player changed one cell: it stays, the others go back, and `finished` holds `left` and counts the two cells sent; the store is the receipt fixture `live-rolled-back-left` |
| `live-rolled-back-all-left` | `R-ROLLBACK-209`, `R-ROLLBACK-213` | A player changed every cell: the rollback receipt has no request and no submission is sent, the apply receipt is still rolled back and unmerged, and each cell has a line; the store is the receipt fixture `live-rolled-back-all-left` |
| `live-rolled-back-support` | `R-ROLLBACK-13`, `R-ROLLBACK-208`, `R-ROLLBACK-211` | The mod fails the first receipt with `support_removed`, naming a torch beside a cell of the request: the next receipt leaves that cell, cause `support`, and is done; the store is the receipt fixture `live-rolled-back-support` |
| `live-rolled-back-accepted` | `R-ROLLBACK-201`, `R-ROLLBACK-210` | A receipt with accepted drift, which the sandbox refuses, rolls back on its live server, and the acceptance file stays; the index is the index fixture `unmerged-accepted` |
| `live-rolled-back-stages-json` | `R-ROLLBACK-144`, `R-ROLLBACK-145`, `R-ROLLBACK-148`, `R-ROLLBACK-149`, `R-ROLLBACK-208` | `--stage` on the live server: one gate for the plan, a read for each stage and an info after it for a stage that sends a request, and a door a player changed: its two halves stay as one unit, so that stage sends nothing and its `stage_finished` holds `left`; the store is the receipt fixture `staged-rolled-back-live` |
| `live-failed-expectation` | `R-ROLLBACK-13`, `R-ROLLBACK-210`, `R-ROLLBACK-212` | A player changes a cell after the read: the transaction fails with `expectation_failed`, `AE6007`, and the apply receipt stays `done`; the store is the receipt fixture `live-rollback-failed` |
| `live-failed-support-elsewhere` | `R-ROLLBACK-13`, `R-ROLLBACK-211` | `support_removed` with a place beside no cell of the request names nothing to leave, so the run ends with `AE6007`; the store is the receipt fixture `live-rollback-support-failed` |
| `live-failed-support-stopped` | `R-ROLLBACK-13`, `R-ROLLBACK-214` | A player puts a changed cell back after a `support_removed` failure, so the read for the next receipt leaves one cell, no more than the failed receipt left: the run ends with `AE6007`, reads once more and sends nothing, and the apply receipt stays `done`; the store is the receipt fixture `live-rollback-support-stopped` |
| `live-refused-no-record` | `R-ROLLBACK-26`, `R-ROLLBACK-203` | No record of the rollback is `AE6016` `no_record`, with no request |
| `live-refused-other-record` | `R-ROLLBACK-26`, `R-ROLLBACK-203` | A record that names an image other than `before` is `AE6016` `invalid_record` |
| `live-refused-render-changed` | `R-ROLLBACK-26`, `R-ROLLBACK-203` | A render whose bytes changed since the note is `AE6016` `render_changed`, placed at the render |
| `live-refused-block-pack-read` | `R-ROLLBACK-161` | The gate passes and the read of the block pack data gives `AE8006` `missing`, with no request to the live server |
| `live-refused-unknown-content` | `R-ROLLBACK-204`, `R-ROLLBACK-206` | A chunk that is not `ok` gives the cells no content: `AE6009` `unknown_content`, no receipt and no submission |
| `live-refused-snapshot-fault` | `R-ROLLBACK-205` | A refusal of the read whose code is a cause of `AE6001` is that finding, and no receipt is written |
| `refused-unknown-server` | `R-ROLLBACK-7` | A server name `servers.json` does not list is `AE8002` |
| `refused-site-not-listed` | `R-ROLLBACK-7` | A server that `servers.json` lists only for another site, `elsewhere`, is `AE8002` `site_not_listed` (`R-STORE-13`) |
| `failed-servers-file` | `R-ROLLBACK-7`, `R-ROLLBACK-20` | A servers file that cannot be read is an I/O failure, exit status 4 |
| `usage-missing-receipt` | `R-ROLLBACK-1`, `R-ROLLBACK-4` | No receipt id is `missing_option` |
| `usage-invalid-receipt` | `R-ROLLBACK-2`, `R-ROLLBACK-4` | A receipt id that is not `r-` and 12 digits is `invalid_value` |
| `usage-live-option` | `R-ROLLBACK-3`, `R-ROLLBACK-4` | `--live` is `unknown_option` |
| `usage-repeated-option` | `R-ROLLBACK-1`, `R-ROLLBACK-4` | An option given twice is `unexpected_argument` |
| `rolled-back-co-owner-only` | `R-ROLLBACK-1` | The rollback of the release-only co-owner receipt sends no request or transaction: the keeper-only replacement is removed, the original keeper+gone record is revived exactly, and both persistent IDs remain |
