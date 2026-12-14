# Worker list traces

Each line of `traces.txt` is an independent request, with fields separated by `|`: case name,
captured state (`none`, `legacy`, `empty`, `registered`, `failure`, `mismatch`), later compile
(`same` or `failed`), request (`tool-list`, `job-list`, `begin`, `scratch`, `start`), applicable
early refusals (`ready`, `job`, `params`, `blocked`, `snapshot`, comma-separated, or `none`), whether a
later execution refusal also applies (`late` or `clear`), response, and effect (`none`, `load`,
`stderr`, `no-part-stderr`), and the comma-separated requirement ids cited by the case. Every case
cites at least one worker-lists or serve id; each `R-WLIST` requirement is
cited by at least one case. `failure` represents a finding or throwable during authoring load or
registration; `mismatch` is a fingerprint mismatch. A failed compile leaves the captured state
unchanged. The registered state contains one tool and one solver; the empty and failed states have
none. The late fact represents any of rows 6 to 9 and must not affect the staged answer.

Responses are `content`, `empty`, `entries`, `job-running`, `invalid`, `stopped`, `unknown-tool`,
`unknown-solver`, or `method`. Effect `load` is a consultation of the captured load, which may load
zero parts; `stderr` is a failed authoring load or registration reported on standard error and
`no-part-stderr` is a fingerprint mismatch reported without loading a part. Effects do not describe
the earlier capture. `ready` represents Content modified readiness; `job` applies to tool-list,
begin and scratch only. Lists admit `ready` and `params`, and tool-list also admits `job`. Lists
have no late execution refusal. These
abstract cases fix ordering independently of the implementation protocol.

For a runtime conformance run, the registered state uses component `fixture.transport`, tool
`track`, solver `route`, kind `rail`, and no tool handles. The tool list entry has those exact
values; the job list entry has that component, solver and kind. Empty and failed states return empty
arrays. Requests name those registrations; for an absent state the same names are absent. The
runtime harness must drive each trace through the worker and the packaged `ae serve` path where the
reader or front process owns the decision, compare the actual responses and effects, and exercise
the early refusal facts together with later applicable facts to establish their precedence. The
independent fixture gate alone does not activate the run.

The runtime harness composes the front and worker boundaries for the five front-owned refusals.
It sends each request through the packaged front while a real worker is held in registration for a
queued start. The response arrives before that worker is released. This front session has a known
registered load and a queued start even where the trace names an unbound or legacy load, or no job;
its compile is not blocked. The harness separately exercises unknown legacy and unbound loads, and
the combined invalid, blocked and stale facts through the packaged worker. For begin and scratch it
also checks those worker refusals in order with the same request shape. In `Router.route`, readiness
and queued-job refusals return before a request reaches the worker queue. The queued-job decision
uses the request method and id and the queued starts; `Router.hand` sends the retained load,
blocked state and snapshot only after queueing. Those latent differences therefore cannot affect
the front response. The harness checks the complete nine-field trace and records completion only
after its front and worker checks finish; it does not assert that the composed front session has
the trace's latent state.
