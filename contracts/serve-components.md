# Locked component compatibility in ae serve

## Request

After initialization, a client can send the JSON-RPC request
`ae/components/compatibility` for the session's world. It needs no open
document, successful compile, selected snapshot or block registry. It does
not change the session, publish diagnostics or write files.

The parameters are an object with one member, `lock`. Its value is the
lowercase 64-digit hexadecimal SHA-256 of the exact bytes of `world.lock`,
without a prefix. A client with no locked components need not ask. The
client supplies no paths, names, releases or declarations. Reject invalid
parameters with JSON-RPC error -32602.

## Result

Read the current lock in the session's world. Compare the requested digest
with the bytes captured for this check. Use those same bytes for the
registry's archive and compatibility checks, including fingerprint checks
and the direct requirements in [component versions](component-versions.md).
Check the lock again before answering. Never use a previous compile or load
any class from an extension. Read no design or library to answer this request.

Return one of these closed objects.

- `{"state":"changed"}` if the lock differs or has disappeared. Discard the
  answer and ask once more for a fresh lock if it still names components.
  Treat a second change as unavailable until the user retries.
- `{"state":"unavailable"}` if the Engine cannot inspect the world, read
  the lock or complete the check. A protocol error, missing reply or timeout
  also gives the client no verdict. Start no parts, report the problem and
  offer a retry. Include a `finding` in the form below when the Engine has
  one, for example for an unreadable lock.
- `{"state":"refused","lock":"<digest>","findings":[...]}` if a release
  check fails. The nonempty array gives each compatibility finding in the
  registry's order. Each object has three strings, `code`, `message` and
  `help`. Use the same code, one-line message and first applicable step
  with its example as the [terminal](terminal-findings.md). Keep the full
  reason, IDs, releases and replacement commands. Give each finding its own
  advice even if it repeats. Start no parts.
- `{"state":"compatible","lock":"<digest>","blocked":[...]}` otherwise.
  The array contains one object per blocked ID in code point order, possibly
  empty. Each object has the string `id` and a `finding` in the same form
  as for a refusal. For a dependent blocked only by another component,
  name the blocking requirement in the finding.
  Include a missing or broken archive, a component with a missing
  requirement and every component that depends on one of them, directly
  or through other components. Include only locked IDs. Other components
  can proceed with their own checks and consent. A broken archive never
  hides a release conflict on another readable edge.

The digest in a verdict is the one checked. The client must match it to
its current lock and discard late answers after a change, close or restart.
It displays the Engine's findings verbatim and makes no version comparisons.
When a lock changes, withdraw pending starts, stop old parts and check the
replacement before starting any of its parts.

## Checks

Exercise the request through `ae serve` before and after a compile, with
an unrelated design error and with no open document. Compare refusal text
with the terminal on the same jars. Cover both directions, a missing or
bad release, a bad floor, legacy components, a missing or broken archive
with a dependent chain and an independent part, and a simultaneous conflict.
Use a component whose entry would record a call to prove that the check
loads no classes. Change the lock during the check and verify that a stale
request never gets a verdict for the replacement. Measure the added work
for a representative world with components and for one without them.
