# Rules on the finished plan

R-FINISHED-1. Register a finished rule with
`registry.finishedRule(new FinishedRuleDeclaration(kind, name, height, rule))`.
The kind and name are `Name` values, and the code is a `Rule` or a `PositionedRule`.
The kind must already be registered by this component. An ordinary and a finished
rule cannot share a name on one kind. Apply the same duplicate and unknown-kind
refusals as for `Registry.rule`. Null arguments fail as for `RuleDeclaration`.
The height is an integer from 1 through 64 inclusive. Reject all others with
`IllegalArgumentException` at construction. Ordinary rules still use 1 to 16
face steps.

R-FINISHED-2. Run each rule once, on the final composition, in element and
rule name order alongside ordinary rules. Use the same element members, settings,
digests, data and refusal behavior. Skip held elements and elements that set no
cell. Include cells already in place. Use the cells the element sets, including
an overlap, as the starting positions. Neither an enclosing box nor another
element's cells enlarge the view.

R-FINISHED-3. A finished rule may read a cell if some starting cell has the
same X and Z and the difference in Y is in the closed interval from zero to
the declared height. Compute the difference without wrapping. The view gives
the composed block, including a clear, or the block in the snapshot where
there is no write. Reading outside the permitted columns throws
`IllegalArgumentException` as for an ordinary rule outside its margin.
An uncaught exception fails the compile without a plan.

An unknown cell in the permitted columns must not prove a clear space. Keep the
ordinary view's air fallback for the call, but if any such read occurred,
give one `AE4361 unknown_content` finding for that rule and element with the
unknown positions, even if the rule returned no problems. This applies only
to cells actually read. Do not infer unknown content from an unasked cell.

R-FINISHED-4. Each problem gives `AE4361 failed` at the element, with the
same component and rule prefix, text limits, position ordering, distinctness
and count beyond 16 as `AE4360`. A plain rule supplies no positions.
The two causes of `AE4361` block the plan, retain the element's cells, cannot
be downgraded and refuse no solve under R-SOLVEADMIT-7. Include them in the
full refusal if another finding refuses the solve. Neither form of solve
gets a new dependency or order. Ordinary `AE4360` still refuses under
R-SOLVEADMIT-4. A failed required setting read remains a lowerer refusal.
Checking or applying a published plan never runs either rule.

R-FINISHED-5. Keep the plan format and identity. `rule_margin` describes face
steps, so it still comes only from ordinary rules and conditions, even those
unused by the site. A finished rule's vertical height contributes no face
steps. On sites without such a rule, require byte identity of every file and
equal plan IDs with the same inputs and Engine build label, including a site
with ordinary rules. The build label belongs to `info`, outside the plan ID.
When comparing two installed binaries, report that label separately. Keep
the same component bytes, including the original compiled rules.

## Cases

Use the rows of [columns.jsonl](columns.jsonl). All positions are X, Y, Z.
For the first six rows, a strip sets stone at X 0 through 3, Y 65, Z 0.
Its fitted clearance is three cells. The snapshot has stone at Y 66 over
those four cells, with air above. A cut clears the named inclusive X interval
at Y 66. Use separate elements for the two cuts. A cut with a missing or
stale solved file sets nothing until it is solved. A solved strip and its
cuts have no digest edges to one another. Give the rule one positioned
problem per occupied column, naming the lowest occupied cell. Compare the
actual cells, blocking verdict and job starts. Where both are missing,
solve the strip first by name, then the cut. Also use a stale run with the
strip already solved. A repeated run after accepting the required answers
starts nothing.

For `edited`, start from the accepted complete split, then shorten the
second interval, leaving the strip and snapshot fixed. Solve only the
changed cut. For `obstruction`, a separate element sets a solid cell above
the cuts. For `height`, use an air column with one obstruction and a
height of 64. Repeat at offsets 16, 17, 64 and 65. For `post`, retain
the former post in the snapshot at [16,67,30]. Move the strip at Y 65
from Z 24 to Z 27 and include that column in its new footprint. The post
depends on the strip. Solve the strip first, then the post. A composed
clear at the old post and a new post outside the columns pass. Leaving the
old post standing blocks. No solver reads a rule's finding.

For the bounds controls, set cells at [0,65,0] and [2,70,0]. With height
64, allow reads at [0,65,0], [0,129,0] and [2,134,0]. Reject [1,66,0],
[0,64,0], [0,130,0] and [2,69,0]. Repeat with a starting cell at the
largest integer Y and a read at the smallest integer Y. A cell in a
missing layer is unknown, a known air cell passes. Repeat with 17 occupied
positions in one problem, reversed and with duplicates, to check the cap.
Exercise a no-cell element, a held element, a cell already in place and
ordinary and finished rules together. A single ordinary failure still
refuses both solve paths, including when a finished rule fails beside it.

## Cost

Measure an offline plan for a straight strip 4,096 cells long and seven
wide. Use a captured air column through 64 cells above every starting cell.
Compare the same layout with no finished rule, with a rule reading 16
cells above each starting cell and with one reading all 64. Keep the
snapshot, registry, solver results, JVM, heap and machine fixed. Record
the number of starting cells, actual reads, elapsed time and peak memory
for each run, including the cold run and repeated runs. Verify the same
ordered cells, findings and ID, and distinguish the changed registration
from the same-binary identity control. A lookup needs only the queried
column, never a cube of neighboring cells.

The offline driver in `engine/tools/FinishedStrip.java` measures cell planning,
ordering and serialization from one fixed lowered input. Compile it against the
packaged modules and the Engine and sync protocol test classes. Use a separate
JVM for each height and run the same plan four times, recording peak resident
memory for the entire process. Compare the printed plan IDs and file hashes.
