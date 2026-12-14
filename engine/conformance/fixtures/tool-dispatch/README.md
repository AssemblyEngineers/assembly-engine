# Tool dispatch fixtures

The ordered trace pins requests, text changes, compilation, responses, callbacks
and session retention. `buffer` represents accepted open-buffer text, `disk`
closed-file text, and `missing` a missing known file. The model checks the
trace independently of the server.
`Not ready` labels the applicable readiness refusal, whose exact response is
specified separately. `session` and `no-session` describe the retained model
state, including when a request names an unknown session.

## Cases

| Case | Requirements |
|---|---|
| `trace` | `R-TFAIL-6`, `R-TFAIL-7`, `R-TFAIL-8`, `R-TFAIL-9`, `R-TFAIL-10` |
