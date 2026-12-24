# Pending solve fixtures

`case.txt` states the upstream premises and cites the contracts that own them. The gate
compares `input.json` with every literal `Finding:` and `Geometry:` row before evaluating
its pending projections. These rows are observations, not a second binder or lowerer.
Each element is a `route` declaration in `routes.ae`; `line` is one-based and its name
starts at column 7. Findings are already ordered, and two findings may share that place.

`failed` lists the actual failed prerequisite finding IDs for a dependency, not the
element's reads. `otherFailure` records an independent reason for that finding.
`eligible` states whether the root waits for a solve, which is what standalone admission asks of
each root (`R-SOLVEADMIT-3`), without supplying a reference graph. `reason` is the exact thrown or
caught lowerer outcome; the upstream code and cause already reflect the winning refusal.
`absentSolved` records whether the bound element has an absent declared solved member.

`currentX` is the X coordinate of a stated one-cell write at Y 64, Z 0.
`previousX` states the earlier cell; it is not a current write. A generated mutation
replaces each premise field independently while leaving the case description and goldens
unchanged.

`expected.json` holds the compile findings and counts, diagnostic fields governed here, element
geometry, the pending refusal if any and standalone admission. Every case also starts the solve
through `ae serve`, which does not ask which findings `ae solve` can start over
(`R-SOLVEADMIT-5`). The findings of these cases leave the target's problem whole: where `ae solve`
admits it the server has to offer the same files, and where `ae solve` refuses it the server still
offers. Over a finding of form of another element, such as the `AE3001` of a `cells` block that
reaches outside the bounds, the server starts nothing. The `mixed` site is also solved after its
design file stops reading: the job ends `done` and its edit is refused with `syntax`. Geometry
projects the element and cell replies onto `name`, `lowered`, `box` (when present) and `runs`. The
diagnostic projection includes `message` only for pending roots: other diagnostics keep their
existing explanations.
`findings.txt` holds the same ordered code, cause and source place triples. The shared `status.json`
provides the unchanged fields for schema validation of compile counts in `ae/status`.

## Cases

| Case | Requirements |
|---|---|
| `absence` | `R-PENDSOLVE-2`, `R-PENDSOLVE-4`, `R-PENDSOLVE-5`, `R-PENDSOLVE-6`, `R-PENDSOLVE-7`, `R-PENDSOLVE-8`, `R-PENDSOLVE-9`, `R-PENDSOLVE-10` |
| `legacy` | `R-PENDSOLVE-10` |
| `mixed` | `R-PENDSOLVE-3`, `R-PENDSOLVE-4`, `R-PENDSOLVE-5`, `R-PENDSOLVE-6`, `R-PENDSOLVE-7`, `R-PENDSOLVE-9`, `R-PENDSOLVE-10` |
| `ready` | `R-PENDSOLVE-2`, `R-PENDSOLVE-6`, `R-PENDSOLVE-7`, `R-PENDSOLVE-9` |
| `stale` | `R-PENDSOLVE-1`, `R-PENDSOLVE-4`, `R-PENDSOLVE-5`, `R-PENDSOLVE-6`, `R-PENDSOLVE-7`, `R-PENDSOLVE-8`, `R-PENDSOLVE-9`, `R-PENDSOLVE-10` |

## Dependency and admission situations

The gate tests change the stated output for each named situation without changing its premises.

| Situation | Case | Dependency standing (`R-PENDSOLVE-4`) | Standalone admission (`R-PENDSOLVE-10`) |
|---|---|---|---|
| Waits solely on a pending first solve | `absence` | Pending; the dependent adds no root | Admitted: the sole root is the eligible missing solve |
| Waits on a pending root and an error | `mixed` | Error for `tie`; only `damaged`'s separate dependency finding is pending | Refused: invalid solved data does not qualify |
| Waits on previously solved roots | `stale` | Pending for two stale roots, including a present payload rejected by its lowerer | Admitted: both roots wait for a solve, though only one is the target |
| Has no propagated dependency | `legacy`, `ready` | No dependency for `legacy`; the caught read in `ready` is an independent error | The exact legacy refusal is admitted; ordinary and read refusals are not |
