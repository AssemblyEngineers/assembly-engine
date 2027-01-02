# The forms of the JSON events

With `--json` before the command word, a command writes its events as canonical JSON, one object on each line. A program that checks those objects strictly stops at a member it has never met. So the events have forms, and a program asks for the one it can read.

## Choosing a form

`ae --json --events <form> <command> ...` chooses the form. The option stands before the command word, in either order with `--json`, and every command takes it.

| Form | Who gets it |
|---|---|
| `1` | A program that names no form, or that names this one. |
| `2` | A program that gives `--events 2`. |

A command whose events are the same in both forms writes the same bytes for both.

`--events` needs `--json`, since the text for a person has no forms. A missing value, a value that is not a form, and `--events` after the command word are refused like any other mistake on the command line: status 2, and nothing is read or written. An `ae` from before the forms refuses the option in the same way, as an unknown option. A program that meets that refusal can run the command again without the option, and read form 1.

## Form 1

Form 1 is fixed. Its events keep their members, their order and their meaning, and no member is added. A new finding code can still appear in it, as in any release.

## Form 2

Form 2 has the members of form 1, except where a section below says otherwise. A reader of form 2 ignores members it does not know. A new member can then arrive in any release and needs no further form. A member that form 2 has keeps its name, type and meaning.

### A finished plan

In form 1 the `finished` event of `ae plan` has a warning, AE5007 with the cause `nothing_written`, for every element whose cells are all in place. An assembly that has been built has one for nearly every element, so the event grows with the assembly and not with the change.

In form 2 the event has one more member, and leaves those warnings out for the elements that are finished.

| Member | Value |
|---|---|
| `unchanged` | The number of finished elements, 0 when there are none. |

An element is finished when it writes nothing because its cells are in place, and a build has already recorded that element under its name. The findings keep AE5007 in every other case, because there it can point at a mistake:

- The element has never been built under this name. It may repeat what another element built, or it may have been renamed.
- The cause is `sets_no_cells`.

`unchanged` counts the warnings left out. Adding it to the AE5007 findings with the cause `nothing_written` that remain gives the number that form 1 has.

The text for a person always counts. The line `unchanged: 12 elements`, or `unchanged: 1 element`, stands after the findings and before the line that names the plan. It is absent when the number is 0.

The manifest and the other files of the plan are the same whichever form is asked for.

The exit status of a plan that is blocked still changes in form 2, and its event gains members that say so. Until this section describes them, a program must not take status 0 to mean that the plan can be applied.

### Tested syntax fixes

In form 2 a fix in `explanation.fixes` that a syntax check has tested has the member `sure`, with the value `certain` or `likely` as [Syntax recovery](syntax-recovery.md) defines them. Any other fix has no such member. Form 1 never has it.

## A finished check

Form 1 retains the existing check events. Form 2 adds five members to each
`finished` event of `ae check`, including a verdict of `not_checked`.

| Member | Value |
|---|---|
| `groups` | Up to 16 distinct pairs of expected and found states, each with `expected`, `found`, `count` and `first` |
| `cells` | Up to 16 differing writes, each with `expected`, `found` and `at` |
| `groups_omitted` | Number of distinct pairs beyond the group limit |
| `cells_omitted` | Number of differing writes beyond the cell limit |
| `game_changes` | Object with integer counts `leaves` and `soil` |

Each state contains `block` and `properties`. The expected state is the plan's write.
The found state is what the snapshot holds. A change in block entity data alone
counts as a difference and adds `data_differs: true` to its group and cells. The
event carries neither the data nor its fingerprint.

Group mismatches by the reported pair. Sort by decreasing count, then by expected
block ID, found block ID and first coordinate. Compare IDs in code point order.
Coordinates are integer arrays in x, y, z order. Use ascending numeric order by
x, then y, then z to pick the first coordinate and order the cells in each group.
List cells in group order. Apply the two limits independently after counting every
mismatch. The number of listed cells plus `cells_omitted` equals `cells_differing`
for a cell difference.

Count writes accepted by the leaf distance and turned soil rules separately from
mismatches. These counts can accompany a landed, physical difference or cell
difference verdict. A verdict of `not_checked` reports zero changes. Use empty
arrays and zero counts when there are no entries. A claimed, unread or confirmed
cell contributes to none of these counts.

## Verification

Run one command in form 1 with the option and without it and compare the bytes. Build several hundred elements, add one, and plan again: the text and the event of form 2 have the same length as for a handful of elements, apart from the digits of the count. Cover a renamed element, an element that repeats the blocks of another and an element that sets no cells. Cover each refusal above.
