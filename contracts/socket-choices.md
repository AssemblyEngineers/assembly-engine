# Choices from a socket

Declare `Member.choice(new Name("tone"), Tone.SOCKET)` in a kind or settings
group, including a record field. Keep the fixed choice factory and constructors.
The declaration has one source. A fixed choice requires a nonempty word list.
A socket choice keeps the socket separately, with an empty declared list.
An open socket can have no offers. For equality use the socket owner and local
name, and for a bound choice use the selected word. Keep fixed word order.

Resolve the socket after the complete registration batch, before checking
defaults, presentation and references. The declaring component must own or
directly require the opener. Refuse an unopened socket or a different interface.
Check authored labels, descriptions and conditions against the available words.
An inherited socket choice and its setting must name the same socket. Preserve
the existing subset rule for two fixed declarations.

A default must be offered by the declaring component or a direct requirement.
Refuse missing or ineligible defaults at registration, naming the component,
socket, word and known provider. An unrelated provider can supply an explicit
selection. Keep the ordinary presence, omission and ambiguity rules. Never
select a word automatically, even with a single offer.

## Reads and saved inputs

Use `choiceWord` and `choiceWordOrDefault` on Element, Setting and RecordValue,
`choiceWordOrSetting` on Element and RecordValue and `choiceWord` on
ReferencePlace.Projection. Each returns a Name. Keep the index reads for fixed
choices. Refuse an index read for a socket and recommend the word read. A
solver and a lowerer see the same effective word, including inherited values.

In a saved group or reference declaration, use a JSON object with `owner` and
`name` in the choice list slot for a socket. Store its effective setting as a
word string. In inherited and member default observations use an object with
`owner`, `name` and `word` for a socket choice. Use the same rules for record
fields. Keep the existing absence markers. Never save an expanded list or
ordinal for a socket. A provider sorting before a selected word leaves the
saved inputs unchanged. Keep fixed choices, their ordinals and existing bytes.
Tracking a used provider's locked release or archive belongs to the separate
offer evidence in the solved format.

## Editing

Use one immutable lookup per registration for binding, completion and editing.
List words in code point order with their providers. For an unsupported word
report AE2500 at the word, naming it and its socket. List the alternatives
with providers, or say that no component offers a word yet. Name a former
provider only when the lock identifies it. Apply these rules to settings,
members, record fields and template inputs.

Keep the existing `words` list and presentation facts. For socket choices add
an optional `socket` object to the member or field with `owner`, `name` and
`offers`, an array of `{word, provider}` objects in the same order as `words`.
An empty socket has two empty lists. Refresh on registration or reload and
validate edits against the current list. Keep an unsupported written word
visible with its finding until the user changes it. A required field can be
unfinished while editing. A field without a default starts unselected.

Update Studio before using socket choices there. Studio 0.7.0 reads the
plain list, selects the first word for an unset field and fails on an empty
list. Updated Studio must also accept descriptions from older Engines.

These declarations and word reads require extension API 0.5.41. An older
Engine refuses that level with AE8006 before loading code.

## Proof

Exercise offered, unsupported and removed words, both directions of an edit,
empty sockets, defaults and inherited settings. Compare plan bytes, saved
inputs and completions before and after an earlier offer. Use a component
built against the published API to compare fixed choice plans, solved files
and inherited settings byte for byte.
