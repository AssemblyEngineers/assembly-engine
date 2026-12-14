# Tool gesture fixtures

The `toolGesturesFixtures` gate reads every JSONL row and computes its expected result without
loading an implementation. Each row has `id`, `requirements`, `input` and `expected`.
The index names every row once. Empty files, missing files, unknown files, missing cases,
unknown requirement citations and changed expected results fail the gate.

The six files are independent projections of one protocol, not executable extension code:

- `overlays.jsonl` projects `handles` and `overlay` from each handle-bearing reply or notification.
  An invalid worker state produces `tool_failure`, not a client input refusal. Decimal JSON tokens
  deliberately occur only in malformed-input cases. The overlay schema checks mark shapes;
  the oracle additionally checks column ordering and integer token spelling.
- `declarations.jsonl` supplies API declarations and expects their initial picks and ranges, or an
  exception. `legacy` means the existing constructors, with all new collections empty.
  Pick kinds project to code-point order; the picks and ranges retain declaration order.
- `picks.jsonl` and `ranges.jsonl` supply request parameters. The captured binding has `a` and `b`
  of kind `route`, and `c` of kind `other`. Session `1` is open. Pick `targets` accepts `route`,
  with min 1 and max 2 unless the input gives another count. Range `station` is declared.
  Before each request, the selection is `["a"]` and the range is `0` to `1`. Successful results
  include the new lists and a callback observation; ordinary refusals record `called` and
  `retained`, meaning the old handles, proposal, selections and numeric ranges remain unchanged.
  `pending`, `job`, `changed`, `default` and `handlesOnly` select the named refusal condition.
- `handles.jsonl` supplies a BOX or POSITIONS member named `shape` of `route item` in cell units.
  The source also has `height = 7` after `shape`; an absent shape leaves only height.
  An existing shape keeps its source position; a newly present shape is appended after height.
  Both preview and commit use that same member order.
  Operations supply thousandths. Axes default to xyz and snap to 1000.
  Each event projects the ordered handle `position` fields to `points`; the same declared name
  and sequential indexes identify them. Move events also hold the preview edit's exact `newText`
  as `text`; commit holds the same text and `ended`. The edit replaces the entire source block,
  under the existing workspace-print range and document-version rules. `callbacks` records
  component calls, always empty for kernel sessions. Registration cases give every kind's members.
- `lifecycle.jsonl` is a symbolic trace. Repeated unsent moves of one point coalesce until a pick
  or range barrier. Failure markers describe the preceding callback's result. No later queued
  callback runs after failure. Default input refusals are ordinary refusals, not worker failures.

The finite validation checklist is: (1) all mark variants, styles, integer units and malformed
marks; (2) input ordering, refusal precedence and unchanged state; (3) exact arithmetic and
spelling; (4) member-backed moves, printer text, BOX cardinality and absent members;
(5) callback and coalescing boundaries; (6) non-vacuous gate wiring and mutation controls.
The `cli` conformance run executes every indexed case against the implementation and refuses an empty inventory.
The valid overlay cases run their named operation through real worker sessions and isolated
component callbacks, including move previews. Malformed overlay states exercise the front's
worker-state checks.

## Cases

| Case | File | Requirements |
|---|---|---|
| `begin-line-guide` | overlays | `R-SERVE-111`, `R-SERVE-112`, `R-AUTHOR-45` |
| `scratch-outline-proposed` | overlays | `R-SERVE-111`, `R-SERVE-112` |
| `insert-column-warning` | overlays | `R-SERVE-111`, `R-SERVE-112` |
| `remove-empty-overlay` | overlays | `R-SERVE-111`, `R-AUTHOR-43` |
| `pick-overlay-order` | overlays | `R-SERVE-111`, `R-SERVE-112`, `R-AUTHOR-45` |
| `range-open-outline` | overlays | `R-SERVE-111`, `R-SERVE-112` |
| `preview-all-styles` | overlays | `R-SERVE-111`, `R-SERVE-112` |
| `one-point-line` | overlays | `R-SERVE-112`, `R-AUTHOR-45` |
| `two-point-outline` | overlays | `R-SERVE-112`, `R-AUTHOR-45` |
| `float-coordinate` | overlays | `R-SERVE-112` |
| `integral-float-coordinate` | overlays | `R-SERVE-112` |
| `reversed-column` | overlays | `R-SERVE-112`, `R-AUTHOR-45` |
| `unknown-style` | overlays | `R-SERVE-112` |
| `missing-overlay` | overlays | `R-SERVE-111` |
| `overlay-overflow` | overlays | `R-SERVE-112` |
| `legacy-defaults` | declarations | `R-AUTHOR-43`, `R-SERVE-113` |
| `initial-inputs` | declarations | `R-SERVE-113`, `R-SERVE-114`, `R-AUTHOR-44` |
| `unsorted-pick-kinds` | declarations | `R-SERVE-113`, `R-SERVE-114`, `R-AUTHOR-44` |
| `empty-pick-kinds` | declarations | `R-AUTHOR-44` |
| `repeated-pick-kind` | declarations | `R-AUTHOR-44` |
| `negative-pick-min` | declarations | `R-AUTHOR-44` |
| `pick-max-65` | declarations | `R-AUTHOR-44` |
| `reversed-pick-counts` | declarations | `R-AUTHOR-44` |
| `duplicate-pick-name` | declarations | `R-AUTHOR-44` |
| `duplicate-range-name` | declarations | `R-AUTHOR-44` |
| `pick-ordered-success` | picks | `R-SERVE-115`, `R-AUTHOR-47` |
| `pick-empty-success` | picks | `R-SERVE-115`, `R-SERVE-116` |
| `unknown-pick` | picks | `R-SERVE-116` |
| `pick-too-few` | picks | `R-SERVE-116` |
| `pick-too-many-before-duplicate` | picks | `R-SERVE-116` |
| `duplicate-before-missing` | picks | `R-SERVE-116` |
| `missing-before-kind` | picks | `R-SERVE-116` |
| `wrong-pick-kind` | picks | `R-SERVE-116` |
| `pick-invalid-before-session` | picks | `R-SERVE-119` |
| `pick-session-before-name` | picks | `R-SERVE-119` |
| `pick-name-before-stale` | picks | `R-SERVE-119` |
| `pick-stale` | picks | `R-SERVE-119` |
| `pick-default-refuses` | picks | `R-AUTHOR-46` |
| `pick-readiness-first` | picks | `R-SERVE-119` |
| `pick-job-before-params` | picks | `R-SERVE-119` |
| `handles-only-pick` | picks | `R-SERVE-123` |
| `range-fraction-decimal` | ranges | `R-SERVE-117`, `R-AUTHOR-47` |
| `range-equal-negative` | ranges | `R-SERVE-117`, `R-SERVE-118` |
| `range-integer-limits` | ranges | `R-SERVE-117` |
| `range-reduction-before-bound` | ranges | `R-SERVE-117` |
| `unknown-range-before-number` | ranges | `R-SERVE-118` |
| `range-invalid-from-first` | ranges | `R-SERVE-118` |
| `range-zero-denominator` | ranges | `R-SERVE-118` |
| `range-negative-zero` | ranges | `R-SERVE-118` |
| `range-leading-zero` | ranges | `R-SERVE-118` |
| `range-numerator-overflow` | ranges | `R-SERVE-118` |
| `range-denominator-overflow` | ranges | `R-SERVE-118` |
| `range-reversed-exactly` | ranges | `R-SERVE-118` |
| `range-reversed` | ranges | `R-SERVE-118` |
| `range-json-float` | ranges | `R-SERVE-119`, `R-LSP-48` |
| `range-json-integer` | ranges | `R-SERVE-119` |
| `range-stale` | ranges | `R-SERVE-119` |
| `range-default-refuses` | ranges | `R-AUTHOR-46` |
| `handles-only-range` | ranges | `R-SERVE-123` |
| `box-move-commit` | handles | `R-SERVE-121`, `R-SERVE-122`, `R-SERVE-123`, `R-AUTHOR-49` |
| `box-corner-clamp` | handles | `R-SERVE-122` |
| `positions-move-insert-remove` | handles | `R-SERVE-121`, `R-SERVE-122`, `R-SERVE-123`, `R-AUTHOR-49` |
| `off-cell-move-refused` | handles | `R-SERVE-122` |
| `handles-scratch-refused` | handles | `R-SERVE-124` |
| `absent-box-refused` | handles | `R-SERVE-124` |
| `coordinate-conversion-overflow` | handles | `R-SERVE-124` |
| `absent-positions-insert` | handles | `R-SERVE-124`, `R-AUTHOR-49` |
| `absent-positions-preview-commit` | handles | `R-SERVE-123`, `R-SERVE-124`, `R-AUTHOR-49` |
| `absent-positions-unchanged` | handles | `R-SERVE-124` |
| `register-both-shapes` | handles | `R-AUTHOR-48` |
| `register-missing-second-kind-member` | handles | `R-AUTHOR-48` |
| `register-wrong-member-type` | handles | `R-AUTHOR-48` |
| `pick-range-move-barriers` | lifecycle | `R-SERVE-120` |
| `pick-throw-stops-worker` | lifecycle | `R-SERVE-120`, `R-AUTHOR-47` |
| `range-bad-state-stops-worker` | lifecycle | `R-SERVE-120` |
| `pick-bad-proposal-stops-worker` | lifecycle | `R-SERVE-120` |
| `range-bad-overlay-stops-worker` | lifecycle | `R-SERVE-120` |
| `default-inputs-retain-session` | lifecycle | `R-AUTHOR-46` |
