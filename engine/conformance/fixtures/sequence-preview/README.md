# Sequence preview fixtures

Run `./gradlew :cli:conformance --tests '*SequencePreviewConformanceTest'` from `engine/`.
Each request in `cases.jsonl` uses session 1. The `valid` field describes the wire shape
before checking the session and declaration. Count limits belong to the session. The two
equal vertices in the example have independent choices.

| Case | Expected shape |
|---|---|
| `one` | A draft starts at one point. |
| `equal` | The second of two equal points can have an explicit height. |
| `ordered` | A completed gesture can identify multiple choices in order. |
| `legacy`, `box` | The original forms still parse. |
| `box-preview`, `box-list` | A box supports neither capability. |
| `empty-list` | Omit an empty list. |
| `repeat`, `descending` | Indexes increase strictly. |
| `negative`, `past-end`, `overflow` | Each index must name a submitted point. |
| `string`, `null`, `scalar` | A supplied list contains only integer indexes. |
| `extra` | Closure belongs to the declaration. |

The worker cases use a closed sequence of three to four points. Its test tool reads a
captured line at height 7 and a setting of 5. A point at 7 joins, a gap from 1 to 4
conflicts and a gap of 5 clears the line. A later compile changes the line and setting.
The open session keeps both old values. Previewing the same inputs repeatedly, including
after a refusal, must give the same marks and explanation. Compare final edits with and
without preview and check the files before and after. Cancellation and a later opening
invalidate the old session ID.

For the client, exercise pointer and keyboard input, deliberate Y edits including equal
heights, changes to another vertex, insertion, removal, clearing, resubmission and reopening.
Hold a reply while the draft changes, while canceling and while finishing. Repeat with a
refusal. Only the current request may display a result. The last accepted preview stays
visible and marked as older on a current refusal. Finish sends no hover and waits for no reply.
