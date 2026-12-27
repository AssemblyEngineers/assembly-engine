# Nearby peers and inherited settings

Proposed contract for one change to the solved file. ASS-431 adds a question about
place. ASS-563 records which setting supplied an omitted value. Each observation is
optional. The full solve comparison in ASS-590 checks whether an extension asked
enough questions.

## Nearby peers

R-PEERNEAR-1. `Problem.peersNear(Name kind, List<Box> boxes)` filters
[`peers(kind)`](../solver-peers/README.md) under R-PEER-1 through R-PEER-3.
The solver's component must register the kind. Include library elements, exclude
the target and return each match once in name order. The list is immutable. The
views expose design members and own digests, with the same restrictions on files,
kits and reads through references. Null arguments or entries throw
`NullPointerException`. An unregistered or foreign kind throws
`IllegalArgumentException`. Refused calls record nothing.

R-PEERNEAR-2. A kind can declare one place. It lists one or more distinct top-level
geometry members and nonnegative horizontal, up and down distances in blocks.
The author must bound every cell where the element can affect another, for every
legal design, setting and reference, including curves and rounding. The solver
supplies unexpanded boxes covering every place where it needs an answer. Overestimates
cost work. An unsafe bound can hide a dependency. When the author cannot prove a
bound, omit the declaration or leave that case unknown.

R-PEERNEAR-3. Take the union of the declared members' boxes from the bound design.
A `BOX` supplies itself. A `POSITIONS` list gives a cell for one point or the
smallest box around each consecutive pair. Reversed and repeated points count.
There is no implicit closing segment. An `INTEGERS` member declared as a point
must hold exactly three coordinates in X, Y, Z order. Never clip to site bounds
or infer a place from a solution, a lowerer or the world.

R-PEERNEAR-4. Expand the raw query boxes by the target's reach and the candidate
boxes by each candidate's own reach. Extend both ends of X and Z by the horizontal
distance, low Y by down and high Y by up. One shared cell on all three axes
suffices. An empty query matches no known place. A target of unknown place matches
every candidate. An unknown candidate matches every query, even an empty one.
A missing declaration, missing or unreadable geometry, an empty path, an unknown
reach or an overflowing expansion anywhere makes the whole place unknown. This
includes the target's declared geometry even when supplied boxes fit.

R-PEERNEAR-5. Each successful call records its raw boxes and answer, including
an empty answer. The optional `peersNear` field holds
`[component, [[kind, boxes, [[name, digest], ...]], ...]]`. The component identifies
the solver. Each box is a pair of XYZ corners. Sort boxes by minimum then maximum
position in Y, Z, X order. Remove equal boxes. Sort queries by kind then
lexicographically by box list, shorter prefixes first. Repeated queries have one row.
Sort names by code point. Use the 64 lowercase hexadecimal digits of each own digest.
The unrestricted answer still goes under `peers`.

R-PEERNEAR-6. A present query field must hold at least one query. Refuse invalid
component IDs, names, digests, row shapes, corners, coordinates, duplicate or
out-of-order queries, boxes or names, and extra entries as `AE3005 invalid`.
A valid saved answer that now names its own subject is stale.

R-PEERNEAR-7. Replay on every compile, including editor facts, with or without
a snapshot. Use the same rules for standalone jobs, stale batches, staged bindings
and the check against a proposed design. Rebuild the full candidate set, including
previously excluded elements. A different ordered answer, a component no longer
in use or a kind no longer registered gives `AE3005 stale`. An excluded peer that
stays excluded and a peer's solved bytes or kit alone leave this answer current.
Replay observed member defaults and inheritance separately.

R-PEERNEAR-8. Queries add no solve order or cycle. A solve cannot propose a new
element of a queried kind, even after an empty answer or outside the boxes
(R-SOLVEEDIT-9). Repeating an existing name and kind still adds nothing.
`digestWith` does not change an observed query. A proposed edit that changes an
answer observed on the original design fails before an offer. For a question
asked on proposed members see R-PEERNEAR-19. An accepted change to a peer's
own members can make other solves stale. Solving that peer alone leaves its
own digest intact.

R-PEERNEAR-9. Add each declared `INTEGER` distance in full to the constant
horizontal reach. Use its written value, registered default or inherited setting
in that order. A declared `INTEGERS` distance adds every entry in full. An empty
list adds zero. A missing list is unknown unless the author explicitly declares
that omission means zero for that optional list. Use checked signed 64-bit arithmetic
for all sums and coordinates. Missing, negative, unreadable or unresolved distances,
including an ambiguous setting, make the place unknown.

R-PEERNEAR-10. Replay derives both reaches anew from current declarations and values
against the original raw boxes. A changed default, a new place declaration or a
switch from member to constant reach can bring a peer in or send it out even with
identical own digests. A declaration change that preserves the answer leaves this
observation current.

R-PEERNEAR-11. A kind may list top-level `ELEMENT` or `ELEMENTS` references whose
possible values are all covered by its bound. Every other reference that names
anything makes the place unknown, including a defaulted reference or an `ELEMENT`
field in a record. A missing optional reference or an empty list names nothing.
A digest read alone says nothing about the bound. A declaration that lists a
reference as covered must account for every way that reference can move or
enlarge the place, including through another element. This classification
changes no read, digest or solve order.

R-PEERNEAR-12. Check declarations at registration. Reject unfamiliar or repeated
members, wrong types, an empty geometry list, negative constants, a name used as
both a point and a distance, or an omission rule outside the declared optional
distance lists. Keep the existing public constructors and add the queries as
default methods. A kind that declares no place remains valid. A retained binding
must preserve the full declaration, including references, point roles and list
rules. Reject malformed declarations on restore. A missing declaration in an older
binding means unknown.

## A neighbor's neighbors

R-PEERNEAR-13. A solver that uses a peer's shape must also ask every question
that shape depends on, from that peer's place. For a shape that depends on its
neighbors, use `Problem.peersNear(Element subject, Name kind)` with the actual
view returned by a peer query in this solve. The Engine uses the subject's full
declared geometry and reach, excludes the subject and includes the original target
when it matches. All returned views have the restrictions of R-PEERNEAR-1.
Apply the same null and kind checks. Reject arbitrary, named or previous-job
views with `IllegalArgumentException`. Use the same rule recursively for deeper
dependencies. If the solver cannot account for a dependency, it must ask broadly,
using `peers` for a site-wide rule.

R-PEERNEAR-14. Store these questions under `peerNeighborhoods` as
`[component, [[subject, kind, boxes, answer], ...]]`, ordered by subject then kind.
Use the same raw boxes and answer encoding as R-PEERNEAR-5. Use null for an
unknown subject and include every candidate except that subject. Repeated questions
have one row. Replay derives the subject's full boxes again. A changed box list,
missing subject or changed answer makes the solve stale. Each subject must be
reachable from a recorded direct peer view, following recorded answers in turn.
Reject unrooted rows and duplicate subject and kind pairs as invalid. A repeated
visit adds no solve edge. A query on behalf of a peer has the same proposal rule.

R-PEERNEAR-15. Count candidate comparisons separately for capture and replay.
Evaluate each distinct question once per solve or replay. Count one comparison
per candidate of the asked component and kind, excluding the subject. Count
unknowns and empty answers. Repeated boxes, segment pairs and equivalent calls
add no comparisons. A shared file checked for two targets counts both checks.
These counts stay outside the solved file and plan. Report started solves,
unchanged payloads and unchanged complete files alongside them.

## Distant peers and referenced values

R-PEERNEAR-16. `Problem.peerNames(Name kind)` gives the immutable names in
`peers(kind)` order and scope, including library names and excluding the target.
It grants no element view. Record `peerNames` as
`[component, [[kind, [name, ...]], ...]]`, including an empty answer. Replay
membership by component, kind and name. A change to a member, file or own
digest alone leaves this question current. A removed name, arrival, rename or
change of kind changes the answer. Count each candidate under R-PEERNEAR-15.

R-PEERNEAR-17. `Problem.peer(Name kind, Name name)` looks up one peer in the
same scope, regardless of distance. A solver can use a keeper's or writer's
name from its own history. Return the restricted view of R-PEERNEAR-1 or an
empty optional for absence, including the target or a name of another kind
or component. Record `peerByName` as
`[component, [[kind, name, digestOrNull], ...]]`. Replay the identity and
own digest, including absence. A different result makes the solve stale.
Count one lookup per distinct pair, including a miss. Never charge or record
the other candidates' digests.

Both questions use the null and kind checks of R-PEERNEAR-1, the canonical
order and deduplication of R-PEERNEAR-5 by kind then name, and R-PEERNEAR-6
through R-PEERNEAR-8 for validation, replay and proposal restrictions.
An empty answer still forbids adding the queried kind. Only a successful
lookup under R-PEERNEAR-17 supplies a peer view for further questions.

R-PEERNEAR-18. A place declaration describes possible coverage. It supplies
no values from a referenced element. When a peer's shape needs such values,
use the outgoing design projection of ASS-591, `solve-conditions` R-LINK-1,
R-LINK-2 and R-LINK-4. Ask for the actual returned peer's reference and the
members needed. This plain read carries no proposal guard. The incoming and
creation rules belong to ASS-591. If a history check needs the whole own
design digest of a type in the solver's component, read its name on the
peer and look up just that type under R-PEERNEAR-17. Its view gives no
solved data or digests through references. Use a broader question when
the required input is outside these reads.

R-PEERNEAR-19. For a solver copying a line or other members, use the proposed
view of ASS-591, `solve-conditions` R-VIEW-1 and R-VIEW-2. The first query
uses the edited target's raw boxes and reach. A neighborhood that includes
the target uses its edited own digest. Check both observations at offer and
acceptance and replay them on the accepted design. This use requires the
ASS-591 guard. Basic geometry can ship independently. An ordinary question
and `digestWith` keep their original meaning under R-PEERNEAR-8.

## Inherited settings

R-INHERIT-1. Record an omitted scalar lookup through `integerOrSetting`,
`numberOrSetting` or `choiceOrSetting` on the target, a direct named element or
any returned peer. This includes fields of records. A written value wins and
adds no row. Record the source even if the setting has no value or the solver
catches the absence of a binding. Use the element's own component and settings
group. A written setting wins over its registered default. A direct setting lookup
or a member default retains its existing evidence. The Engine replays geometric
bounds independently and never exposes an excluded candidate through this record.

R-INHERIT-2. The optional `inheritance` field is a list of
`[path, type, source, value]` rows. A path is `[element, member]` or
`[element, records, index, field]`. The zero-based index is a JSON integer
from 0 through 2147483647. Sort by element and member, then by numeric index
and field for record paths. Compare names in code point order. A shorter
path precedes its extensions. Record each observed slot once. The separate
`memberDefaults` paths in [jobs](../jobs/README.md) keep their existing format.
The source is `[component, group, setting]` or null for no binding. The type
is `INTEGER`, `NUMBER` or `CHOICE`. The value is the signed 64-bit integer,
the reduced pair for a number, the index of the supplied word in the member's
choice order, or null for no value. A null source requires a null value.
Reject bad paths, sources, types, values, ordering and duplicates as invalid.

R-INHERIT-3. Replay the lookup against the current declaration of the element
in its current scope. For a record field, check the exact index and field before
resolving the binding. A missing record, including an index now outside the list,
or a field written at that index makes the solve stale even if another record
still omits the field. Compare both the source and the typed answer. A redirect
between equal values, removal of a binding, changed choice index, newly available
value, lost declaration, written replacement or loss of scope makes the solve
stale. Existing settings and default checks still apply. A direct or peer read
of an omitted field and an own read use the same rules.

R-INHERIT-4. A scope consists of the target, its bound direct references and the
peer views in the recorded answers. A name alone adds no view. The writer checks
this scope for eligible omissions.
An eligible omission is an optional scalar with an inheritance declaration
and no written value, or such a field omitted in at least one existing record.
An absent or empty records list supplies no field.
If the scope has an eligible omission, write `inheritance: []` when no lookup
was made. Otherwise omit the field when there are no rows. A legacy file without
this field is stale once if its scope has such an omission. This conservative
check covers old reads of written settings, which left no evidence of the
binding. It excludes written members, unrelated elements and excluded peers.
Accepting a fresh solve records the evidence and the next stale run settles.
On a built site with no other changes, this refresh must leave the next plan with no
block writes. Check this against the previously accepted build and its snapshot.

## Compatibility

R-INHERIT-5. Keep the version 1 envelope and canonical context. Omit unused
fields. An old file without an eligible omission retains its existing freshness
checks. A solve that uses neither new question and has no inheritance evidence
keeps its bytes. A component using a new query requires an Engine that supports
it. An earlier Engine reports `AE3005 invalid` when planning with any new field,
including an empty inheritance list. The CLI can exit successfully and write a
blocked plan. Neither CLI solve command may replace that file. Never treat an
unknown field as a missing answer.

R-INHERIT-6. Include this notice in the release notes. After upgrading the Engine,
elements with old solved files and eligible inherited settings may need one more
solve, even on an unchanged built site. This includes Earthworks Grade, Landscape
and Terrain. Release notes must tell builders to upgrade the Engine first,
solve stale elements and accept the results before replacing components that
change inherited bindings. A legacy file cannot prove a binding that the new
component has already removed. If both changed together, explicitly solve the
affected elements and readers on the new registration before planning. To go
back, keep a backup, restore compatible components and remove the affected
newer solved files before solving with the earlier Engine. Deleting a file
loses its reviewed answer. This applies to served clients too. An older
`ae/job/start` uses its own admission rules (R-SOLVEADMIT-5). A solver that
ignores history can offer to replace the newer file with a matching
`previousFingerprint`. Never rely on the CLI refusal to protect a newer file
from a served job.

## What changes from the trial

Keep the ASS-431 member-reach trial's inclusive segment boxes, two-sided expansion,
checked arithmetic, unknown fallback, canonical raw queries, replay, proposal
rules and full search. Replace its blanket rule for digest reads with explicit
coverage. A reference supplying a line can move an element. A type supplying only
styles can be covered if every legal style fits. A meeting point can be fixed
while its approaches and type still change its footprint. Keep ambiguous
junctions broad in this step. Read needed type values through the reference.
Add integer triples, list distances, questions around a returned peer and
comparison counts.

ASS-604 can later consider a declared bound computed from referenced geometry
and type values. Recompute it on each replay with the same raw boxes and compare
the same ordered answers. A new declaration can therefore reuse the query
encoding. A shape that uses the referenced values still needs R-PEERNEAR-18.

The extension must prove the envelope for each geometry it uses. A list of radii
can contribute their sum only where that sum bounds every curve's departure from
the segments. Otherwise use a larger bound or keep the place unknown. The
overload gives a solver one way to reuse a shape calculation around a different
subject. A separate shape registry can wait. The solve-afresh test must catch
any missing question before a kind switches to narrow reads.

See [cases](cases.md) for the independent fixtures and their expected results.
