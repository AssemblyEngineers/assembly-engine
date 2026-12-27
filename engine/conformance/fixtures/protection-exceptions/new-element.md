# Protections for a new element (ASS-630)

R-ALLOW-14. Add `Problem.protectionsForNewElement()` as a default method.
Return an immutable list of the boxes of every protection in the captured
site, including those with `allows`, in code point order of protection
name. A new element cannot already be named in `allows` under R-ALLOW-2.
There is no name argument, lookup or reservation. A candidate that happens
to be occupied can never hide a box. Use this question only for an element
that does not yet exist. The element's own solve uses `protections()`.

R-ALLOW-15. Record the answer as the optional `protectionsForNewElement`
field of the solved context, immediately after `protections` and before
`referencePlaces` in canonical key order. Its value is the R-ALLOW-9 array
of `[name, box]` rows, including an empty array if no protections exist.
Use the same box encoding, order and validation. A repeated or ignored
question counts once. A solve that never asks omits the field. Reject
malformed boxes, duplicate or unsorted names and invalid rows. An older
reader that does not recognize the question must refuse the context.
Keep `protections()` and its saved bytes unchanged. If both questions
were asked, record and check them independently.

R-ALLOW-16. Recompute the full list from the checked site for each binding,
including editor facts, standalone and stale solves, staged edits, acceptance
and planning. An added, removed, renamed or moved protection makes a saved
answer stale. Changing only `allows` leaves this answer current. It can
still change an independently recorded target answer. Refuse acceptance
if the preview's answer has changed. The answer grants no permission,
ownership or dependency. A plan still checks each cell's owner under
R-ALLOW-3 and R-ALLOW-4.

## Cases

Use a target and an existing element named in a protection's `allows`.
Both can plan inside its box. A proposed new element sees the box and
its cell is refused with `AE5001 protected`. Test the same cells against
an actual plan. With candidates in order, the first is the permitted
existing element and the second is free. The box must still stop a new
cell there, even before choosing a name. Check that calling the question
does not reserve either name.

Start with no boxes, then add one. Repeat with a moved, removed or renamed
box. Check the saved answer and acceptance of a pending offer in each case.
Change only the list of allowed names and keep the new-element answer
current. In a separate solve that asks both questions, change the caller's
allowance and check that only its own answer changes. Use two overlapping
boxes with different allowances and a repeated call to pin order and
deduplication. Confirm that the ordinary and unused contexts keep their
existing bytes, including when other optional observations are present.
