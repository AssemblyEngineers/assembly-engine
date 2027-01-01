# Finding places

A finding identifies one problem. Its explanation carries the places that show it. Use the capture that produced the problem, including unsaved buffers. A path that now holds different bytes cannot supply an end, a label or a second place. Rendering never reads the file again or starts another compile.

## One source of positions

Keep the finding's code, cause, message, standing, name and original place. An explanation can add a primary range and label beside its ordered related ranges and messages. Use the editor's original code point offsets, inclusive at the start and exclusive at the end. A range belongs to one captured path. The primary starts at the reported point when there is one. A job refusal with no point can acquire a primary range from its checked stop. A whole file, missing source or missing evidence can still give a finding without a range.

Use the exact written token for a name, field, value or delimiter when the evidence identifies it. Include the written qualifier. Use the actual value boundaries for a compound value. An insertion point can have equal endpoints. Keep a point when only a point is known. A label says what the mark shows. Never search for the first occurrence of a spelling or use the extent of an edit as evidence. Preserve the original spelling, including any escapes. Keep the language server's existing token extent for other positioned diagnostics in the shared projection. Keep the existing behavior for a missing token or a point at end of file.

A place is evidence, independent of whether a fix is available. A later expansion can supply a chain of origins in order, from row through block to template. Each link has its own path, range and label. The written instance can be primary and the definition related. No template expansion or new checkpoint data is required here.

## Names

For AE2005 report one finding for each conflicting identity in the existing design namespace. Keep the first occurrence in binding order as primary. Include every other occurrence once, in that order, with its own written name range and label. For three occurrences there is one heading and two links. Use the same membership as the binder, including views and protections and excluding blocks that merely describe an element. Match qualified and local names by their existing identity. Keep unrelated findings and their order. Preserve the refusal, the ambiguity of the name and every independent check. Do not collapse findings by message or across independent namespaces. No automatic rename.

For example, if `pulse amber` and `chime amber` occur in separate files, underline `amber` in the first with “This name is used more than once.” Link `amber` in the second with “Also named `amber`.” Where a name check already identifies a definition, link its written name, including across files. A unique candidate recorded by the existing explanation can have a labelled definition. A tie or an unresolved definition supplies no guessed link. Keep the existing search and repair rules.

## Solver stops

Use the accepted structured subject of each stop, in report order, against the binding used for that job. Resolve its element in the selected assembly, then its member, zero-based row and declared field. Mark the written value of the field, the item for a row alone or the member value for a member alone. For nested blocks use the row's recorded origin, including a name supplied by its header. A missing optional value has no token. Keep the subject and reason in that case. Never attach a stop to a different row, infer it from the reason or use a later binding.

Keep one AE8026 for the stopped job. The first located stop supplies its primary place and reason. Further located stops supply related places with their reasons, including distinct stops at the same place. Keep every report entry, box, subject and reason in its original order and form. A stop without a subject still works. An invalid subject still fails the job. Keep the same behavior for direct and stale solves. Do not change the stored result, solver inputs, fingerprints, exit codes or the published one-line finding message.

For a stopped live job, send the same optional place for each addressed stop with the completed response, separate from the retained report and keyed by its index. A successful job keeps its existing response, including any advisory stops. Studio uses the existing checked subject for navigation to the form. A source link belongs to the job's capture. When the source has changed, retain the reason and the earlier status without applying a stale range to current text. A client receiving an older response still has the subject and reason. A job stop is not a new compile diagnostic.

The optional `ae/job/result` member `stopPlaces` is an array in report order. Each object has `index` (zero-based in `report.stops`), `path` (site-relative), `start` and `end` (one-based line and code point column pairs, exclusive end), and `hash` (lowercase hexadecimal SHA-256 of the exact captured bytes, including line endings and any byte order mark). Use the indexed stop's reason as the label. Omit entries without a location. An absent array supplies no links.

## Output

Full text prints the primary range with carets and its label, then the related ranges with dashes and their labels. Keep the path and position visible without an excerpt. Use the existing escaping, display widths, clipping and gutter. For a range crossing lines show its first line and the exclusive end position. Short text remains one physical line with the code and the primary location when available.

In command JSON add `explanation.primary`, null or an object with `path`, `start`, `end` and `message` as for `explanation.related`. Positions are one-based pairs in Unicode code points. Keep every existing member, including the original line and column and the exact message. A solver refusal can have a primary in its explanation without acquiring a top-level line or column.

In LSP use the same primary for the diagnostic range and its label in diagnostic data. Keep related locations and messages in `relatedInformation` with the root first when present. Convert both endpoints against the captured document to zero-based positions in the negotiated encoding. Clear old publications when the group moves or disappears. Studio retains the labelled links and opens the stated file and range, including a second file, under the existing source and path checks. It handles a multiline range without rejecting the publication. Missing optional data leaves the ordinary message and navigation available.

The optional diagnostic data member `primaryLabel` is the primary message as a string.

A plain LSP client may show only the primary. In Studio also mark each related range in an open file, lighter than the primary, with its label and a way back to the finding. Count the group once. Test a second declaration in the open file with the primary in a different file. Check both directions of navigation, the single count and removal of the mark when the conflict clears.

Update Studio and ae together. Studio 0.6.0 rejects a publication with a multiline range and can lose other messages in that publication. The Engine sends the full range. Include this compatibility note in the pull request and release notes.

## Checks

Compare the editor, full text, short text, JSON, language server and Studio on the same synthetic designs. Cover two and three declarations, different files, qualification, a separate namespace, a reference with a definition elsewhere and an ambiguous candidate. Check the exact number and order of findings and the bytes under every mark. Exercise duplicate removal and a change of primary file.

Run a synthetic solver with a reason and a field in the second of two similar rows. Cover inline and nested spelling, a different subject element, several stops, omitted fields, an unaddressed stop, invalid subjects and a changed source. Compare live job links with command output and the retained report. Check tabs, non-BMP characters before a mark, escaped text, CRLF, multiline values, clipping, empty ranges and missing source. Test UTF-32 and UTF-16 positions in UTF-8 sources and an older Studio input. Keep existing command and protocol replays, updating expectations for the single duplicate finding and the new evidence.
