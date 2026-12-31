# Field and choice completions

Completion of an extension member or record field offers the writable names that fit the current cursor and are still available. Keep the declaration order after filtering, including in the language server. Mark required fields from their declaration. Keep the existing insertion word, kind and type detail.

Supply the field's description, unit, bounds and default when present. Use the same declaration and presentation facts as hover, including the legacy description where applicable. Preserve authored text. An absent fact stays absent. A suggested range is guidance. It does not constrain a value.

A choice offers its declared words in declaration order. Match descriptions by word, independent of the presentation order. Mark a declared default on its word. Use the same rules in a record and at the top level. Keep the existing behavior of other completion categories.

The language server preserves the order and information in the Engine result. Existing clients can still use label, kind and detail. A client that sorts by label can use the item's sort key to retain declaration order. No insertion text, saved design, or extension declaration changes.

Check the Engine and language server with a synthetic component whose member order, field order and choice order differ from label order. Include partial input, already written fields, absent presentation and choices whose descriptions are supplied out of order. Compare the facts with hover and the declaration, including defaults that the current hover omits.
