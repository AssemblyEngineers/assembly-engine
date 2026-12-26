# Fixtures of the elements that name a solver's target

A solver can read the elements that its target names. It cannot tell which elements name the target,
though some of them build with it. An earthwork that fits a tunnel shapes the ground around it, and
a guard that the tunnel's solve proposes has to let that earthwork in. `Problem.namedBy(member)`
gives the names of the elements that name the target in a member of that name.

Each case directory contains `cases.jsonl`: one case per line with its requirement numbers from
`R-NAMEDBY-1` through `R-NAMEDBY-6`.

## Requirements

**R-NAMEDBY-1.** The answer holds the name of every element of the design as it is being solved,
except the target, that has a member of the asked name whose value names the target. The member names
elements itself, one or a list of them. A name that stands in a record of a member does not count,
and neither does text that happens to be the target's name. A default that the member takes counts
as a written value does. The kinds may be of any component, and an element that a library gives to
the design counts. Kernel blocks such as `protection` and `cells` do not. The names are in code point
order, each once, and the list is unmodifiable. A member name that no element has gives an empty
list, and null is a `NullPointerException`.

**R-NAMEDBY-2.** The answer is names and no more. It gives no value of the elements, their kinds or
their solutions, and `Problem.named` still answers for names in the target's own members only.

**R-NAMEDBY-3.** The query is part of the solve's inputs. The context records it as `namedBy`, an
array of `[member, [name, ...]]` in code point order by member and then by name, with each asked
member once. A member that no element names the target in is recorded with an empty array. A solve
that never asks has no `namedBy`, and its bytes are what they were without this query.

**R-NAMEDBY-4.** Replay answers each recorded member again from the design. The solve is stale, with
`AE3005` `stale`, when the names differ: an element came to name the target in that member, stopped,
was added, removed or renamed. Any other change of those elements makes nothing stale, and neither
does their place in the design files. A context whose members or names are repeated or out of order is
`invalid`, and so is one with an empty `namedBy`. An element that takes the name of one that named it may hold its own name in the record,
which no answer does. That solve is stale and not invalid.

**R-NAMEDBY-5.** The query makes no element wait for another. It is no reference: it takes no part in
the order of `ae solve --stale` and closes no cycle. An element in the answer is sure to be solved
after the target only where its kind reads the target's digest through a member, as without the
query.
`ae/job/start`, `ae solve <element>` and `ae solve --stale` give the same answer for the same design,
and a compile replays it with or without a snapshot.

A solve cannot ask for a member and also propose a new element that names the target in it. The
solve was not told of that element, and the edit is refused (`R-SOLVEEDIT-9`).

**R-NAMEDBY-6.** A tool session, a survey, a lowerer, a rule and a report contributor do not have this
query.

## Cases

| Case | What it checks | Requirements |
|---|---|---|
| `answers` | None, one and several elements in order, a list and a single name, a default, a name in a record, text equal to the name, another member, another component's kind, an element of a library, a `protection` that allows the target, and null | `R-NAMEDBY-1`, `R-NAMEDBY-2` |
| `recorded` | Order of members and names, a member asked twice, an empty answer and a solve that never asks | `R-NAMEDBY-3` |
| `replay` | An element that names the target added, removed, renamed, changed to name it in another member, changed in another value and moved to another file | `R-NAMEDBY-4` |
| `invalid` | Contexts with members or names out of order or repeated, an item too many and one too few | `R-NAMEDBY-3`, `R-NAMEDBY-4` |

The lifecycle tests run `ae` on a site with a target that asks and an element that names it: one
`ae solve --stale` solves both, the target first since the other reads its digest, a second one
offers nothing, and an element that comes to name the target makes the target stale (`R-NAMEDBY-4`,
`R-NAMEDBY-5`).
