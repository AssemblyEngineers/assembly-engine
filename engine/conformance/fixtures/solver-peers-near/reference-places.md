# Places computed from referenced designs

ASS-604 proposes an opt-in way to supply a place for the existing
[nearby questions](README.md). The [cases](reference-places-cases.md) give
the expected answers and the checks required before a component narrows a query.

## Registration and inputs

R-REFPLACE-1. Add a default `Registry.elementKindWithReferencePlace(ElementKind,
ReferencePlace)` operation. Its fallback checks the arguments and registers
the kind alone, so its place is unknown. Keep both `elementKind` signatures,
`PeerPlace`, the `Problem` API and their existing behavior. A kind gets one
registration. The new declaration gives a finite tree of typed design paths,
an implementation identity and a component calculation. Validate the tree
after registration, including forward declarations. Reject duplicate or
incompatible paths, wrong types, inaccessible kinds and conflicting registrations
under R-PEERNEAR-12. Reject the load as a unit.

R-REFPLACE-2. Start at the element. Each path names members or record fields
and, at each reference, the expected component and kind. Follow only declared
steps, in R-LINK-1 scope. Expand every list entry in order, including repeated
names. Stop at the declared depth, even through a cycle. Bind every step afresh
from the current design, including libraries, implicit references, registered
defaults, inherited settings and their sources. Preserve written values,
omissions and empty lists distinctly. Include all input paths that can affect
coverage, including a referenced kind's own type and geometry. Check every
reachable reference, including record and default references. An unaccounted
reference that names anything, an unresolved name, a wrong kind or an ambiguous
value makes the whole place unknown. An optional omission or empty list is
usable only when the declaration covers that case.

R-REFPLACE-3. Supply only an immutable projection of those bound inputs.
The calculation is deterministic and pure. It has no solve, peer query,
history, world, mutable state, external input or tools. It returns unknown
or a nonempty finite union of inclusive XYZ boxes covering every possible
effect, plus nonnegative horizontal, up and down reach for raw questions.
The component must prove coverage for every supported input, including
rounding and the full extent of shared contacts. Use checked signed 64-bit
arithmetic throughout, including intermediate sums and expansions. Missing
facts, unsupported shapes, an unproved bound, overflow, malformed output
or calculation failure give unknown, never a partial result. A reference
that can move a line through a solution stays unknown until the checked
design supplies the actual geometry and bounds all remaining effects.

Retain the declaration and implementation identity with the binding. Validate
the declaration on restore. Use only the matching registered calculation.
When unavailable, use unknown, including in editor facts. Never substitute
saved boxes, an earlier result or an anchor. An older binding without this
declaration keeps its original rules.

## Questions and evidence

R-REFPLACE-4. Keep R-PEERNEAR-1 through 4 and 13. For a direct question the
solver still supplies raw boxes covering everywhere it needs an answer.
Expand those boxes by the subject's reach. The computed place must itself
be valid even for a direct subject. For a returned peer as subject, use its
whole computed box union automatically. Computed boxes already include all
reach. Use them as-is for candidates and automatic subjects. Apply ordinary
expansion to ordinary places. Never replace direct boxes with the subject's
computed union. Unknown on either side includes every eligible candidate,
even for an empty query. Keep the same exclusions, order and own digests.

R-REFPLACE-5. Keep the R-PEERNEAR-5 and 14 rows unchanged. Store a computed
neighborhood subject's canonical final boxes in the subject box slot, or
null for unknown. Add an optional `referencePlaces` field after `protections`
in the version 1 context, in canonical key order. Its value is
`[1, [[kind, boxes], ...], [[subject, kind], ...]]`. List the keys of exactly
those direct and neighborhood questions whose subject or any eligible
candidate has the new declaration, including unknowns, exclusions by
distance and empty answers. Use the parent rows' ordering and deduplication.
Omit the field when both lists are empty. No other solve changes bytes.
Reject malformed, empty, duplicate, unordered or orphaned evidence and
unsupported versions as `AE3005 invalid` before using the payload.

R-REFPLACE-6. Rebuild the entire search from each current binding. Compare
the recorded keys, ordered answers and automatic subject boxes, including
unknown and empty results. A different result gives `AE3005 stale`. A change
in which questions need the field also requires one refresh, including a
legacy solve newly using the declaration. Within that scope a changed type,
default, implementation or excluded element that preserves the observations
leaves the question current. A place gives no access to referenced values
and adds no solve edge. Keep R-PEERNEAR-18 and R-LINK-1, 2 and 4 for actual
shape inputs. Replay those reads separately, starting with their parent views.
Spatial freshness alone says nothing about other evidence, including the
base context's settings groups, member defaults and inheritance.

Apply R-PEERNEAR-7, 8 and 15 to every capture and replay. Count each eligible
candidate once per distinct question, including unknowns and misses. Keep
counts outside saved results. For [guards and proposed views](../solve-conditions/README.md)
use R-SOLVECHECK-1 through 3 and R-VIEW-1 and 2. Rebind all paths at each
stage, including references back to the edited target. Refuse a changed
original answer, a changed edit or an unverifiable check before offering
or accepting the set. A proposed view requires the existing guard.
Replay its accepted answers
on the resulting design. Preserve the ban on creating a queried kind.

Keep separate graphs for original and proposed questions. Put the original
`referencePlaces` beside the original answers and the proposed one inside
`proposed` beside its answers, in canonical key order. Apply R-REFPLACE-5
independently in each graph, including omission, parent validation and
deduplication. Identical keys in both graphs count twice. A parent, peer
view or link origin in one graph grants no authority in the other.
`ProposedView.peersNear(kind)` asks around the edited target's full place.
Use the R-PEERNEAR-14 row and marker key `[target, kind]` in the proposed
graph, with the target as a root. Use the final computed boxes or null
for unknown. This question excludes the target. A proposed raw question
still uses R-PEERNEAR-5 and the edited target's reach.

R-REFPLACE-7. An earlier Engine must refuse either occurrence as `AE3005 invalid`
before trusting any answer. Planning blocks and both CLI solve commands
refuse replacement. Follow R-INHERIT-6 for backup, component compatibility,
removal of affected files and the separate served-job risk. Upgrade the
Engine before enabling the component. This proposal authorizes no release.

## Separate question for exact ends

For discussion only, add an opt-in question on a declared written
`POSITIONS` member. Ask at both ends of the target or an actual returned
peer. Compare first and last written XYZ positions exactly on both sides.
No expansion, interpolation or interior points. Keep normal `peersNear`
reach for meetings, ownership, openings and shared approaches. A tighter
place cannot turn a spatial question into an endpoint test.

Record each end and its complete ordered names and own digests, including
empty answers. Recheck both ends, arrivals, departures and changes of width,
direction or type. Use R-PEERNEAR-18 for referenced type values. Exclude the
subject, and allow a follower's proposed view to exclude the target even
when asking around a returned peer. Bind that choice to replay and the edit
guard. Keep this question and its evidence out of the first implementation.
