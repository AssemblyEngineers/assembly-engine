# Tool peers

A tool can put a point on a line at the line's height using the design that supplied its picks.
The authoring API level is `0.2.18`. Before release, Studio and the extensions that use tool
peers must pin that level.

## Requirements

R-TOOLPEER-1. The engine opens an existing edit with
`Tool.begin(Element, ToolView)` and a new edit with
`Tool.scratch(Name, Name, ToolView)`. The record's first component,
`ToolView.peers()`, is a non-null `Optional<ToolPeers>`. Each default calls the original
method once with the original arguments. A tool compiled against the earlier API can run unchanged.

R-TOOLPEER-2. The view comes from the same retained binding as picks under
[R-PICKED-3](../tool-picked-elements/README.md). A compile that did not bind leaves the last
bound design available. A session keeps its captured answers through commit or cancel, even
after a later compile binds changes to other files. A new session takes the current capture.
The existing checks for opening a session still apply. For example, a missing or lost
checkpoint cannot open a session. If the session can open but its capture lacks the facts for
a complete peer view, pass `Optional.empty()` and let the tool draw. A present view can give
an empty list. Never supply a partial view or substitute another compile.

R-TOOLPEER-3. `ToolPeers.peers(Name)` follows
[R-PEER-1 through R-PEER-3](../solver-peers/README.md) with the tool's component in place
of the solver's. It gives all elements of that component's registered kind, including those
from libraries, in code point order by name. The edited element is excluded. Scratch has
no target to exclude. Use the bound registration, including components resolved through
requirements. Absence from `site.uses` does not erase bound elements or grant access to
another component's kinds. An unknown, foreign or kernel kind throws
`IllegalArgumentException`, even if it has no elements. A null argument throws
`NullPointerException`.

R-TOOLPEER-4. Both queries return unmodifiable lists of the same restricted elements as
`Problem.peers`. They expose written members, defaults, inherited settings, names of
references and the element's own digest. They give no data files, kit defaults, referenced
digests, solution data, features or facets. A file member reports absent, and reads through
it fail as in R-PEER-2. The existing target and picked elements retain their own permissions.

R-TOOLPEER-5. `ToolPeers.peersNear(Name, List<Box>)` follows the solver's
[place and contact rules](../solver-peers-near/README.md) with the same scope as
`peers`. Null boxes, including entries, throw `NullPointerException`. Supply raw boxes.
Expand each by the edited element's reach and each candidate by its own reach. Return each
match once, including contact on one cell. Unknown places and expansion overflow are
conservative. An empty query matches only unknown candidates unless the subject is unknown,
in which case every candidate matches. For scratch, use the declared kind's reach directly.
If it cannot be determined without an element, treat the subject as unknown. Do not invent
a target or infer geometry from a pending edit.

R-TOOLPEER-6. Neither query records a solve input, changes a commit guard or gives surveys
another query. Repeated moves use the captured view without rebuilding it or rereading the
design. Measure the first read on 500 elements and the first read and repeated moves on the
60-line grid. Count view construction and design reads separately from query calls.

R-TOOLPEER-7. `ToolView.setting(Name, Name)` reads any group in the same binding
as the picks, independently of peer availability. It follows `Problem.setting`
for registration, typed reads and errors. A used registration wins. If none is
used, select the first locked registration in code point order by component ID
and treat its settings as absent. An unwritten setting is present in the optional
and its scalar `OrDefault` read requires a registered default. A written value
wins over the default and supplies the value inherited by an omitted member.
Return an empty optional if the capture cannot establish the declaration or value,
including a checkpoint without the settings array, with competing blocks for
one group or with a block owned by an unused component. An empty array establishes
that no blocks were written. The original `ToolView(Optional)` constructor
supplies no setting reader. Reads use the captured facts through commit, including
after a later compile. They add no solve input or commit guard.

## Cases

The rows in `cases.jsonl` use a synthetic component with a drawing tool for `stroke`
and `open`. It also registers `line` and `blank`. A separate component registers
`mark`. The site lists both components for normal edits. A separate capture checks
library membership when the host requires the drawing component and only the host is
listed in `site.uses`. Site files still need the component in their own uses. The
library's line is present in the binding. The worker still refuses to open a tool of
a component omitted from the site's uses.

The existing stroke is `draft`, with a complete place. A stroke has horizontal reach 2,
up 3 and down 1. The line `beam` runs from [0,7,0] to [10,7,0] with horizontal reach 1,
up 0 and down 2. The library line `arch` runs from [30,4,0] to [40,4,0] with the same
reach. The line `lost` has an empty path. The kind `open` has no declared place.
The line `beam` has a written width of 3, a default weight of 2 and an inherited rise of 5.
It names `arch`, a data file and a kit. The kind declares a digest read through that
reference and covers the reference in its place because it cannot affect the line.
The fixture also supplies a default kit. There are no elements of kind `blank`.

Each row starts from that binding unless it specifies a change. `begin` edits `draft`
and `scratch` opens a new stroke. A point in `boxes` denotes a single-cell box.
`names` lists the expected peers. A row with `boxes` asks `peersNear`, otherwise a
row with `kind` asks `peers`. A placement queries the lines at the pointer's X and Z
over the site's height. `placed` is the point in the returned state after the
tool finds the line at the pointer's X and Z and takes its Y. `changes` apply to a file
other than the one being edited. A successful compile supplies `next` to a new session,
while the open session keeps `placed`. A failed compile keeps the previous height
for a new session as well. When the view is absent the tool returns the pointer unchanged.

| Case | What it checks |
|---|---|
| `existing-height`, `scratch-height` | Drawing on a line, including a library line |
| `exclude-edit`, `scratch-sees-draft`, `bound-lines` | Membership, order and exclusion |
| `empty`, `unavailable`, `no-checkpoint`, `failed-compile`, `later-compile` | Availability and capture lifetime |
| `foreign`, `kernel`, `unknown`, `null-kind`, `null-boxes`, `null-entry` | Refused questions |
| `restricted` | Member reads, file and digest restrictions, immutable answers |
| `lower-contact`, `upper-contact`, `outside`, `repeat`, `empty-query`, `unknown-subject`, `unknown-reach`, `overflow` | Raw boxes, reach and unknown places |
| `old-binary` | Both callbacks on a tool compiled against `0.2.17` |
| `setting-written`, `setting-default`, `setting-missing-default`, `setting-other` | Written and inherited values, omitted scalars and another component's group |
| `setting-unknown-group`, `setting-unknown-member`, `setting-null-group`, `setting-null-member` | Invalid questions on a complete capture |
| `setting-without-peers`, `setting-later-compile` | Independent availability and retained values through commit |

The timing fixture opens scratch on 500 lines and reads the full kind once. A separate
scratch session searches the grid of five rows by six columns. At
each center [48 + 48c,65,48 + 48r], one line extends 28 cells in each X direction and
one extends 28 cells in each Z direction. The 60 lines have no meeting elements.
After opening, remove the file of lines and move the pointer to the first crossing,
then to every crossing in ten passes. The 301 questions must still produce the right
height and exactly 60 distinct element views. Report the first query and the total of
the remaining queries separately, with no machine-dependent pass threshold.
