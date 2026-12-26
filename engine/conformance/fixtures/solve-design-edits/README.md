# Design edits a solve proposes

A `Solution` can carry edits to the design beside its solved file and its store files. They are part
of one offer: a person reviews the text with the solved file, and accepts or refuses both.

## What a solver can propose

`Solution.edits` is a list of `DesignEdit`, empty by default, of at most 1,024 entries.

| Edit | What it does |
|---|---|
| `Members` | Sets members of the solved element, as a tool's `Proposal` does |
| `NewElement` | Adds an element of a kind, by component, kind and name, with its member values |
| `GuardBox` | Adds a `protection` that `allows` the solved element, or brings the one of that name up to date |
| `RemoveGuard` | Deletes the `protection` of that name |

- `NewElement` and `GuardBox` take the design file to write in, or none for the file that holds the
  solved element. The file is a design file of the site, or a path at which the site could have one
  and has nothing, which the edit creates. `site.ae` and a file of a locked library are refused.
  [R-SOLVEEDIT-1]
- A file to create is refused when its path is the path of another file, is below one, or is a folder
  on the way to one, with letter case and Unicode composition left out of the comparison: paths that
  differ only in case, or in being composed (NFC) or decomposed (NFD), are one path. The other files
  are those of the site, those the same solution creates and, in a run of several solves, those that
  earlier offers create. A name in the path has at most 200 bytes of UTF-8. Otherwise a set could be
  accepted on one file system and lose a file, or stop halfway, on another. [R-SOLVEEDIT-19]
- A value nests at most 64 levels of lists and records, and every text in an edit is valid Unicode.
  An edit beyond that is refused like any other. [R-SOLVEEDIT-20]
- The kind of a `NewElement` is one of the solver's own component or of a component that it
  requires, directly or through another, and the `site` block's `uses` must list that component.
  [R-SOLVEEDIT-2]
- A solver changes no element but the one it solves. When the site has an element with the name and
  the kind of a `NewElement`, the edit does nothing, whatever its members are: it may have been
  changed by hand since. When the name belongs to anything else, the solution is refused.
  [R-SOLVEEDIT-3]
- `GuardBox` and `RemoveGuard` touch an existing `protection` only when its `allows` names the
  solved element. Any other block of that name refuses the solution. A protection does not say which
  element it guards for, so this holds for every name it lists: the solver of an element that a
  guard lets in may give that guard another box, add names to it or remove it. Each such change is
  in the text the offer shows. A solver should name its guard after its own element, so that two
  solvers do not come to share one. A `RemoveGuard` for a name the site does not have does nothing.
  A comment above a deleted block stays, since it can be about more than the block. A file that
  `ae fmt` would not change is still such a file afterwards. [R-SOLVEEDIT-4]
- A new `GuardBox` lists the solved element in `allows`, and after it the further elements that the
  edit names, in the order it gives them. For an existing block it sets the box, keeps the names in
  `allows` and the file the block is in, and adds at the end of `allows`, in the order the edit
  gives them, each name of the edit that is not there yet. The name of the solved element among the
  further ones adds nothing. An edit without further names lists the solved element alone.
  [R-SOLVEEDIT-5]
- A `GuardBox` takes no name out of `allows`, since a person may have added it. A name of the edit
  that a person took out is proposed again. A name given twice in one edit is refused when the edit
  is made. A name that is no element which a protection can allow (`R-ALLOW-2`) refuses the
  solution. [R-SOLVEEDIT-21]
- Two edits of one name, or two `Members`, are refused when the `Solution` is made.
  [R-SOLVEEDIT-6]
- An edit whose value is what the design holds already produces no text change. Solving the accepted
  design again therefore offers no design edit. [R-SOLVEEDIT-7]

## How the Engine checks them

The Engine prints the edits into the captured design files as it prints a tool's, with new blocks at
the end of their file in the order the solution gives them. A blank line separates a new block from
a block before it, and a block appended after a trailing comment stands directly under it, as
`ae fmt` lays a file out. The Engine then binds the whole site with the result and the staged solved
file.

- When the edited site has a finding of syntax, binding or form that the captured site does not
  have, the solution is refused. A kit is judged as an editor compile judges it, by the text of its
  open document when the kit also has a file. A new element that waits for a solve of its own is not
  a finding here. [R-SOLVEEDIT-8]
- The context saved in the solved file is the one the solve observed. The Engine compares it with
  the edited site by the rules that decide whether a solved file is stale, and refuses the solution
  when it is. A `protection` that allows the solved element passes, because it is not one of the
  boxes the solver was given (`R-ALLOW-8`, `R-ALLOW-9`). [R-SOLVEEDIT-9]
- `Problem.digestWith(edits)` gives what `digest()` of the solved element will be once those member
  edits are accepted. A solution with `Members` whose solver called `digest()` and did not call
  `digestWith` with the same edits is refused, since the digest it saved would be out of date at
  once. A default element that the edited element still leaves out counts as `R-DEFAULT-6` says. A
  solver that keeps a record of its members in another way has to keep the edited values. When an
  edit changes a member that names another element, the solver has no way to read the digest of the
  one it will name. The accepted solve is then pending once, and a second solve settles it.
  [R-SOLVEEDIT-10]
- A refused solution ends the job `failed`. Nothing is offered, neither the solved file nor the
  store files, and the report's summary names the edit and says why. Reasons found while printing
  the edits come before reasons found by binding the edited site, which can be bound only once
  every edit is printed. Of several reasons found by the same one of the two, it gives the first, by
  the order of the edits in the solution and then by member name in code point order.
  [R-SOLVEEDIT-11]

## The offer

- `edit.documentChanges` holds, after the `solvedFile` entries and the `solverStore` if any, one
  `designFile` for each design file whose text changes, in code point order of path. It has the
  file's `uri`, the `version` of the open document or null, the `fingerprint` of the text the edits
  apply to or null for a file to create, and the text `edits`, in ascending order and not
  overlapping. See `serve-job.schema.json`. [R-SOLVEEDIT-12]
- Asking for the result refuses with `content_modified` when the text of any of those files is no
  longer the captured one, or when a file to create exists. The text that counts is the one held
  when the result is asked for, open documents included, also when the job is still running then.
  Whether a file to create is on disk is read when the answer is made. One that appears before the
  job has printed its edits fails the job instead (`R-SOLVEEDIT-19`). Other files are not looked
  at, so a name that one of them has given to another block since is found by the next plan.
  [R-SOLVEEDIT-13]
- A client applies every entry of `documentChanges` or none. It checks each guard before it writes
  anything, and refuses an offer with a kind of entry it does not know. [R-SOLVEEDIT-14]
- Refusing the offer writes nothing in the design, `data/solved` or `data/stores`.
  [R-SOLVEEDIT-15]

## Runs of several solves

- In an `ae solve --stale` run, a job captures the design with the edits of the run's earlier jobs
  applied, as it captures their solved files and store files. [R-SOLVEEDIT-16]
- The fingerprints and edits in a job's result therefore apply to the text the earlier offers of the
  review set leave. A client applies the set in solve order, checking each guard against that text,
  and accepts all of it or none. [R-SOLVEEDIT-17]
- Edits never add an element to the run. An element that was solved earlier in the run or was not
  part of it can be left pending by an edit, for example when its solver asked for the protections
  and a new one would stop it. A new element with a solved member is pending too. The run's last
  event lists these names as `pending`, in code point order, leaves the field out when there are
  none, and its text says to run again once the set is accepted. A second run solves them.
  [R-SOLVEEDIT-18]

## Cases

`SolveDesignEditsConformanceTest` of the CLI runs each case as a saved site, in the shape of the
`solve-stale` fixtures. `kinds.txt` asks for a fixture solver that proposes design edits (the
`designs` line), and `edits.txt` gives the edits each element's solver proposes. `run.txt` lists
the runs and what each offered, and `after/` holds the design files that accepting leaves. A
client in the tests applies the offers in solve order, checks each guard and refuses a whole set
that holds a kind of change it does not know. `served`, `served-held` and `served-kits` are run
through `ae serve`, the last with the documents under its `open` directory open in the editor.

```sh
./gradlew :cli:conformance --tests '*SolveDesignEditsConformanceTest'
```

| Case | Requirements |
|---|---|
| `accepted` | `R-SOLVEEDIT-2`, `R-SOLVEEDIT-5`, `R-SOLVEEDIT-7`, `R-SOLVEEDIT-9`, `R-SOLVEEDIT-12`, `R-SOLVEEDIT-14` |
| `appended-layout` | `R-SOLVEEDIT-12`, `R-SOLVEEDIT-14` |
| `beyond-limits` | `R-SOLVEEDIT-11`, `R-SOLVEEDIT-20` |
| `composed-names` | `R-SOLVEEDIT-19` |
| `context-changed` | `R-SOLVEEDIT-9`, `R-SOLVEEDIT-11` |
| `existing-element` | `R-SOLVEEDIT-3` |
| `foreign-guard` | `R-SOLVEEDIT-4`, `R-SOLVEEDIT-11` |
| `guard-allows` | `R-SOLVEEDIT-5`, `R-SOLVEEDIT-7`, `R-SOLVEEDIT-21` |
| `guard-shared` | `R-SOLVEEDIT-4` |
| `guard-unknown-name` | `R-SOLVEEDIT-11`, `R-SOLVEEDIT-21` |
| `foreign-kind` | `R-SOLVEEDIT-2` |
| `foreign-removal` | `R-SOLVEEDIT-4` |
| `guard-updated` | `R-SOLVEEDIT-4`, `R-SOLVEEDIT-5`, `R-SOLVEEDIT-7`, `R-SOLVEEDIT-9` |
| `kept-members` | `R-SOLVEEDIT-7`, `R-SOLVEEDIT-10` |
| `kernel-blocks` | `R-SOLVEEDIT-3`, `R-SOLVEEDIT-10` |
| `kit-named` | `R-SOLVEEDIT-8` |
| `kit-registry` | `R-SOLVEEDIT-8` |
| `library-guard` | `R-SOLVEEDIT-1` |
| `locked-file` | `R-SOLVEEDIT-1` |
| `member-data` | `R-SOLVEEDIT-10` |
| `member-default` | `R-SOLVEEDIT-10` |
| `member-edit` | `R-SOLVEEDIT-7`, `R-SOLVEEDIT-10`, `R-SOLVEEDIT-14` |
| `member-edit-outdated` | `R-SOLVEEDIT-10`, `R-SOLVEEDIT-11` |
| `name-taken` | `R-SOLVEEDIT-3`, `R-SOLVEEDIT-11` |
| `new-file` | `R-SOLVEEDIT-1`, `R-SOLVEEDIT-12`, `R-SOLVEEDIT-14` |
| `outside-file` | `R-SOLVEEDIT-1` |
| `overlap` | `R-SOLVEEDIT-8` |
| `refusal-order` | `R-SOLVEEDIT-10`, `R-SOLVEEDIT-11` |
| `refused-files` | `R-SOLVEEDIT-1`, `R-SOLVEEDIT-19` |
| `refused-offer` | `R-SOLVEEDIT-15` |
| `removed-guards` | `R-SOLVEEDIT-4`, `R-SOLVEEDIT-12` |
| `required-kind` | `R-SOLVEEDIT-2` |
| `served` | `R-SOLVEEDIT-12`, `R-SOLVEEDIT-13` |
| `served-held` | `R-SOLVEEDIT-13`, `R-SOLVEEDIT-19` |
| `served-kits` | `R-SOLVEEDIT-8` |
| `site-file` | `R-SOLVEEDIT-1` |
| `stale-failed` | `R-SOLVEEDIT-11` |
| `stale-names` | `R-SOLVEEDIT-19` |
| `stale-pending` | `R-SOLVEEDIT-18` |
| `stale-reads-added` | `R-SOLVEEDIT-16`, `R-SOLVEEDIT-17` |
| `three-jobs` | `R-SOLVEEDIT-16`, `R-SOLVEEDIT-17` |
| `unbound-edit` | `R-SOLVEEDIT-8`, `R-SOLVEEDIT-11` |
| `unlisted-component` | `R-SOLVEEDIT-2` |

`R-SOLVEEDIT-6` is refused when the `Solution` is made, which `AuthoringApiTest` checks.
