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
- The kind of a `NewElement` is one of the solver's own component or of a component that it
  requires, directly or through another, and the `site` block's `uses` must list that component.
  [R-SOLVEEDIT-2]
- A solver changes no element but the one it solves. When the site has an element with the name and
  the kind of a `NewElement`, the edit does nothing, whatever its members are: it may have been
  changed by hand since. When the name belongs to anything else, the solution is refused.
  [R-SOLVEEDIT-3]
- `GuardBox` and `RemoveGuard` touch an existing `protection` only when its `allows` names the
  solved element. Any other block of that name refuses the solution. A `RemoveGuard` for a name
  the site does not have does nothing. [R-SOLVEEDIT-4]
- `GuardBox` always lists the solved element in `allows`, first when the block is new. For an
  existing block it sets the box and adds the names that are missing, and keeps the names already
  there and the file the block is in. [R-SOLVEEDIT-5]
- Two edits of one name, or two `Members`, are refused when the `Solution` is made.
  [R-SOLVEEDIT-6]
- An edit whose value is what the design holds already produces no text change. Solving the accepted
  design again therefore offers no design edit. [R-SOLVEEDIT-7]

## How the Engine checks them

The Engine prints the edits into the captured design files as it prints a tool's, with new blocks at
the end of their file in the order the solution gives them. It then binds the whole site with the
result and the staged solved file.

- When the edited site has a finding of syntax, binding or form that the captured site does not
  have, the solution is refused. A new element that waits for a solve of its own is not a finding
  here. [R-SOLVEEDIT-8]
- The context saved in the solved file is the one the solve observed. The Engine compares it with
  the edited site by the rules that decide whether a solved file is stale, and refuses the solution
  when it is. A `protection` that allows the solved element passes, because it is not one of the
  boxes the solver was given (`R-ALLOW-8`, `R-ALLOW-9`). [R-SOLVEEDIT-9]
- `Problem.digestWith(edits)` gives what `digest()` of the solved element will be once those member
  edits are accepted. A solution with `Members` whose solver called `digest()` and did not call
  `digestWith` with the same edits is refused, since the digest it saved would be out of date at
  once. A solver that keeps a record of its members in another way has to keep the edited values.
  [R-SOLVEEDIT-10]
- A refused solution ends the job `failed`. Nothing is offered, neither the solved file nor the
  store files, and the report's summary names the edit and says why. [R-SOLVEEDIT-11]

## The offer

- `edit.documentChanges` holds, after the `solvedFile` and the `solverStore` if there is one, one
  `designFile` for each design file whose text changes, in code point order of path. It has the
  file's `uri`, the `version` of the open document or null, the `fingerprint` of the text the edits
  apply to or null for a file to create, and the text `edits`, in ascending order and not
  overlapping. See `serve-job.schema.json`. [R-SOLVEEDIT-12]
- Asking for the result refuses with `content_modified` when the text of any of those files is no
  longer the captured one, or when a file to create exists. [R-SOLVEEDIT-13]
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
  event lists these names as `pending`, in code point order, leaves the field out when there are none, and its text says to run again once
  the set is accepted. A second run solves them. [R-SOLVEEDIT-18]

## Cases

The case files and the tests that read them are listed here when they are added.
