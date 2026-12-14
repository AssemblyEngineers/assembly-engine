# Tool failure fixtures

Each `case.txt` is a trace of `request|outcome|queued|expected`. Outcomes are `ok`,
`throw`, `state_throw`, `bad_state`, `bad_proposal`, `bad_member`, `bad_syntax`,
or `bad_type`; queued is `none` or `request`. The last three name an undeclared
member, malformed value syntax and a value of the wrong type, respectively.
The expected field records callbacks, responses and notifications in order.
Each trace starts with a fresh front and no worker. The model is independent of
the runtime and exercises `R-TFAIL-1` to `R-TFAIL-4`.
The opening requests in these traces pass the earlier readiness and refusal
checks. `error:Worker stopped:tool_failure` denotes code `-32803`, message
`Worker stopped` and `data.reason` `tool_failure`; `queued-error` is the same
response to the queued request. `stopped` denotes `ae/worker/stopped` with the
shown reason and session ids and an empty `jobs` array. `-` is an empty array.
`check` denotes validation rather than a callback. No other callbacks or edits
occur between the events shown.

## Cases

| Case | Boundary | Requirements |
|---|---|---|
| `valid` | Valid state and proposal, refusals, commit | `R-TFAIL-1`, `R-TFAIL-2` |
| `failed-begin` | Begin throws before issuing an id | `R-TFAIL-1`, `R-TFAIL-2`, `R-TFAIL-3`, `R-TFAIL-4` |
| `failed-scratch` | Scratch throws before issuing an id | `R-TFAIL-1`, `R-TFAIL-2`, `R-TFAIL-3`, `R-TFAIL-4` |
| `initial-state` | Initial state is invalid or throws | `R-TFAIL-1`, `R-TFAIL-2`, `R-TFAIL-3`, `R-TFAIL-4` |
| `initial-proposal` | Initial proposal is invalid | `R-TFAIL-1`, `R-TFAIL-2`, `R-TFAIL-3`, `R-TFAIL-4` |
| `later-failure` | Later callback throws | `R-TFAIL-1`, `R-TFAIL-2`, `R-TFAIL-3`, `R-TFAIL-4` |
| `later-state` | Later state is invalid | `R-TFAIL-1`, `R-TFAIL-2`, `R-TFAIL-3`, `R-TFAIL-4` |
| `invalid-commit` | Commit proposal is invalid | `R-TFAIL-1`, `R-TFAIL-2`, `R-TFAIL-3`, `R-TFAIL-4` |
| `throwing-cancel` | Terminal cancel throws | `R-TFAIL-1`, `R-TFAIL-2`, `R-TFAIL-3`, `R-TFAIL-4` |
| `failed-move-queued` | Move has no reply and queued request fails | `R-TFAIL-1`, `R-TFAIL-2`, `R-TFAIL-3`, `R-TFAIL-4` |
| `issued-id-restart` | Issued id is reported and replacement keeps the count | `R-TFAIL-1`, `R-TFAIL-2`, `R-TFAIL-3`, `R-TFAIL-4` |
