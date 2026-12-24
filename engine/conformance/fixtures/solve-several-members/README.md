# A solve that answers for several solved members

An element kind can declare more than one solved member, as a bridge does whose layout is one file
and the ground it needs another. One solver can give several of them in one `Solution`, so that the
files it gives are always the answer of the same solve. A person accepts or refuses them together.

## What a solver can give

`Solution.member` and `Solution.data` are the first member. `Solution.others` is a list of
`SolvedMember`, each a member and its bytes, empty by default.

- Each member is a solved member that the kind of the solved element declares, and no two are the
  same. Two of the same are refused when the `Solution` is made. A name that is no solved member of
  the kind ends the job as it does for the first member, and nothing is offered. [R-SEVERAL-1]
- A solved member that the solution leaves out keeps the file it has, or stays without one. A solver
  cannot take a file away, so a kind whose member can become empty needs a payload that says so.
  When that file is stale, or is absent and the element cannot do without it, the element still needs
  a solve once the offer is accepted, and a run of `ae solve --stale` lists it in `pending`. A lowerer
  that works without an absent file gives no finding, and then nothing is listed. [R-SEVERAL-2]
- A solution without others is staged, reported and offered with the same bytes as before there
  were any. [R-SEVERAL-3]

## The files

- Each file has an envelope of its own, with the context of the one solve: every read the solver
  made is in each of them. A file is therefore stale whenever another of the same solve is, for what
  the envelope records. [R-SEVERAL-4]
- The job stages the first member as `solution` in its directory, and each other one as
  `solution.<member>`. All are in the `files` of the result. [R-SEVERAL-5]
- When a file cannot be staged the job ends `failed` and offers nothing, whether the solution
  gives one solved file or several. `ae solve` removes what the job wrote and nothing else. A
  served job discards its whole directory, so what the solver left there goes too. [R-SEVERAL-6]

## The offer

- `edit.documentChanges` starts with one `solvedFile` for each member: the first member, then the
  others in code point order of their names. The `solverStore` follows, if there is one, and then
  the design files as `R-SOLVEEDIT-12` says. The schema does not fix this order. A client refuses
  an offer in another one. [R-SEVERAL-7]
- The entries differ in `oldUri`, `newUri`, `previousFingerprint` and `solutionFingerprint`. The
  guard on the design text is the same in each. [R-SEVERAL-8]
- The `solutionFingerprint` of the `solverStore` is the one of the first entry. [R-SEVERAL-9]
- A client checks the guard of every entry before it writes anything, and applies all entries or
  none, as `R-SOLVEEDIT-14` says. [R-SEVERAL-10]
- When the solution edits the design, the Engine judges the edited site with every file of the
  solution staged. The context of each has to hold there. A file that the solution leaves out is not
  judged. When the edit makes it stale, its element is in `pending`. [R-SEVERAL-11]

## Runs of several solves

- `ae solve --stale` starts one job for an element, whatever number of its solved members is absent
  or stale. A later job of the run captures every file the earlier job proposed, and the accepted
  file of a member the job left out. [R-SEVERAL-12]
- Two solvers that list one kind stay `ambiguous_solver` in a stale run and in `ae/job/pending`,
  also when each gives another member. [R-SEVERAL-13]

## Cases

`SolveSeveralMembersConformanceTest` of the CLI runs each case as a saved site in the shape of the
`solve-stale` fixtures. In `kinds.txt` a kind can have several `solved` lines, and `gives.txt` lists
the members each element's solver gives, the first one first. `run.txt` has a `change` line for each
entry of an offer in order, and `after.txt` lists the files under `data/solved` once the set is
accepted, with the job each came from. The accepted files of `site.txt` are those of a solve of
`before.ae`, or of `design.ae` without one, whose solvers do what `accepted-edits.txt` says.
`edits.txt` gives the design edits of an element's solver as in the `solve-design-edits` fixtures,
and `block.txt` the entry of the job directory that the element's solver takes first, a directory
when its name ends in a slash. A `pending` line of `run.txt` holds what the run lists as pending.
When a run that was accepted lists some, the lines after `again` are those of a second run, whose
solvers edit no design. `pending.txt` is what `ae/job/pending` lists, as in the `solve-stale`
fixtures. `not-solved` holds one case for each name it refuses.

| Case | What it shows | Requirements |
|---|---|---|
| `both` | One solve gives both members, given in an order that is not the order of their names, with a store file and a design edit | `R-SEVERAL-4`, `R-SEVERAL-5`, `R-SEVERAL-7`, `R-SEVERAL-8`, `R-SEVERAL-9`, `R-SEVERAL-11` |
| `chain` | A road, a structure on it that gives both members and an earthwork that reads the structure's digest are stale. One run solves the three, and a second run finds nothing to solve | `R-SEVERAL-12` |
| `half-absent` | One of two files is missing. One job gives both | `R-SEVERAL-12` |
| `left-absent` | The solution leaves out a member that has no file, and its element stays pending | `R-SEVERAL-2`, `R-SEVERAL-12` |
| `left-edit` | A design edit makes the file of the left-out member stale, and the solution is offered | `R-SEVERAL-11` |
| `left-out` | The solution gives one of two members, and the other keeps its file | `R-SEVERAL-2`, `R-SEVERAL-12` |
| `left-stale` | The solution leaves out a member whose file is stale, and its element stays pending | `R-SEVERAL-2`, `R-SEVERAL-12` |
| `not-solved` | An other member is a raw file member, or no member of the kind | `R-SEVERAL-1` |
| `order` | One solve gives three members, the two others given in the reverse of the order of their names | `R-SEVERAL-7` |
| `refused-offer` | The file of the second member changes before acceptance, and nothing is written | `R-SEVERAL-8`, `R-SEVERAL-10` |
| `second-stale` | A design edit would outdate the context of the second file, and the solution is refused | `R-SEVERAL-11` |
| `served` | The same solve through `ae serve` gives the same offer | `R-SEVERAL-7` |
| `staging-failed` | The second file cannot be staged | `R-SEVERAL-6` |
| `staging-failed-alone` | The solution gives one solved file, which cannot be staged | `R-SEVERAL-6` |
| `store-taken` | The store files cannot be staged, and the directory that was there stays | `R-SEVERAL-6` |
| `two-solvers` | Two solvers list the kind, one for each member | `R-SEVERAL-13` |

`R-SEVERAL-3` is held by the existing cases of `solve`, `jobs`, `solve-stale` and
`solve-design-edits`, whose bytes do not change.
