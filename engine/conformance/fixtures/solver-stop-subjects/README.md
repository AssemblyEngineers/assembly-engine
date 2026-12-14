# Solver stop subject fixtures

`capture.json` holds a pinned binding and the member shapes used to bind it. The scenarios
in `scenarios.json` supply constructor arguments, subjects or solver outcomes. In the
editor case, `bindings` gives the reader's current view rather than the solver's capture.
`expected.json` records the corresponding construction, subject check, job observation,
or editor rows. The job observations omit unrelated envelope details and use job-relative
file paths. The gate checks each live result, terminal CLI event and saved result against
its schema and compares each transport's stop list with the golden. `setting` describes
an association in the editor, not a wire member. The gate runs without solver code or an editor.

## Cases

| Case | Requirement | What it checks |
|---|---|---|
| `legacy` | `R-STOP-1` | The two-argument form has no subject. |
| `member_constructor` | `R-STOP-1` | The subject can end at the member. |
| `row_constructor` | `R-STOP-1` | The subject can end at the row. |
| `field_constructor` | `R-STOP-1` | The subject can end at the field. |
| `null_stop_part` | `R-STOP-2` | A stop's box is not nullable. |
| `null_subject` | `R-STOP-2` | The subject-taking form does not treat null as omission. |
| `null_subject_part` | `R-STOP-2` | A subject's member is not nullable. |
| `negative_row` | `R-STOP-2` | A subject cannot be constructed with a negative index. |
| `field_without_row` | `R-STOP-2` | A field requires a row. |
| `absent_member_value` | `R-STOP-3` | A declared member can be named before its value is written. |
| `unknown_element` | `R-STOP-3` | The element must belong to the capture. |
| `unknown_member` | `R-STOP-3` | A declaration for another kind does not make the member valid. |
| `peer_member` | `R-STOP-3` | The subject can name a captured element other than the one being solved. |
| `unreferenced_member` | `R-STOP-3` | A solver's stop can name a captured member on an element that its target does not reference. |
| `row_zero` | `R-STOP-4` | The first row has index zero. |
| `last_row` | `R-STOP-4` | The final row is addressable. |
| `row_past_end` | `R-STOP-4` | An index equal to the captured list's length is out of bounds. |
| `row_on_scalar` | `R-STOP-4` | A scalar has no rows. |
| `row_on_absent` | `R-STOP-4` | An absent list has no rows. |
| `row_on_empty` | `R-STOP-4` | A present empty list has no rows. |
| `position_row` | `R-STOP-4` | A position list has rows. |
| `element_row` | `R-STOP-4` | An element list has rows. |
| `absent_field_value` | `R-STOP-5` | A declared optional field can be named before it has a value. |
| `unknown_field` | `R-STOP-5` | The row's member must declare the field. |
| `field_on_nonrecord` | `R-STOP-5` | A position item is not a record field. |
| `bad_solution` | `R-STOP-6` | The first bad subject fails the job before staging; prior stops are not reported. |
| `bad_stopped` | `R-STOP-6` | A stopped outcome with a bad subject is a solver failure. |
| `done_wire` | `R-STOP-7` | A successful solution retains stop order, geometry and exactly the present subject keys. |
| `stopped_wire` | `R-STOP-7` | A stopped outcome uses the same shape, including stops with no subject. |
| `editor_report` | `R-STOP-8` | The editor associates exact members, rows and fields, and retains stale or untargeted stops. |
