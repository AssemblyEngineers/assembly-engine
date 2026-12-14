# Solver peer area fixtures

Each case directory contains `cases.jsonl`: one case per line with its requirement numbers
from `R-PEERAREA-1` through `R-PEERAREA-5`. The fixture gate models declarations, path
construction and replay independently of the engine and authoring API.

Projection cases give the solver's target and kinds, the roles by `component:kind`, and bound
rows `[name,kind,component,values]`. Box values are `[min,max]`. `top` lists marked top-level
boxes; `records` gives marked fields by list member name. `saved` is the expected ordered array
of `[element,kind,member,box]` entries. `afterRoles` and `afterElements` replace their initial
values for replay. `reads` lists the methods the solver calls, defaulting to `otherAreas`.
Invalid contexts give only the saved entries and expected refusal. API cases give an operation
and the expected value or `invalid`.

## Cases

| Case | What it checks | Requirements |
|---|---|---|
| `api` | Optionality preserves the role, a non-box cannot be marked, and full paths keep the correct top-level name | `R-PEERAREA-1`, `R-PEERAREA-4` |
| `invalid-order` | Unsorted or duplicate saved paths are invalid even when their boxes are valid | `R-PEERAREA-3` |
| `invalid-paths` | Leading zero, negative and oversized indexes and a missing field are invalid | `R-PEERAREA-3` |
| `projection` | Marked boxes in multiple lists, sparse indexes, exclusions, stable ordering, a path-only call and calls to both methods, and replay | `R-PEERAREA-2`, `R-PEERAREA-3`, `R-PEERAREA-4`, `R-PEERAREA-5` |
