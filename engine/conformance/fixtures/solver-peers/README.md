# Solver peer fixtures

Two elements of one kind can shape each other where they meet, as two conduits do whose bores join.
If each named the other, the two would be a cycle. `Problem.peers(kind)` gives a solver the elements
of a kind as the design has them, without a name and without their solutions, so each can work out
the meeting place from what both were asked to be.

Each case directory contains `cases.jsonl`: one case per line with its requirement numbers from
`R-PEER-1` through `R-PEER-8`.

## Requirements

**R-PEER-1.** The answer holds every element of the asked kind in the design as it is being solved,
except the target, in code point order by name. An element that a library gives to the design is in
it. The kind is one that the component of the solver registers, whether or not the solver solves it.
Another component's kind, a kernel block type and a name that nothing registers are an
`IllegalArgumentException`, and null is a `NullPointerException`. The list is unmodifiable.

**R-PEER-2.** An element of the answer reads as `Problem.named` gives one, with its written values,
its defaults and its inherited settings, except for its files and what they decide:

- `has` is false for a data file member, whether the member is optional or not, and `dataFile`,
  `dataFileDigest` and `kit` throw the `IllegalStateException` of a member that the design left out.
- `dataFileOrDefault` and `kitOrDefault` throw that exception too, and never give the default file,
  since the design may name another one.
- `digestOf` throws it for every member, since that digest covers the files of the element it names.
- `digest()` is the element's own, which covers no data file (`R-DIGEST-7`).

So nothing that a peer's solver wrote can reach the solve of the target.

**R-PEER-3.** An element member of a peer gives its name and no more. The solver looks the name up in
the answer for that kind, when its component registers it. `Problem.named` still answers for names in
the target's own members only.

**R-PEER-4.** The query is part of the solve's inputs. The context records it as `peers`, an array of
`[kind, [[name, digest], ...]]` in code point order by kind and then by name, with each asked kind
once. `digest` is the peer's own digest as 64 lowercase hexadecimal digits. A kind without peers is
recorded with an empty array. A solve that never asks has no `peers`, and its bytes are what they were
without this query.

**R-PEER-5.** Replay answers each recorded kind again from the design. The solve is stale when a peer
was added, removed, renamed or given another kind, or when its own digest differs. Stale is `AE3005`
`stale`, as for any other changed input. A peer's solved file, its kit and their paths make nothing
stale, and neither does its place in the design files. The kind of a record that the component no
longer registers makes the solve stale.

**R-PEER-6.** The query makes no element wait for another. It is no reference: it takes no part in the
order of `ae solve --stale`, it closes no cycle, and an element that cannot be solved refuses none of
its peers. Since a peer's solution cannot be read, the answers are the same whichever is solved first.
A design edit that a solution proposes for its own element changes that element's digest, so its peers
are stale once it is accepted.

**R-PEER-7.** `ae/job/start`, `ae solve <element>` and `ae solve --stale` give the same answer for the
same design, and a compile replays it with or without a snapshot. A digest that `Problem.digestWith`
answers is of the target alone and does not change this query.

**R-PEER-8.** A tool session, a survey, a lowerer, a rule and a report contributor do not have this
query. A lowerer reads what the solve wrote down.

## Cases

| Case | What it checks | Requirements |
|---|---|---|
| `answers` | None, one and several peers in order, the target left out, a kind the solver doesn't solve, a data-only kind, an element of a library, another component's kind, a kernel block type, an unknown name and null | `R-PEER-1` |
| `members` | Written, defaulted and inherited values, an element member's name, and each read of a data file, a kit or a digest | `R-PEER-2`, `R-PEER-3` |
| `recorded` | Order of kinds and names, a kind asked twice, an empty answer and a solve that never asks | `R-PEER-4` |
| `replay` | A peer added, removed, renamed, changed in a value, changed in layout only, moved to another design file, and given another solved file or kit | `R-PEER-5` |
| `invalid` | Contexts with kinds or names out of order or repeated, a digest of another shape, and the target among its own peers | `R-PEER-4` |

The lifecycle tests run `ae` on a site with two elements that ask for each other's kind: both solve in
one `ae solve --stale`, solving them one by one in either order gives the same bytes, a changed member
of one makes both stale, and solving one again without a change leaves the other current
(`R-PEER-6`, `R-PEER-7`).
