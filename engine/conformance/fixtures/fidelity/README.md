# Fidelity fixtures

These conformance fixtures cover fidelity. Each case is a site, every request that
an apply of its plan sends with the answer it gets or the loss of its connection, in order, and
the outcome. Every file here is
exact bytes, so `.gitattributes` turns off line-ending conversion for the directory.

## Layout

A case is a directory. It holds:

| File | Holds |
|---|---|
| `case.txt` | what the case shows, citing the ids it verifies |
| `command.txt` | optional: the arguments after `ae`, one per line, which are `apply`, the site's one plan id, `--servers`, `servers.json`, `--server`, `sandbox` and, for a dry run, `--dry-run`; without it the command is that without `--dry-run` |
| `site.base` | optional: the site the case starts from, as a directory under `engine/conformance/fixtures/`; without it the site is `plan-directory/chest-payload`, and a plan that writes two payload blocks starts from a site under `sites/` |
| `site/` | optional: files laid over the base site, replacing any file of the same path |
| `exchanges.txt` | every request the apply sends, in order, one per line |
| `stdout.txt` | the finding lines the apply prints |
| `findings.txt` | the same findings, one per line in the order printed: code, cause, path or `-`, and `-` for the line and column, which no finding of an apply has |
| `fidelity/` | optional: every file of the site's `.ae/fidelity/` after the apply, by its path there; without it the site holds none |

A line of `exchanges.txt` is six fields separated by single spaces: the server (`live` or
`sandbox`), the method, the path with its query, the request's body or `-` for none, the status,
and the answer's body or `-` for none. A body names a file relative to this directory, and its
bytes are the body exactly. The status `lost` with the answer `-` means the mod takes the request
and its connection ends before the whole answer, an I/O failure of the apply. The files under `answers/` are bodies that only these cases use; the
others are fixtures of the plan-directory, sync-protocol and apply contracts.

The files under `sites/` are sites that these cases alone start from, each a site with its stored
snapshot, its registry dump, its locked block pack and the plan directory that `ae plan` writes for
it, as `plan-directory/README.md` lays a case out. The manifest's `info.engine.build` is the
fingerprint of the empty array there too. `sites/two-families` is a plan that writes a chest at
`[1, 0, 0]` and a barrel at `[2, 0, 0]`, whose block pack declares both families with a default
payload, over the registry dump of `plan-directory/chest-payload` with a barrel added. The barrel
is the first block id and the chest the second, though the plan lists the chest's cell first.
`sites/connected-payload` is a plan that writes two chests at `[1, 0, 0]` and `[2, 0, 0]` over the
registry dump of `plan-directory/chest-payload`, whose block pack gives the chest family a
connection rule for `type`, which is in its mask: the chest at `[1, 0, 0]` has the chest east of
it, so its `to` has `type` `left`, not the default `single`.

A finding line is the code, the cause, ` at ` and the place when the finding has one, `: ` and the
message the finding catalog's template gives.

## The conformance test

`FidelityConformanceTest` lays each case's site out in a temporary directory and runs
`ae apply <plan> --servers servers.json --server sandbox` in it, with `--dry-run` when the case's
`command.txt` gives it, against two scripted mods that answer each request in turn from
`exchanges.txt`. `servers.json` marks `sandbox` as a sandbox and `live` not, and both serve the one
site, so `live` is the sandbox's live server. Each mod requires its own key,
`Authorization: Bearer sandbox-key` or `live-key`, and fails the case on any request that is not
the next one scripted for it, or that is left unsent. A case with a lost answer ends in an I/O
failure, so the test expects exit status 4 and one `io failure` line on stderr; a dry run that
passes expects exit status 0 and empty stderr; every other case refuses, so it expects exit
status 1 and empty stderr. For each case it expects stdout equal to
`stdout.txt`, the findings it prints equal to `findings.txt`, and the site's `.ae/fidelity/` equal
to the case's `fidelity/` byte for byte. Every case but a dry run also leaves the empty lock file
`.ae/index/lock`, which step 3 takes, and no other file.

## The check

The `fidelityFixtures` task checks each case with a model of its own,
independent of every implementation. It checks the causes, their rules and
the causes placed at the plan, and the finding catalog for the messages. For each case it lays the
site out as the test does, then works out each request in turn and holds it to the next line of
`exchanges.txt`:

- it reads the site's block pack data with the reader of the `blockPacksFixtures` task and
  requires that the read gives no finding, since such a read refuses the plan before any request
  (`R-RCPT-85`), which the apply fixtures show;
- it takes steps 1 to 5 as given, holding only that the live info, the sandbox info and the
  registry are the requests sent and that each answer is its route's model;
- for a case whose `command.txt` gives `--dry-run`, it requires that the plan writes a payload
  family, since the case shows nothing otherwise, and then works out no other request, the line
  `dry run passed: <plan id>` as the output and no record (`R-FIDELITY-39`);
- it finds the plan's payload families in its cell files, takes their families from that read,
  then applies the rules and record test to each family in code point order of block
  ids;
- for each family without a record it sends the sample requests, judging each answer by the
  sync protocol's model of its route, compares the readback by `R-SYNC-56` with its own NBT
  reader, and writes the record of a sample that passed, validated against the record schema;
- when a sample loses an answer, it sends the restore `R-FIDELITY-38` gives, if any, takes no
  answer of it, and ends the apply with no finding, and a lost answer anywhere else is a finding
  of the check;
- after a sample, it asks for the info again;
- it takes step 8 as given: the protection list it sends, named by the site's `site` block, `hall`
  (`R-SYNC-142`), must be refused with a cause of `AE6001`.

It fails when a `command.txt` is not one of the two commands above, when a request differs from the script, when the script ends early or goes on after the
last request, when `stdout.txt` is not exactly the lines worked out or `findings.txt` exactly
their findings, when `fidelity/` is not
exactly the site's records afterward, when a case's findings break a rule the case does not
cite, and when a case loses an answer and does not cite `R-FIDELITY-38`. It also fails when the ids a row cites are not those `case.txt` cites, when a case has no
row or a row no case, when a file under `answers/` is the body of no exchange, when a site under
`sites/` is the base of no case, when a jar in any case or site holds a class file whose major
version is not 65535 (the Java Virtual Machine then refuses to define it, as the `block-packs`
fixtures' README describes), when a requirement has no case, and when there are no fixtures or no
cases.

`FidelityConformanceTest` also runs three tests of its own for the other I/O failure of
`R-FIDELITY-38`, a wait that is interrupted, which `exchanges.txt` cannot script because it holds
only answers. Each runs `follow-lost`, `readback-lost` or `cleanup-lost` without its lost exchange,
and the mod interrupts the apply instead while it waits before that request. The apply must send
the rest of the case's requests and nothing else, end with exit status 4, leave the interrupt set
and write no record.

## Cases

| Case | Shows | Requirements |
|---|---|---|
| `all-three` | a readback that differs, a run that wrote nothing and a cleanup that differs give three findings in the order of the stages | `R-FIDELITY-26`, `R-FIDELITY-27`, `R-FIDELITY-28`, `R-FIDELITY-33`, `R-FIDELITY-34` |
| `cleanup-fault` | a refused lookup after the restore ends the cleanup with `AE6001` | `R-FIDELITY-29`, `R-FIDELITY-33` |
| `cleanup-lost` | a lost answer to a lookup of the cleanup ends the apply with no other request, since the restore was sent | `R-FIDELITY-38` |
| `differs-malformed` | a readback payload not in the form of `R-SYNC-52` equals no payload | `R-FIDELITY-26` |
| `differs` | a readback with an unmasked property changed gives `differs`, after the cleanup | `R-FIDELITY-26`, `R-FIDELITY-33`, `R-FIDELITY-34` |
| `dry-run` | a dry run of a plan whose chest has no record skips step 7: it sends no fidelity request and no protection list, writes no record, and passes | `R-FIDELITY-39` |
| `follow-lost` | a lost answer to a lookup of a queued run sends the run's restore once, whose 409 is not read, and ends the apply | `R-FIDELITY-38` |
| `info-fault` | a refused info that begins a sample gives `AE6001` at the record path | `R-FIDELITY-29`, `R-FIDELITY-37` |
| `info-invalid` | a sample's info that is not an info gives `invalid_members` at the record path | `R-FIDELITY-15`, `R-FIDELITY-30`, `R-FIDELITY-37` |
| `invalid-record-directory` | a directory at the record path is not a record | `R-FIDELITY-7`, `R-FIDELITY-11` |
| `invalid-record-not-canonical` | a record that is not canonical JSON is not a record | `R-FIDELITY-7`, `R-FIDELITY-11` |
| `invalid-record-other-declaration` | a record of another declaration is not a record | `R-FIDELITY-7`, `R-FIDELITY-11` |
| `invalid-record-other-mod` | a record of the family's block and declaration whose behavior gives another `mod` is not a record | `R-FIDELITY-7`, `R-FIDELITY-11` |
| `invalid-record-other-states` | a record whose behavior gives another `states` is not a record | `R-FIDELITY-7`, `R-FIDELITY-11` |
| `invalid-record-other-version` | a record whose behavior gives another `version` is not a record | `R-FIDELITY-7`, `R-FIDELITY-11` |
| `invalid-record-schema` | a record the schema refuses is not a record | `R-FIDELITY-7`, `R-FIDELITY-11` |
| `no-family-declared` | a pack that declares a family for dirt and none for the chest gives `no_family` at the plan | `R-FIDELITY-4`, `R-FIDELITY-8`, `R-FIDELITY-36` |
| `no-family` | a family without a `default_payload` gives `no_family` at the plan | `R-FIDELITY-4`, `R-FIDELITY-8`, `R-FIDELITY-36` |
| `no-mod-version` | a mod the registry gives no version gives `no_mod_version` | `R-FIDELITY-6` |
| `no-payload-family` | a plan with no payload sends no request of step 7 | `R-FIDELITY-40` |
| `no-scratch-box` | an info with `scratch_box` null ends the sample with `no_scratch_box` | `R-FIDELITY-16`, `R-FIDELITY-32`, `R-FIDELITY-36` |
| `not-restored` | a cleanup with a differing cell gives `not_restored` | `R-FIDELITY-28` |
| `not-written` | a run that wrote no cell gives `not_written`, and a restore already restored needs no lookup | `R-FIDELITY-25`, `R-FIDELITY-27` |
| `readback-fault` | a refused readback still restores the run | `R-FIDELITY-24`, `R-FIDELITY-29`, `R-FIDELITY-33` |
| `readback-lost` | a lost answer to a readback of a done run sends the run's restore once, follows no cleanup, and ends the apply | `R-FIDELITY-38` |
| `recorded` | a family with its record is not sampled and the info is not asked again | `R-FIDELITY-9`, `R-FIDELITY-11`, `R-FIDELITY-35` |
| `reread-invalid` | an info asked again that is not an info is refused after the record is written | `R-FIDELITY-12`, `R-FIDELITY-35` |
| `restore-not-done` | a restore answered with a state that is not done gives `invalid_members` | `R-FIDELITY-30` |
| `run-failed` | a failed run gives `run_failed` and is not restored | `R-FIDELITY-22`, `R-FIDELITY-32` |
| `run-lost` | a lost answer to the run's `POST /v1/transactions` ends the apply with no restore, since no state of the run was read | `R-FIDELITY-38` |
| `run-other-cells` | a run's 202 for its key and request that counts two cells gives `invalid_members` and no lookup | `R-FIDELITY-20`, `R-FIDELITY-30` |
| `run-other-purpose` | a run's 202 for its key and request with no `purpose` gives `invalid_members` and no lookup | `R-FIDELITY-20`, `R-FIDELITY-30` |
| `run-other-request` | a run's 202 for its key that names another request gives `invalid_members` and no lookup | `R-FIDELITY-20`, `R-FIDELITY-30` |
| `run-other` | a run's 202 for another key gives `invalid_members` and no lookup | `R-FIDELITY-20`, `R-FIDELITY-30` |
| `run-refused` | a refused run gives `AE6006` with its cause | `R-FIDELITY-29`, `R-FIDELITY-32` |
| `run-refusal-status` | a valid `transaction_active` refusal body with status 400 gives `unexpected_status` at the record, and the sample ends without a record | `R-FIDELITY-29`, `R-FIDELITY-31`, `R-FIDELITY-32`, `R-FIDELITY-34` |
| `run-unexpected` | a status the route does not answer with gives `unexpected_status` | `R-FIDELITY-31` |
| `sampled-connected` | a chest whose property a connection rule predicts is not stale: it is sampled with the rule's property in the run's mask, passes, and gets its record | `R-FIDELITY-5`, `R-FIDELITY-19` |
| `sampled-masked` | a masked payload field that changed still passes | `R-FIDELITY-26` |
| `sampled` | a whole sample that passes, its record, and the info asked again | `R-FIDELITY-1`, `R-FIDELITY-10`, `R-FIDELITY-12`, `R-FIDELITY-13`, `R-FIDELITY-14`, `R-FIDELITY-15`, `R-FIDELITY-17`, `R-FIDELITY-19`, `R-FIDELITY-20`, `R-FIDELITY-21`, `R-FIDELITY-23`, `R-FIDELITY-24`, `R-FIDELITY-25`, `R-FIDELITY-26`, `R-FIDELITY-27`, `R-FIDELITY-28`, `R-FIDELITY-35` |
| `scratch-offset` | a scratch cell at negative coordinates that is not a chunk's corner is read from the chunk the coordinates divided by 16 and rounded down give, and its content is the run's `expect` | `R-FIDELITY-17`, `R-FIDELITY-19`, `R-FIDELITY-29`, `R-FIDELITY-32` |
| `scratch-unavailable` | a scratch chunk that is not ok gives `scratch_unavailable` before any run | `R-FIDELITY-18`, `R-FIDELITY-32` |
| `snapshot-ends-below-cell` | a snapshot whose height ends below the scratch cell gives `invalid_members` | `R-FIDELITY-30` |
| `snapshot-other-count-x` | a snapshot of two chunks in x gives `invalid_members` | `R-FIDELITY-30` |
| `snapshot-other-count-z` | a snapshot of two chunks in z gives `invalid_members` | `R-FIDELITY-30` |
| `snapshot-other-cx` | a snapshot of the chunk east of the scratch cell's gives `invalid_members` | `R-FIDELITY-30` |
| `snapshot-other-cz` | a snapshot of the chunk south of the scratch cell's gives `invalid_members` | `R-FIDELITY-30` |
| `snapshot-other-dimension` | a snapshot of another dimension gives `invalid_members` | `R-FIDELITY-30` |
| `snapshot-starts-above-cell` | a snapshot whose `min_y` is above the scratch cell gives `invalid_members` | `R-FIDELITY-30` |
| `stale-family` | a plan whose chest is not the family's sample content gives `stale_family` | `R-FIDELITY-5` |
| `two-families-first-fails` | a plan with a barrel and a chest samples the barrel first, and when it differs the chest is not sampled | `R-FIDELITY-10`, `R-FIDELITY-26`, `R-FIDELITY-33`, `R-FIDELITY-34` |
| `two-families-refused` | a barrel with no `default_payload` and a stale chest give two findings in block id order and no request of step 7 | `R-FIDELITY-4`, `R-FIDELITY-5`, `R-FIDELITY-8`, `R-FIDELITY-36` |
| `two-families-second-fails` | the barrel's sample passes and its record is written, then the chest's sample differs | `R-FIDELITY-10`, `R-FIDELITY-12`, `R-FIDELITY-26`, `R-FIDELITY-33`, `R-FIDELITY-34` |
