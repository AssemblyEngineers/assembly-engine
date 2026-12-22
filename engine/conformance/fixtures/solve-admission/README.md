# Solve admission fixtures

Each line of `cases.txt` starts with five pipe-separated fields: case name, requirement ids,
solve target, captured extensions, and expected result. In the last field `start` means
admission; otherwise the field lists the original blocking findings in output order as
`code:cause:element` entries separated by commas.
The `target-declared` case also has two fields for its `ae plan` run: `needs_solve` for the
refusal of a plan that waits for a solve, which publishes no plan (`R-PENDSOLVE-9`), then
the ordered planning findings, in the same notation.

`refusals.txt` pins the mixed cases independently as four pipe-separated fields: case
name, number of worker starts, job directory state and the complete canonical JSON
terminal event. The gate verifies the ordered findings, messages, places and null result.
The CLI run also verifies the worker start count and job directory state.

The extensions field is a semicolon-separated list of `name:state:inputs` entries. An input
prefixed with `+` is declared as a lowering digest read; an input without `+` is named by
an element member but has no lowering read. Inputs are separated by commas; `-` means none.
A `+` edge to a name with no declaration gives a lowering `unknown_read`.
An input prefixed with `~` is a local name spelled as that element (`R-NAMES-11`). It names no
element, so it makes no dependency and gives a solver no access.
The generated design declares elements in name order, one per line of the same file.

| State | Captured condition |
|---|---|
| `fresh` | No stale or failed input of its own. |
| `stale` | Valid solved envelope from different bounds. |
| `invalid` | Invalid solved envelope. |
| `declared` | Valid envelope; lowerer declares the `stale_solution` cause. |
| `declared-nosolution` | Lowerer declares the cause, but no solved member is present. |
| `declared-prefix` | Valid envelope; lowerer appends words to the declared cause. |
| `legacy` | Valid envelope; lowerer gives the exact legacy reason. |
| `legacy-nosolution` | Exact legacy reason, but no present solved member. |
| `prefix` | Valid envelope; lowerer appends words to the legacy reason. |
| `wrong-name` | Valid envelope; legacy reason names another element. |
| `refused` | Ordinary lowering refusal. |
| `absent-read` | Lowerer attempts to read an absent optional input. |

The gate models named-input reachability, lowering failure propagation and admission without
loading the command or its worker. The CLI conformance run uses these cases with an actual
registered lowerer, captured binding and solver. A successful admission starts the worker;
a refusal does not create a job directory and retains the original blocking findings.
