# Written ends (ASS-617)

## Question

R-END-1. Add both default methods to `Problem` and `ProposedView`.

```java
List<Element> peersAtEnds(Name member)
List<Element> peersAtEnds(Element subject, Name member)
```

The first starts at the target in that view. The second starts at an actual peer
returned in that view, including by this question. Use the subject's own kind,
registered by the solver's component, and the same named top-level `POSITIONS`
member on both sides. No place declaration is required. Return the immutable
restricted peer views of R-PEERNEAR-1 in code point name order, including library
peers. Exclude both subject and solver target, even when the latter is available
as a peer through a neighborhood.

Null arguments throw `NullPointerException`. Reject unknown or wrong-type members,
foreign kinds, the target as an explicit subject, named or invented views, views
from another job or another original or proposed view with `IllegalArgumentException`.
Refusals record nothing. Unsupported hosts throw `UnsupportedOperationException`
after null checks. Keep existing signatures and behavior.

R-END-2. Take the first and last written positions of each list. A singleton
supplies one position. Omitted and empty lists supply none. A valid omission
never supplies a default. Include a candidate once if any of its ends equals
either subject end in X, Y and Z. Use the bound design, including explicit
edits, without expansion, clipping, interpolation or reference traversal.
Unreadable design inputs fail binding as usual. A solver needing effects of
interior contacts, widths, references or unknown places must still ask the
appropriate spatial or broader questions. The Engine selects no continuation.

## Evidence

R-END-3. Save `peerEnds` only when asked, in the ordinary context or inside
the existing proposed observation for that view.

```text
[component, [[subject, kind, member, origins, [[name, ownDigest], ...]], ...]]
```

Use the actual target name for the direct question, with null origins.
Otherwise save a nonempty list of every distinct parent query that supplied
a subject view actually used. Use the existing R-LINK-4 origin encoding,
extended with `["peerEnds", component, kind, [subject, member]]` for views
from this question. The subject in that origin is the parent question's
starting element. Use this origin for downstream reads too. A name returned
by another query grants no substitute authority. Keep every origin even
when the answers coincide. A repeated question adds no row or comparison.

Order rows by subject, kind, member and answers by name, using code point
order. Use existing origin ordering, comparing the new pair by subject then
member. Use R-PEERNEAR-5 own digests and record empty answers. A present
part requires at least one row. Reject malformed or repeated entries,
extra fields, wrong order, mismatched components, dangling origins, parents
whose recorded answer lacks the subject, and unrooted cycles as `AE3005 invalid`.
Require each peer subject to be reachable from a direct query in its own
view. A rooted revisit is valid. Check each parent against its own answer
before relying on a child, visiting each question once per pass.

R-END-4. Replay under R-PEERNEAR-7 on every binding, including accepted
designs, standalone jobs, stale batches, staged edits and editor facts,
with or without snapshots. Recompute both ends from the current members
and scan all eligible candidates, including previous misses. Missing
subjects, changed kind or member type, lost authority, or a changed ordered
answer give `AE3005 stale`, including a formerly valid record that now names
the target among its peers. A matching peer's width, direction or type
change can change its own digest even with identical ends. A continuing
miss, a peer's solution or kit alone leaves this answer current. Replay
other observations separately. Add no solve edge.

R-END-5. Apply R-PEERNEAR-8 and R-VIEW-1 through R-VIEW-2. Even an empty
query forbids adding that kind. Check ordinary answers before and after
edits. Bind proposed answers to the exact edit, check at offer and acceptance
and replay on the accepted design. Keep both observations even when identical.
A conflicting original answer refuses the offer. A follower moving itself
never appears in the answer from a returned peer. `digestWith` changes
nothing here. Ordinary reads alone need no guard. A proposed view guards the
whole review under R-SOLVECHECK-2 through R-SOLVECHECK-4, including empty
answers. Bind the complete evidence, origins and edits. Refuse missing,
changed or unverifiable evidence before writing.

R-END-6. Keep existing binaries, unused file bytes and spatial questions
unchanged. Apply R-SOLVECHECK-4 to unsupported parts and downgrade. Back up
affected files, restore compatible copies or remove and solve again. Refuse
older served replacements over unreadable evidence. Identify affected files
and guarded client requirements in release notes.

Count capture and replay separately under R-PEERNEAR-15. For each distinct
question in each view and pass count every candidate of the kind except
target and subject, including omissions and misses. Repeated calls, origins,
end pairs and projections add no comparisons. Report actual starts, unchanged
answers, payloads and complete files, and settled results separately.

## Fixtures

Use a synthetic `trace` with optional `line` and `other` position lists,
integer `width`, and an element reference `type`. Unless given, width is 7. Use zero spatial
reach and declare only `line` for spatial tests. Let P be (0,65,0), Q be
(20,65,0), R be (40,65,0), W be (-20,65,0), N be (0,65,-20) and S be
(0,65,20). Ask on `line` from target `wide` [P,Q] of width 13.

| Peer | Written line | Expected |
| --- | --- | --- |
| Library `alpha` | W,P | Match at P |
| Site `beta` | P,W | Match at P |
| `cross` | N,P,S | Spatial only |
| `high` | (0,66,0),(-20,66,0) | Neither |
| `turn` | P,N | Match at P |
| `east` | R,Q | Match at Q |

Expect `alpha,beta,east,turn` with their own digests, regardless of insertion
order. The spatial answer adds `cross`. Repeat with nonzero reach and unknown
place. Only spatial membership can grow. Add a same-name kind in another
component and a different kind at P. Neither enters the answer.

Independently scan the full design for each end. For the fixture's flat
continuations compare the inward terminal vectors at equal XYZ. Require
zero horizontal cross product and negative dot product. Choose the widest
strictly narrower opposing continuation, then the first name on ties.
Compare both the solver and independent checker with this scan, including
fresh solves. Expect `alpha` at P and `east` at Q. Raise `beta` to 9
and expect `beta` at P. Move its other end to S and expect `alpha`.
Change only the type reference of `alpha` and expect a changed digest even
when selection stays fixed. Repeat with a kind change, rename and removal.
Each changed answer goes stale. A width change on `high` alone stays current.

In a separate design use `wide` [P,Q] and candidates `a` [P], `b` [Q,P],
`c` [P,P], `d` [], `e` omitted and `f` [N,S]. Expect `a,b,c` once
each, six comparisons. Keep `e` omitted and replace the target's line
with [P], [], then omission. Expect `a,b,c`, then two
empty answers. Ask on `other` with all lists absent. Reverse call order
and repeat each call. Require identical bytes with `line` before `other`.
Try nulls, an unknown name, `width`, a named element and a prior job's
peer. Check the specified exceptions and unchanged evidence.

### Far ends and edits

Use follower `f` [N,S], crossing peer `b` [P,Q] and distant `c` [R].
Ask spatially from `f` and use the actual `b` view to ask at ends.
Expect `b` spatially and an empty end answer. Change `c` to [Q,R].
The spatial answer stays fixed and the end answer becomes `c`. Accept
and remove `c`, then repeat with a new [W,P] peer. Check staleness in
each direction. Give `c` a `type` reference to a data element with an integer `grade`.
Use `c` for a further question and an outgoing projection of `grade`. Check the exact `peerEnds` origin in both. Obtain
`b` through two different spatial box lists and use both views. Save
both parents with one end row. Delete one parent query row while retaining
its origin, substitute an origin naming a query missing `b`, or forge an
unrooted cycle. Refuse each malformed file.
With intact evidence change only one parent's membership and expect stale.

Move `f` to [P,S] with `c` at [Q,R]. Ask from `b` in each view through
its own spatial answer. Both give only `c`, even though the proposed
target now shares P. Check offer, preview, acceptance and replay. A direct
proposed question gives `b`, while the original direct question gives
none. Asking both refuses the move. Using only the proposed question
permits it. Swap views, alter the edit, remove a guard or move `c` away
after preview. Require refusal and intact files. Repeat with no `c`
and an empty answer, and try adding a distant trace. The addition fails.

### The 36 crossings

Use the ASS-468 flat grid with no junctions. For i from 1 through 6 take
t = 14, 34, 54, 74, 94, 114 respectively. Write `township_x_i` from
(11,65,t) to (123,65,t) and `township_z_i` from (t,65,11) to (t,65,123).
Use `std_street` width 13 for i = 3 and 6 and `std_lane` width 7 otherwise.
Move only `township_z_2` from X 34 to 38. Keep the same site, flat capture,
types, history and previous footprints across runs.

Compare broad peers, the spatial control with pooled end cells, and spatial
reads with one exact question on each returned crossing or parallel peer
whose taper needs checking. Keep other route, ownership and type reads.
Independently scan every pair for shared ends and every perpendicular
pair for crossings. Expect 36 crossings and no shared ends before and
after. The old pooled question can include X 34 from X 11 at distance 23
with combined reach 24. It cannot establish an exact contact.

For a single current-line spatial query per target with horizontal reach
width + 2, expect 6,7,8,7,7,7 peers per axis in each design. This gives
132 spatial comparisons and 84 empty peer end answers with 840 comparisons
in a complete pass. The moved road changes the six X answers and the
`township_z_3` answer. Together with the moved target these give eight
starts for this isolated fixture. The pooled control also changes the answers for `township_z_4` and
`township_z_6`.
Check each control against its own full scan.

For the actual extension record the comparison counts and names started
in each stale run, including unchanged answers and the first settled rerun.
Compare geometry, taper choices, ownership and final cells against broad
and fresh solves. The broad control starts all twelve. The prior spatial
trial started eleven. Account separately for history and other reads in
the actual run. Require zero further starts once settled.
