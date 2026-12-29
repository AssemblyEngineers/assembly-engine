# Sequence previews and explicit heights

Authoring API 0.2.19 adds one opt-in. A tool implementing `SequencePreviewTool` must declare a
`SequenceGesture`. Only its sequence in `ae/tool/list` carries `preview: true`. This enables both
`Session.preview(SequenceInput, List<Integer>)` and `Session.gesture(SequenceInput, List<Integer>)`.
Return a `SequencePreviewSession` from both opening paths. It requires both methods. Opening
any other session fails before its first state. The ordinary defaults refuse preview and delegate gesture to the original
`gesture(GestureInput)`. Ordinary tools keep their original callbacks and message shapes.

## Requests

Send `ae/tool/preview-sequence` with the same parameters as `ae/tool/gesture`, for example

```json
{"session":"1","gesture":{"type":"sequence","points":[[4,7,0],[4,7,0]],"explicitHeights":[1]}}
```

Points are absolute whole cells in collection order. The optional list gives the zero-based
indexes of deliberate height choices, strictly increasing and within the submitted points. The
second point above carries a choice even though its coordinates equal the first. Omit the list when
empty. Both callbacks receive an immutable list, empty when omitted. Closure adds no vertex.

Preview accepts one point through the declared maximum, including a tentative pointer point.
Gesture accepts the declared minimum through the maximum and includes only placed points.
The worker ignores notifications. It checks request shape, live session, declaration and count
before invoking the tool. A malformed index list, extra field or list on a box gives invalid
parameters. An unsupported preview or height list gives unknown gesture. A count outside the
allowed interval gives gesture count. These errors retain the session.

## Session and result

Preview uses the open session with its original captured peers and settings. It reads no current
files, binds nothing and creates no solve dependency. The callback must leave all session state
intact, including its proposal, handles, selections and height choices. Gesture and commit retain
their ordinary freshness checks. The tool retains accepted choices with their points on insertion,
removal and retry until the corresponding point moves or is removed.

Return a `SequencePreview` with immutable overlay marks and an optional plain explanation.
The result contains only `session`, `overlay` and optional `text`. Text follows the refusal rules,
one to 200 code points with no carriage return, line feed or unpaired surrogate. A
`ToolInputRefused` gives the ordinary input refusal with `gesture: "sequence"` and optional
reason. It retains the session. A null or malformed answer or another callback failure ends
the session through the usual tool failure path.

## Client ordering

Without the flag, send only the original gesture. With it, keep choices by vertex identity
through insertions, removals, repeats, resubmission and reopening. Pointer and keyboard placement
start automatic. A deliberate Y edit sets the choice even when the value equals the original before
snapping. Moving or clearing that vertex drops the choice. Editing another vertex preserves it.

Send at most one preview at a time per session and keep only the latest waiting draft. Clear
an empty draft locally. Invalidate on point, height, hover, selection, session, connection or
ownership changes, cancellation and Finish. Match request, session and local draft revision
before showing either success or refusal. Show marks and plain text by the drawing. On a current
refusal, show its reason and identify the last accepted preview as older. Keep the draft and
its choices. Finish submits the placed vertices and their indexes through gesture and commit
without waiting for preview. Discard late answers, including refusals.

## Release checks

Ship Studio support first, then the matching Engine, then tools requiring this capability.
Use the 500-element site and the 60-element grid for first and 300 subsequent previews.
Measure callback, transport and display separately. Report median, 95th percentile, worst
and total, sent, coalesced and discarded requests in a movement burst, opening captures,
peer and setting lookups, file reads and allocations or peak memory. Require one opening
capture, no per-preview disk reads or rebinds and a bounded queue.
