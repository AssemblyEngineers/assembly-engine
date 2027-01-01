# Ownership index fixtures

These conformance fixtures cover sites at rest with an ownership
index in `index/` and a receipt store, what a reader makes of each, what a merge, an unmerge or the
completion of a pending change leaves, the exact output of `ae index verify`, and for a stored
snapshot the exact output of `ae index diff` and `ae index accept-drift` and the index an
acceptance of drift leaves. Every file here is exact bytes, so `.gitattributes` turns off
line-ending conversion for the directory.

Older engines refuse an index with a role's `running_water` field. The
[running water cases](../running-water/README.md) exercise that field.

## Layout

A case is a directory holding:

| Entry | Holds |
|---|---|
| `receipts.base` | The receipt fixture case whose `receipts/` the site holds, as `receipt/<case>` |
| `receipts/` | The site's own receipt store instead: the store of `receipts.base` with one receipt's `index` changed, for an index whose manifest a receipt must name (`R-INDEX-87`); absent otherwise |
| `index/` | The site's index, byte for byte; absent for a site with no index |
| `.ae/index/` | The site's pending change: `pending.json` and its `staged/` files; absent otherwise |
| `change.txt` | The change that leaves `index/`: `merge <receipt-id>`, `unmerge <receipt-id>` or `complete`; absent for a case that shows only a reading |
| `index.base` | For `merge` and `unmerge`, the case whose `index/` the change starts from, as `index/<case>`; absent for a merge into a site with no index |
| `index.from` | For `complete`, the case whose `index/` the completed change leaves |
| `receipts.from` | For `complete`, the receipt fixture case whose `receipts/` the completed change leaves |
| `verify.txt` | Standard output of `ae index verify` |
| `verify.json` | Standard output of `ae --json index verify` |
| `usage.txt` | Command lines `ae index` refuses, one to a line: the `AE1003` cause, then the arguments after `ae`, then for `missing_option` a bar and what to add to the line |
| `snapshot.txt` | The value of `--snapshot` for `ae index diff` and `ae index accept-drift`, one line; a case that has one also has `diff.txt` and `diff.json` |
| `plans.base` | The plan directory fixture case whose `.ae/plans/` the site holds, as `plan-directory/<case>`, for a judgment that reads a cell its receipt adopted; absent otherwise |
| `diff.txt` | Standard output of `ae index diff --snapshot <value>` |
| `diff.json` | Standard output of `ae --json index diff --snapshot <value>` |
| `findings.txt` | The finding a diff stops with, as the other command fixtures state findings: its code, cause, path or `-`, and `-` for a position; present exactly when the diff stops with a finding, and the acceptance of the case prints the same |
| `accept.txt` | Standard output of `ae index accept-drift --snapshot <value>`; present with `accept.json` or not at all |
| `accept.json` | Standard output of `ae --json index accept-drift --snapshot <value>` |
| `accept.from` | For an acceptance that retires records, the case whose `index/` it leaves, as `index/<case>`; absent when it retires none or refuses |

A merge reads the plan its receipt names from the `.ae/plans/` of the plan directory fixtures. A
case with a `change.txt` shows the files that change leaves in `index/`, and its receipt store
gives the receipt of the change the `index.after` of the manifest written there.

A judgment of drift reads the stored snapshots of `snapshots/` here and of
`engine/conformance/fixtures/check/snapshots/`, together, as the `.ae/snapshots/` of the site, so a
value of `--snapshot` names a file among all of them.

From `engine/`, run `./gradlew :cli:conformance --tests '*IndexConformanceTest'`.
The test runs `ae index verify` and `ae --json index verify` in a copy of each case's
site. A verify that finishes ends with exit status 0 and a refusal with 1. After the run, the site
holds exactly the files it started with and an empty `.ae/index/lock`, except that a case with a
pending change holds the `index/` of its `index.from` and the `receipts/` of its `receipts.from`
and no `pending.json` or staged file. Each line of `usage.txt` ends with exit status 2, nothing on
standard output, and the site as it was. With `--json` before the command, which the test adds to a
line that does not start with it, standard error is the line
`AE1003 <cause>: The command line is not accepted: <cause>.`; a line with a bar has `: ` and the
text after the bar before the final period. Without `--json`, a line that holds no `--json` prints
the readable refusal instead, which starts with `error[AE1003]: `.

For a case with a `snapshot.txt`, the test also runs `ae index diff` and `ae --json index diff` in
a copy of the site laid out with the stored snapshots and the plans of `plans.base`. A diff ends
with exit status 0 whatever its verdict and leaves the site as it was, with no lock file. A case
with an `accept.txt` also runs `ae index accept-drift` and `ae --json index accept-drift`; one that
finishes ends with exit status 0 and a refusal with 1, and either leaves an empty `.ae/index/lock`
and, when it retired records, the `index/` of `accept.from` in place of the site's.

Run `./gradlew :build-logic:test --tests '*OwnershipIndex*Test'` for the independent
ownership model. `OwnershipIndexFixtureTest` checks that a scoped confirmation replaces
all roles, a scoped write preserves the other owner's share, and unmerge restores the
earlier chunks and manifest entries.

## Verify output

A verify of an index that breaks nothing prints `verified: <records> records in <files> files`,
and with `--json` the `started` event and `finished`. A refusal prints the finding line
`<code> <cause> at <path>: <message>`, and with `--json` the `started` event and `refused` with
the one finding, whose members are `cause`, `code`, `message`, `name` and `path`. A case breaks at
most one requirement, so its refusal has one finding: `AE5003` with its expected name and place,
or `AE6008` named in words by what is wrong with its store and placed at
`receipts`.

## Diff and accept output

A diff prints `agrees: <read> records`, `drifted: <drifted> of <read> records read, receipts <ids>`
or its finding line and `not checked`, and with `--json` the `started` event and `finished` with
the expected members. An acceptance prints `accepted: <accepted> records in
<acceptance>` or `accepted: 0 records`, and with `--json` `started` and `finished`; when the
judgment stops with a finding it prints that finding and with `--json` ends with `refused`. A
finding has the expected name and place, so a case's diff and acceptance stop with
the same one.

## Cases

Breaks is the requirement that the index at rest breaks for a reader that does
not hold the lock, or `none`. A store that the receipt reader refuses is not
read past, so its case breaks `none`. The requirements that plan, apply and rollback check are
cited by the `case.txt` of their cases instead.

| Case | Breaks | Requirements | What it shows |
|---|---|---|---|
| `merged` | none | `R-INDEX-1`, `R-INDEX-3`, `R-INDEX-5`, `R-INDEX-6`, `R-INDEX-7`, `R-INDEX-8`, `R-INDEX-13`, `R-INDEX-16`, `R-INDEX-22`, `R-INDEX-27`, `R-INDEX-29`, `R-INDEX-31`, `R-INDEX-32`, `R-INDEX-56`, `R-INDEX-57`, `R-INDEX-58`, `R-INDEX-59`, `R-INDEX-60`, `R-INDEX-87`, `R-INDEX-89`, `R-INDEX-93`, `R-INDEX-103`, `R-INDEX-107`, `R-INDEX-108`, `R-INDEX-109`, `R-INDEX-110`, `R-INDEX-112`, `R-INDEX-116`, `R-INDEX-117` | The first apply of `one-box` merged into a site with no index: a diff against a snapshot read after it agrees on all 256 records, and an acceptance retires none |
| `merged-twice` | none | `R-INDEX-11`, `R-INDEX-23`, `R-INDEX-28`, `R-INDEX-29`, `R-INDEX-31`, `R-INDEX-56`, `R-INDEX-76`, `R-INDEX-100`, `R-INDEX-104` | A second apply of the same plan retires each record of the first and adds its own; a snapshot read no later than the tick the second apply finished in is too early to judge it |
| `merged-planted-on-floor` | none | `R-INDEX-27`, `R-INDEX-29`, `R-INDEX-31` | The apply of `tall-grass-stacked` merged over the index of `merged`: the two cells of the tall grass, at `[7, 1, 1]` and `[7, 2, 1]`, each get a record of its owner, and the floor of the first apply keeps its 256 |
| `merged-planted-far` | none | `R-INDEX-27`, `R-INDEX-29`, `R-INDEX-31` | `merged-planted-on-floor` with four hand-made records beyond the first chunk, which the release fixtures start from: `floor` at `[16, 0, 0]` and at `[0, 0, 16]`, `tuft` at `[1, 0, 16]`, and `tuft` at `[17, 0, 0]` with `floor` as its co-owner. The chunks `[1, 0]` and `[0, 1]` are chunks no plan of the release fixtures writes |
| `merged-planted-far-again` | none | `R-INDEX-27`, `R-INDEX-28`, `R-INDEX-29`, `R-INDEX-56` | The apply of `one-box`, `r-000000000003`, merged over `merged-planted-far`: the 256 cells of the floor get records of their own beside the 256 they replace, and `floor` has live records with a `since` of 3. The apply fixtures use it to show the refusal of a plan that releases `floor` and was made when the index reached `r-000000000002` |
| `merged-released` | none | `R-INDEX-27`, `R-INDEX-28`, `R-INDEX-29`, `R-INDEX-56`, `R-INDEX-186` | The apply of `tall-grass-stacked-released`, `r-000000000003`, merged over `merged-planted-far`: the plan releases `floor`, so all 258 records of `floor`, in the chunks `[0, 0]`, `[0, 1]` and `[1, 0]`, end with the receipt's number, though the plan writes the two cells of the tall grass in the first alone. The record of `tuft` at `[17, 0, 0]`, which `floor` co-owned, ends too and is added again without `floor`, in a chunk the plan does not write. The receipt kept the three chunks that held the records as `release_chunks` |
| `unmerged-released` | none | `R-INDEX-33`, `R-INDEX-34`, `R-INDEX-35`, `R-INDEX-36`, `R-INDEX-56` | The rollback `r-000000000004` of that apply unmerged over `merged-released`, in the chunks of its `release_chunks` as well as the chunk of its request: the record of `tuft` added again at `[17, 0, 0]` is gone and the 258 records of `floor` and the co-owned record are live again, as `merged-planted-far` has them |
| `merged-index-only` | none | `R-INDEX-27`, `R-INDEX-29`, `R-INDEX-56`, `R-INDEX-100`, `R-INDEX-102`, `R-INDEX-186` | The apply of `adopt-all-in-place-released`, `r-000000000003`, which sent no transaction, merged over `merged-planted-far`: the plan releases `floor` and `tuft`, so the records of both are retired, and it adopts the four cells of `footing`, so the merge records them as the owner's, with no cell written. A diff against the snapshot `34901d16` reads the four records of `footing`, whose receipt has no `finished_tick`, so none is an early snapshot, and agrees (`R-RCPT-195`) |
| `unmerged-index-only` | none | `R-INDEX-33`, `R-INDEX-34`, `R-INDEX-35`, `R-INDEX-36`, `R-INDEX-56`, `R-INDEX-100`, `R-INDEX-102` | The rollback `r-000000000004` of that apply unmerged over `merged-index-only`, in the chunks of its `confirm_chunks` and `release_chunks`, which are all it has: the records of `floor` and `tuft` are live again and the four records of `footing` are gone. A diff against the snapshot `06d091be` is not stopped by the rollback receipt, which has `index` and no `finished_tick` |
| `merged-index-only-twice` | none | `R-INDEX-27`, `R-INDEX-29`, `R-INDEX-56`, `R-INDEX-186` | The same plan applied again, `r-000000000004`, merged over `merged-index-only`: `floor` and `tuft` have no live record, so it releases nothing, and the four records of `footing` that `r-000000000003` made are retired and recorded again. The rollback fixtures use it to show that the first apply cannot be undone beside the second |
| `merged-released-later` | none | `R-INDEX-27`, `R-INDEX-29`, `R-INDEX-56` | The apply of `one-box` after it, `r-000000000004`, merged over `merged-released`: `floor` has no live record, so the merge adds the 256 records of its cells beside the ones it lost to the release. The rollback fixtures use it to show that the release cannot be undone while a later receipt holds such a cell |
| `merged-staged-released-first` | none | `R-INDEX-27`, `R-INDEX-28`, `R-INDEX-29`, `R-INDEX-56`, `R-INDEX-186` | The first stage of `staged-released`, `r-000000000003`, merged over `merged-planted-far`: the 200 cells of the stage get records of their own, and the plan releases `tuft`, so its records in the chunks `[0, 0]`, `[0, 1]` and `[1, 0]` end with the receipt's number. The receipt kept the three chunks as `release_chunks` |
| `merged-staged-released` | none | `R-INDEX-27`, `R-INDEX-29`, `R-INDEX-56` | The second stage, `r-000000000004`, merged over `merged-staged-released-first`: the 56 cells that remain get records of their own, and nothing is released, since the second stage's receipt keeps no `release_chunks` (`R-RCPT-180`) |
| `merged-adopted` | none | `R-INDEX-27`, `R-INDEX-29`, `R-INDEX-31`, `R-INDEX-56`, `R-INDEX-74`, `R-INDEX-75`, `R-INDEX-76`, `R-INDEX-102`, `R-INDEX-105`, `R-INDEX-113`, `R-INDEX-114`, `R-INDEX-115` | The apply of `adopt-partly-in-place` merged into a site with no index: the plan's three write cells and its two `confirm` cells, which the plan does not write, each get a record of its owner. A snapshot that shows one of the five cells changed is drift, and the acceptance retires that record into `a-000000000001` |
| `unmerged` | none | `R-INDEX-12`, `R-INDEX-33`, `R-INDEX-34`, `R-INDEX-11`, `R-INDEX-56`, `R-INDEX-99`, `R-INDEX-104`, `R-INDEX-111` | Unmerging the only apply leaves its tables and counters and no chunk file; a snapshot no stored file has stops the judgment with `AE8003` |
| `unmerged-adopted` | none | `R-INDEX-33`, `R-INDEX-34`, `R-INDEX-56` | Unmerging the apply of `adopt-partly-in-place`, rolled back on a live server, leaves its tables and counters and no chunk file, whatever cells the rollback left: the store is the receipt fixture `live-rolled-back` |
| `unmerged-adopted-support` | none | `R-INDEX-33`, `R-INDEX-34`, `R-INDEX-56` | The same unmerge, by the third receipt of the receipt fixture `live-rolled-back-support`, whose rollback receipt before it failed |
| `unmerged-accepted` | none | `R-INDEX-33`, `R-INDEX-34`, `R-INDEX-56` | The same unmerge over the index of `drift-accepted`: a rollback on a live server does not refuse a receipt with accepted drift, and the acceptance file stays |
| `merged-vanilla-lines` | none | `R-INDEX-27`, `R-INDEX-29`, `R-INDEX-31`, `R-INDEX-56` | The apply of `vanilla-lines` merged into a site with no index: the plan's 17 write cells each get a record of its owner |
| `merged-staged-first` | none | `R-INDEX-27`, `R-INDEX-29`, `R-INDEX-31`, `R-INDEX-56` | The first stage of `staged-door-and-floor`, `r-000000000001`, merged into a site with no index: the two cells of the door each get a record of `doorway`, and the floor's cell, which is a cell of the second stage, gets none |
| `merged-staged` | none | `R-INDEX-27`, `R-INDEX-29`, `R-INDEX-56` | The second stage, `r-000000000002`, merged over `merged-staged-first`: the floor's cell gets a record of `doorway` whose `since` is 2, the door's records are as the first stage's change left them, and the manifest's `receipt` is the second receipt |
| `merged-staged-resumed` | none | `R-INDEX-27`, `R-INDEX-29`, `R-INDEX-56` | The second stage applied again after it failed, `r-000000000003`, merged over `merged-staged-first`: the floor's record has `since` 3, since the receipt of the stage is the third of the store |
| `merged-staged-adopting-first` | none | `R-INDEX-27`, `R-INDEX-29`, `R-INDEX-31`, `R-INDEX-56`, `R-INDEX-74`, `R-INDEX-75` | The first stage of `staged-adopt-lever`, `r-000000000001`, merged into a site with no index: the wall's cell and the plan's two `confirm` cells, which belong to the first stage, each get a record of its owner |
| `merged-staged-adopting` | none | `R-INDEX-27`, `R-INDEX-29`, `R-INDEX-56`, `R-INDEX-76` | The second stage, `r-000000000002`, merged over `merged-staged-adopting-first`: the lever gets a record, and the `confirm` cells, which are no cell of the second stage, keep the records the first stage's change gave them |
| `unmerged-staged` | none | `R-INDEX-33`, `R-INDEX-34`, `R-INDEX-56` | The rollback of the door's receipt of `merged-staged` unmerged, `r-000000000003`: the door's records are gone and the floor's record, which belongs to the second stage's receipt, is as it was |
| `unmerged-staged-last` | none | `R-INDEX-33`, `R-INDEX-34`, `R-INDEX-56` | The rollback of the floor's receipt of `merged-staged`, the last stage, unmerged, `r-000000000003`: the floor's record is gone and the door's two records, which belong to the first stage's receipt, are as they were |
| `merged-staged-other-plan` | none | `R-INDEX-27`, `R-INDEX-29`, `R-INDEX-31`, `R-INDEX-56`, `R-INDEX-74`, `R-INDEX-75` | The first stage of `staged-adopt-lever`, `r-000000000003`, merged over `merged-staged`, the two stages of `staged-door-and-floor`: the wall's cell and the plan's two `confirm` cells get records of their owner beside the records of the door and the floor |
| `unmerged-staged-other-plan-last` | none | `R-INDEX-33`, `R-INDEX-34`, `R-INDEX-56` | The rollback of the floor's receipt, `r-000000000004`, unmerged over `merged-staged-other-plan`: the floor's record is gone and the records of the door and of the other plan are as they were |
| `unmerged-staged-other-plan-all` | none | `R-INDEX-33`, `R-INDEX-34`, `R-INDEX-56` | The rollback of the door's receipt, `r-000000000005`, unmerged over that: the door's records are gone and the three records of the other plan's stage are all that is left |
| `unmerged-staged-all` | none | `R-INDEX-33`, `R-INDEX-34`, `R-INDEX-56` | The rollback of the door's receipt unmerged over `unmerged-staged-last`, `r-000000000004`, after the floor's: the door's records are gone, and the index keeps its tables and counters and no chunk file |
| `unmerged-staged-first` | none | `R-INDEX-33`, `R-INDEX-34`, `R-INDEX-56` | The rollback of the door's receipt unmerged over `merged-staged-first`, `r-000000000003`, the floor's stage having failed: the door's records are gone, and the index keeps its tables and counters and no chunk file |
| `merged-staged-sandbox-after-live` | none | `R-INDEX-27`, `R-INDEX-28`, `R-INDEX-29`, `R-INDEX-56` | The first stage of `staged-door-and-floor` applied to the sandbox, `r-000000000003`, merged over `merged-staged`, the same two stages applied to the live server: the door's two records of the live receipt end with the sandbox receipt's number and the door gets two records of its own, so the index holds five records, and the manifest's `receipt` is the third receipt |
| `unmerged-staged-sandbox-after-live` | none | `R-INDEX-33`, `R-INDEX-34`, `R-INDEX-56` | The rollback of the sandbox's door receipt of `merged-staged-sandbox-after-live` unmerged, `r-000000000005`: the sandbox receipt's records are gone and the live receipt's door records, which it retired, stand as the live apply left them beside the floor's |
| `unmerged-vanilla-lines` | none | `R-INDEX-33`, `R-INDEX-34`, `R-INDEX-56`, `R-INDEX-99` | Unmerging that apply leaves its tables and counters and no chunk file |
| `merged-vanilla-walls-unset` | none | `R-INDEX-27`, `R-INDEX-29`, `R-INDEX-31`, `R-INDEX-56` | The apply of `vanilla-walls-unset` merged into a site with no index: the plan's one write cell gets a record of its owner |
| `merged-two-layers` | none | `R-INDEX-27`, `R-INDEX-29`, `R-INDEX-31`, `R-INDEX-56` | The apply of `two-layers` merged into a site with no index: each of its eight write cells gets a record of its owner |
| `unmerged-vanilla-walls-unset` | none | `R-INDEX-33`, `R-INDEX-34`, `R-INDEX-56`, `R-INDEX-99` | Unmerging that apply leaves its tables and counters and no chunk file |
| `unmerged-two-layers` | none | `R-INDEX-33`, `R-INDEX-34`, `R-INDEX-56`, `R-INDEX-99` | Unmerging that apply after a rollback that expected turned soil leaves its tables and counters and no chunk file |
| `merged-turned-stairs` | none | `R-INDEX-27`, `R-INDEX-29`, `R-INDEX-31`, `R-INDEX-56` | The apply of `turned-stairs` merged into a site with no index: each of the three write cells gets a record of its owner |
| `unmerged-turned-stairs` | none | `R-INDEX-33`, `R-INDEX-34`, `R-INDEX-56`, `R-INDEX-99` | Unmerging that apply after the live rollback that left the turned stair leaves its tables and counters and no chunk file |
| `unmerged-twice` | none | `R-INDEX-33`, `R-INDEX-34`, `R-INDEX-35`, `R-INDEX-36`, `R-INDEX-56`, `R-INDEX-100`, `R-INDEX-104` | Unmerging the second apply makes the first apply's records live again; a snapshot read no later than the tick the rollback finished in is too early to judge them |
| `unmerged-after-failure` | none | `R-INDEX-33`, `R-INDEX-56`, `R-INDEX-99` | A rollback that is done after a failed one unmerges once; a prefix that more than one stored snapshot has stops the judgment with `AE8003` |
| `unmerge-interrupted` | none | `R-INDEX-23`, `R-INDEX-56`, `R-INDEX-98`, `R-INDEX-104`, `R-INDEX-111` | A done rollback whose unmerge never happened leaves the index as the apply left it, which still agrees with the store, and which a judgment of drift does not settle |
| `no-index` | none | `R-INDEX-25`, `R-INDEX-56`, `R-INDEX-59`, `R-INDEX-60`, `R-INDEX-94` | A site whose store merged nothing has no index, verifies with no receipt, and shows each usage error |
| `role-changed` | none | `R-INDEX-10`, `R-INDEX-32`, `R-INDEX-106`, `R-INDEX-112` | A role declared with the class `surface`, which an apply of a plan that declares it `body` refuses; a snapshot that reads none of its records leaves the index not checked, and an acceptance retires none |
| `receipts-refused` | none | `R-INDEX-54`, `R-INDEX-95` | A store the receipt reader refuses is refused before the index is read, by a verify, a diff and an acceptance |
| `pending` | `R-INDEX-62` | `R-INDEX-46`, `R-INDEX-47`, `R-INDEX-48`, `R-INDEX-50`, `R-INDEX-51`, `R-INDEX-52`, `R-INDEX-62`, `R-INDEX-92`, `R-INDEX-96` | An unmerge stopped after `pending.json` reached its place: a reader without the lock refuses it, a diff stops with `pending`, and verify completes it first |
| `accept-pending` | `R-INDEX-62` | `R-INDEX-62`, `R-INDEX-91`, `R-INDEX-92` | An acceptance stopped after its `pending.json`, which has no `receipt`, reached its place: verify completes it, leaves the index of `drift-accepted` and gives no receipt an `index` |
| `unknown-file` | `R-INDEX-82` | `R-INDEX-82`, `R-INDEX-89`, `R-INDEX-55`, `R-INDEX-96` | A file that is neither the manifest, a chunk file nor an acceptance file; a diff stops with the same finding |
| `chunk-at-wrong-path` | `R-INDEX-3` | `R-INDEX-3`, `R-INDEX-55` | A copy of the chunk file under a region that is not its chunk's |
| `chunk-bytes-changed` | `R-INDEX-8` | `R-INDEX-8`, `R-INDEX-55` | The chunk file of `merged` with its last record removed, so its bytes are a chunk file of its own layout that the manifest does not fingerprint. The apply, plan and rollback fixtures use it as an index whose partial read refuses |
| `chunk-missing` | `R-INDEX-7` | `R-INDEX-7`, `R-INDEX-55` | A member of `files` with no chunk file |
| `manifest-missing` | `R-INDEX-25` | `R-INDEX-25`, `R-INDEX-55` | A store with a merged receipt and no index |
| `manifest-missing-rollback` | `R-INDEX-25` | `R-INDEX-25`, `R-INDEX-55` | A store whose only indexed receipt is a done rollback, with no index manifest |
| `manifest-not-canonical` | `R-INDEX-5` | `R-INDEX-5`, `R-INDEX-55` | A manifest written with indentation |
| `manifest-unknown-member` | `R-INDEX-6` | `R-INDEX-6`, `R-INDEX-55` | A manifest with a member its schema does not allow |
| `fingerprint-mismatch` | `R-INDEX-8` | `R-INDEX-8`, `R-INDEX-55` | A member of `files` whose value is the fingerprint of no bytes |
| `released-far-chunk-broken` | `R-INDEX-8` | `R-INDEX-8` | `merged-released` with the chunk file `c.0.1.own`, a chunk of no request of the apply that released, replaced by the bytes of another chunk file, so its fingerprint is not the manifest's. The rollback fixtures use it to show that the rollback reads the chunks of `release_chunks` |
| `duplicate-id` | `R-INDEX-9` | `R-INDEX-9`, `R-INDEX-55` | Two elements with one id |
| `id-past-counter` | `R-INDEX-10` | `R-INDEX-10`, `R-INDEX-55` | An element whose id is its counter |
| `chunk-trailing-bytes` | `R-INDEX-13` | `R-INDEX-13`, `R-INDEX-55` | A chunk file with bytes after its last record |
| `chunk-empty` | `R-INDEX-14` | `R-INDEX-14`, `R-INDEX-55` | A second chunk file with no record |
| `record-out-of-chunk` | `R-INDEX-15` | `R-INDEX-15`, `R-INDEX-55` | A record at a cell of the next chunk |
| `records-out-of-order` | `R-INDEX-16` | `R-INDEX-16`, `R-INDEX-55` | Two records in descending order |
| `unknown-role` | `R-INDEX-17` | `R-INDEX-17`, `R-INDEX-55` | A record whose role is no member of `roles` |
| `unknown-element` | `R-INDEX-18` | `R-INDEX-18`, `R-INDEX-55` | A record whose element is no member of `elements` |
| `co-owner-is-element` | `R-INDEX-19` | `R-INDEX-19`, `R-INDEX-55` | A record with its own element as a co-owner |
| `until-not-after-since` | `R-INDEX-20` | `R-INDEX-20`, `R-INDEX-55` | A record whose `until` is its `since` |
| `records-overlap` | `R-INDEX-21` | `R-INDEX-21`, `R-INDEX-55` | Two live records of one cell and one role |
| `claims-two-live` | `R-INDEX-179` | `R-INDEX-179`, `R-INDEX-55` | Two live records of one cell under two scoped roles, `shapes:glaze` and `shapes:surface`, of the same element: the index of `merged-claim` with a second claim at the lower half of the door, over the store of `doorway-twice` with the second receipt's `index.after` changed |
| `merged-claim` | none | `R-INDEX-56`, `R-INDEX-87`, `R-INDEX-102`, `R-INDEX-105`, `R-INDEX-179`, `R-INDEX-184` | The reader accepts an index with a scoped claim in it, and a judgment against the snapshot that shows stone at the floor cell, as `overlap-drift` does, reads 3 of its 5 live records: the floor record, which drifted, and the claim's two, since the records of `doorway` at the two door cells are retained by the claim and not judged. It is the index of `merged-doorway` with two records added by hand for a second apply, the receipt fixture `doorway-twice-claimed`: the scoped claim of `paint` under the scoped role `shapes:glaze` at the two door cells, beside the live records of `doorway` under `core:base` at the floor and at both halves of the door, so each door cell has one live record of a scoped role. No case merges a claim, since the plan directory fixtures hold no plan with a scoped role, and the plan behind the second receipt has neither `paint` nor `shapes:glaze`: `IndexChangeTest` and `OwnershipIndexTest` pin the merge of `R-INDEX-178` |
| `since-not-merged` | `R-INDEX-22` | `R-INDEX-22`, `R-INDEX-55` | A record merged by a receipt the store does not hold |
| `since-rollback` | `R-INDEX-22` | `R-INDEX-22`, `R-INDEX-55` | A record names the done indexed rollback receipt as its `since`, over the store of `rolled-back-index-only` with the rollback's `index.after` updated to match the manifest |
| `until-not-merged` | `R-INDEX-23` | `R-INDEX-23`, `R-INDEX-55` | A record retired by a receipt the store does not hold |
| `manifest-receipt-other` | `R-INDEX-87` | `R-INDEX-87`, `R-INDEX-89`, `R-INDEX-55` | A manifest whose fingerprint is not the `index.after` of the receipt it names |
| `acceptance-gap` | `R-INDEX-83` | `R-INDEX-83`, `R-INDEX-89`, `R-INDEX-55` | One acceptance file, numbered 2 |
| `acceptance-not-canonical` | `R-INDEX-84` | `R-INDEX-84`, `R-INDEX-89`, `R-INDEX-55` | An acceptance file written with indentation |
| `acceptance-invalid` | `R-INDEX-85` | `R-INDEX-85`, `R-INDEX-89`, `R-INDEX-55` | An acceptance file with a member its schema does not allow |
| `acceptance-receipt-unknown` | `R-INDEX-86` | `R-INDEX-86`, `R-INDEX-89`, `R-INDEX-55` | An acceptance file whose `receipt` is no receipt of the store |
| `acceptance-after-other` | `R-INDEX-88` | `R-INDEX-88`, `R-INDEX-89`, `R-INDEX-55` | The manifest's `receipt` is the receipt an acceptance file names, but the manifest's fingerprint is not that file's `after` |
| `drift-accepted` | none | `R-INDEX-83`, `R-INDEX-88`, `R-INDEX-93`, `R-INDEX-102`, `R-INDEX-105`, `R-INDEX-113`, `R-INDEX-114` | A second acceptance of drift retires the four records of `adopt-partly-in-place` that a snapshot shows changed, into `a-000000000002`, and keeps the first acceptance file and the manifest's `receipt`; the manifest is tied to the store by the second acceptance's `after` |
| `drift-all-accepted` | none | `R-INDEX-88`, `R-INDEX-107` | An index with every record retired by acceptance verifies with no record, and a diff agrees on none |
| `drift-unreadable-plan` | none | `R-INDEX-101`, `R-INDEX-104`, `R-INDEX-111` | A record at a cell its receipt adopted, with no plan of the receipt in `.ae/plans/`, stops the judgment with `AE5006` `unknown`, named by the plan and placed at its directory |
| `merged-doorway` | none | `R-INDEX-27`, `R-INDEX-29`, `R-INDEX-31`, `R-INDEX-56` | The apply of `door-and-floor-removed` merged into a site with no index: the floor cell and the two halves of the door each get a record of `doorway` |
| `merged-overlap` | none | `R-INDEX-28`, `R-INDEX-29`, `R-INDEX-56`, `R-INDEX-100`, `R-INDEX-104`, `R-INDEX-111` | The apply of `door-removed` merged over it: its two records retire the first apply's at the door, and the floor cell keeps the first apply's. Both applies finished at tick 1728003, so a snapshot read at that tick is too early for both, and the finding is named by the lowest receipt id |
| `overlap-drift` | none | `R-INDEX-93`, `R-INDEX-102`, `R-INDEX-105`, `R-INDEX-113`, `R-INDEX-114`, `R-INDEX-115` | The same index against a snapshot that shows stone at the floor cell: the record of the first apply drifted, and the acceptance retires it into `a-000000000001` while it keeps the second apply's records and the manifest's `receipt` |
| `overlap-accepted` | none | `R-INDEX-86`, `R-INDEX-88`, `R-INDEX-113`, `R-INDEX-114` | The index that acceptance leaves: the acceptance file names the second apply's receipt, which is the manifest's `receipt`, and the manifest is tied to the store by the acceptance's `after`. The record it holds has the first apply as its `since` |
| `overlap-unmerged` | none | `R-INDEX-33`, `R-INDEX-34`, `R-INDEX-35`, `R-INDEX-36`, `R-INDEX-87`, `R-INDEX-100`, `R-INDEX-104` | Unmerging the second apply over the index with the acceptance makes the first apply's door records live again and keeps the acceptance file; a snapshot read in the tick the rollback finished in, 1728103, is too early to judge them, the equal tick included |
| `unreconciled-several` | none | `R-INDEX-98`, `R-INDEX-104`, `R-INDEX-111` | An index that shows the first apply only, over a store with a `prepared` apply and two `done` applies with no `index`: the judgment stops with `AE5005` `unreconciled`, named by the lowest id, the `prepared` one |
| `drift-and-unread` | none | `R-INDEX-102`, `R-INDEX-105`, `R-INDEX-106`, `R-INDEX-113`, `R-INDEX-114` | The index of `merged-adopted` against a snapshot that starts at `y` 0 and shows a changed chest cell: one record drifted and the two records of the confirm cells at `y` -1 are not read, so a drift outranks the unread records, and the acceptance retires the one drifted record and none of the unread |
| `drift-and-unread-accepted` | none | `R-INDEX-88`, `R-INDEX-113` | The index that acceptance leaves: the record of the changed cell is in `a-000000000001` and the two unread records are still live |
| `drift-masked` | none | `R-INDEX-102` | The index of `merged-vanilla-lines` against the snapshot `1cc82374` of the check fixtures, read after the apply: the wall at `[3, 0, 8]` has `up` false where the apply wrote true, and the gate at `[5, 0, 8]` has `in_wall` true where it wrote false. The request of the receipt masks both properties, so neither is drift and the diff agrees on all 17 records |
| `drift-unmasked` | none | `R-INDEX-102` | The same index against that snapshot with the stone at `[9, 0, 2]` changed to dirt, which no mask names: the record at that cell drifted, and the two masked differences still are not, so the diff reports 1 of 17 records |
| `drift-retained-write-mask` | none | `R-INDEX-102`, `R-INDEX-186` | At `[32, 0, 0]`, receipt 1 writes an oak log with axis x under exact equality for keeper and co-owner gone. Receipt 2 writes stone for gone under a scoped role and masks the oak log axis. Index-only receipt 3 releases gone in both capacities and carries keeper's share forward. The snapshot shows an oak log with axis z, which differs under receipt 1's equality. The diff reports the surviving record with receipt 3 as its since |
| `co-owner-held` | none | `R-INDEX-11`, `R-INDEX-19`, `R-INDEX-22`, `R-INDEX-56`, `R-INDEX-87` | A captured index at receipt 2 with keeper ID 1 and gone ID 2: the only live record is keeper's at `[32, 0, 0]`, co-owned by gone, outside the snapshot's readable coverage. Gone has no primary-owner record |
| `co-owner-released` | none | `R-INDEX-11`, `R-INDEX-27`, `R-INDEX-56`, `R-INDEX-186` | The release-only receipt 3 retires the co-owned record and adds keeper alone, retaining both element IDs and counters; no world cell is written |
| `co-owner-unmerged` | none | `R-INDEX-12`, `R-INDEX-33`, `R-INDEX-34`, `R-INDEX-35`, `R-INDEX-36`, `R-INDEX-56` | Receipt 4 rolls back the release-only receipt: the added keeper record is removed and the exact original co-owned bytes are live again |
| `co-owner-returned` | none | `R-INDEX-11`, `R-INDEX-19`, `R-INDEX-22`, `R-INDEX-56`, `R-INDEX-87` | The hand-made reintroduction companion after receipt 4: keeper's replacement is retired and its new live record again has gone as a co-owner, since 4, without any primary-owner record for gone |
| `release-dimension-isolated` | none | `R-INDEX-11`, `R-INDEX-22`, `R-INDEX-23`, `R-INDEX-87`, `R-INDEX-89` | Hand-specified two-dimension seed: gone=1, Overworld [32,0,0] retired since1/until2, Nether [32,0,0] live since1; receipt2 captures it |
| `release-dimension-live` | none | `R-INDEX-11`, `R-INDEX-22`, `R-INDEX-23`, `R-INDEX-87`, `R-INDEX-89` | The isolated seed plus live Overworld gone at [33,0,0] since2 |
| `release-dimension-released` | none | `R-INDEX-11`, `R-INDEX-22`, `R-INDEX-23`, `R-INDEX-87`, `R-INDEX-89`, `R-INDEX-27`, `R-INDEX-186` | Merge of release-dimension-live receipt3 retires only Overworld [33,0,0]. The Nether file and its fingerprint are byte-identical; gone retains ID1 |
| `release-dimension-corrupt-nether` | `R-INDEX-8` | `R-INDEX-8`, `R-INDEX-89` | Manifest and receipt bytes exactly match release-dimension-isolated; only the Nether far chunk is corrupt |
| `release-dimension-missing-nether` | `R-INDEX-7` | `R-INDEX-7`, `R-INDEX-89` | Manifest and receipt bytes exactly match release-dimension-isolated; only the Nether far chunk is absent |
| `release-dimension-corrupt-overworld` | `R-INDEX-8` | `R-INDEX-8`, `R-INDEX-89` | Manifest and receipt bytes exactly match release-dimension-live; only the Overworld far chunk is corrupt |
| `release-dimension-missing-overworld` | `R-INDEX-7` | `R-INDEX-7`, `R-INDEX-89` | Manifest and receipt bytes exactly match release-dimension-live; only the Overworld far chunk is absent |
| `release-mixed-held` | none | `R-INDEX-11`, `R-INDEX-22`, `R-INDEX-23`, `R-INDEX-87`, `R-INDEX-89` | Hand-specified receipt2 seed with keeper=1,coowner=2,live=3,tombstone=4,table=5,elsewhere=6. Far Overworld keeper+coowner [32,0,0], live owner [33,0,0], tombstone [34,0,0]; elsewhere is live only in Nether. Table has no records |
| `release-mixed-released` | none | `R-INDEX-11`, `R-INDEX-22`, `R-INDEX-23`, `R-INDEX-87`, `R-INDEX-89`, `R-INDEX-27`, `R-INDEX-74`, `R-INDEX-75`, `R-INDEX-186` | Merge of release-mixed-selected receipt3 retires live and keeper+coowner, adds keeper alone at [32,0,0], and adds keeper confirm [1,-1,1]. Tombstone/table/elsewhere IDs and Nether bytes/fingerprints are unchanged |
