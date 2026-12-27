# Kinds that set no cells

R-NOCELLS-1. A component can register a kind with
`ElementKind.noCells(name, members, reads, lowerer)` at extension API 0.5.27. Its lowerer
must return an empty list on success. It has no features to publish. The declaration keeps
the members and reads, even when given presentation facts. A solved member is optional.
Rebuilding the kind with its lowerer keeps this promise. Pairing that lowerer with
features or supplying the data-only lowerer to `noCells` is an invalid argument.

R-NOCELLS-2. Bind, order and lower these elements as for any other kind with a lowerer.
Check solved data and reads, including named digests. A missing or stale answer that the
lowerer refuses with `missing_solution` or `stale_solution` gives the usual pending findings.
A failed prerequisite still blocks its readers. Other refusals retain their reasons.

R-NOCELLS-3. A successful empty result sets no cells and has no `AE5007 sets_no_cells`
finding. The element can still be read. Every nonempty result refuses the element with
`AE3003 refused` and the message `A kind declared to set no cells returned forms.` No
part of the output survives. A malformed result such as null still ends planning as usual.

R-NOCELLS-4. A kind declared with `ElementKind.dataOnly` still skips its lowerer and sets no
cells. An ordinary kind whose lowerer gives no forms keeps `AE5007 sets_no_cells`. An
ordinary element that sets a cell already in place keeps `AE5007 nothing_written`.

## Sites

Each case uses a separate site with one stored chunk, stone at [3,64,0] and air everywhere
else. The component registers `datum` with `dataOnly`. The design always includes
`datum base { value = 1 }`. The `guide` and `ordinary` kinds have the same members,
digest read and lowerer. Only `guide` declares that it sets no cells.

The solver for `track` saves the 32 bytes of `digestOf(source)` as its solved member
`answer`. The lowerer requires that file and compares every byte to the digest it reads
from `base`. A difference refuses the solution as stale. The follower `copy` reads
`track` by digest before setting stone at [x,64,0].

The `check` kind declares no cells and has no solved member. For `x = 0` it succeeds
with an empty list. For `x = -1` it refuses with `Invalid position.` For `x = 5` it
returns a solid at [5,64,0], violating its declaration. These cases have no follower.

## Cases

Each line of [cases.txt](cases.txt) gives the name, requirements, kind of `track`,
preparation, x, plan outcome, findings and writes, separated by vertical bars.

* `accepted` runs `ae solve --stale`, accepts the one offer for `track` and checks
  that the next run starts zero jobs. `changed` does the same, then changes only
  `base.value` to 2. `absent` starts with no answer. A dash skips solving.
* For a guide or ordinary kind, x belongs to the follower. For a check it belongs to
  `track`. The plan is `published` with no errors, `pending` with no plan directory
  or `blocked` with a published plan that has an error.
* Findings give the element, code and cause in order. Writes give the owner, position
  and block. A dash means none. Compare every finding and every cell in the plan.
