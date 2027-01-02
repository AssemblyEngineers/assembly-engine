# Elements that still stand

What a plan does with a released element whose blocks may still stand. The rules are `R-PLAN-400`
to `R-PLAN-405` in [the plan fixtures](../plan/README.md#elements-that-still-stand). Each case runs
`ae plan` and `ae apply` against a scripted server, so its receipts and ownership index are the
ones an apply makes.

## The site

The site `town` is in the overworld with bounds `[0, 64, 0]` to `[31, 79, 15]`. Its lock holds two
components.

`fixture.takeout` declares the take-out `remove = yes` with the listed roles `deck` (surface),
`rail` (body) and `mark` (overlay). Its kind `span` sets bedrock under `deck` on the bottom layer
of its box and upright oak logs under `rail` on the layers above. With `material = stone` the deck
is stone. With `remove = yes` it restores stone on the bottom layer as yielding earth under the
role `ground`, which the take-out does not list, and clears the layers above to air that nothing
owns. Its kinds `mark`, `tint` and `claim` set oak logs lying along x as overlays under the roles
of their names: `tint` is not listed and `claim` is scoped and not listed. An overlay on the deck
of a `span` owns the cell, and the `span` co-owns it.

`fixture.builders` declares no take-out. Its kind `lamps` sets upright oak logs.

The world starts as one layer of stone at y 64 in the chunk at the origin, with air above.

## Case files

`case.txt` says what the case shows. `steps.txt` is run from top to bottom, one step on a line.

| Step | Effect |
|---|---|
| `design`, then lines indented by two spaces | Writes those lines to `design.ae`, which is empty when there are none. Of two elements that set one cell in it, the later line takes the cell |
| `set <x> <y> <z> <block>` | Changes a block of the world by hand, with `[axis=x]` or `[axis=y]` after a log |
| `apply` | Plans against the world with a snapshot of tick 1200, applies the plan, which ends at tick 1728003, and writes its cells to the world |
| `apply-unanswered` | The same, with the answer to the transaction lost, which leaves the receipt prepared |
| `rollback-failed` | Rolls back the last apply against a mod that fails the transaction, which leaves the rollback's receipt failed |
| `rollback <tick>` | Rolls back the last apply, ending in that tick. It leaves the world of the case as it is, which is then what a snapshot taken before the rollback shows |
| `unlock <component>` | Takes the component out of `ae.lock` and out of the site |
| `dimension <id>` | Moves the site to that dimension |
| `plan` | The plan whose outcome the case records, against the world at tick 1800000. It takes the options `tick=<n>`, `chunks=<n>` for a snapshot of the first n chunks along x, `unread=<cx>` for a chunk the server did not read, `stage=<n>` for `--stage`, `cells` to record the cells each finding lists, which `ae plan --json` gives and its text leaves out, and `editor` for the compile an editor makes in place of `ae plan` |

`findings.txt` lists the plan's findings, each as its code, cause, path and line and column, with
`-` for a part it has none of. `expected.txt` holds each finding as the first form of the events has
it, then the line of `ae plan` that counts the finished elements, whether the plan blocks, the elements it releases and each finding it downgraded. An editor compile
writes no plan, so its `expected.txt` ends at the findings.
