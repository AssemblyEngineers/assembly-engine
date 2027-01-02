# Field names and values

Use one lookup for binding, explanations and completions. It takes the
declaration of the field, its enclosing kind or group and the names visible
in the selected assembly. It returns the candidates, their order and the
result for a written word. A completion prefix narrows the display only.
Check the whole word against the full set. The editor can recover partial
input, but a complete design gives the same answer at the command line.

## Element references

For a member of type `ELEMENT` or `ELEMENTS`, look up each written name
independently. Include record fields and their nested spellings. Collect
declarations across all files, including locked libraries, before checking
references. A later declaration counts. Use the binder's identity and the
file's own kind resolution. Only `cells` and extension elements count.
Include the enclosing element. A local name and its selected assembly's
qualified spelling identify the same element. Keep the existing refusal of
foreign qualifiers. A view, protection, settings block or nested row
supplies no element.

The declaration determines what a missing name means.

* With no requirement, offer every element. An absent name may get a
  nonblocking editor hint. Existing extensions can use the presence of a
  member without reading its target. Keep their binding, solving and
  planning behavior, including existing checks on declared reads.
* With an existence requirement, offer every element and refuse an absent
  name before starting a solver.
* With a list of accepted kinds, require existence and offer only elements
  of those kinds. Match any listed kind by its exact design word. Refuse
  an existing element of another kind. Say which kind it has, which kinds
  fit and which elements the author can use.

Report each bad occurrence at its own word, including the item of a list
or the field of a row. Preserve the written order, repeats and empty lists.
Use the original source range after expansion. An omitted optional field
has no written name to check. Keep default resolution and its own findings.
Where a default supplies a target, check its declared kind at the existing
default location. A removal can leave optional fields out. No new check
requires a type, a kit or another input just because a field exists.

Keep syntax, duplicate declarations, unknown kinds, file errors and existing
scope checks authoritative. A malformed word or an ambiguous target has its
own finding. Where a missing source or unresolved declaration makes the
answer uncertain, offer known candidates and withhold the dependent finding
and any guessed edit. Do not report an absent publisher a second time for
the same failed reference.

## Extension declaration

Declarations on `Member`, with one optional element requirement or an
explicit request for open-name warnings.

```java
new Member(new Name("source"), Member.Type.ELEMENT).requiringElement()
Member.elements(new Name("voices")).acceptingKinds(new Name("bell"), new Name("chime"))
Member.openName(new Name("from"), new Name("tone")).warningOnUnmatchedName()
```

All three methods return a copy. `requiringElement()` accepts any existing
element. `acceptingKinds(Name... kinds)` implies existence. Copy the names
in declaration order. Reject empty lists, duplicates, nulls, a second
requirement and use on any other type. A name may belong to another
component, so registration needs no installed instance of every alternative.
Only a writable field can impose a requirement. Preserve it through
optionality, presentation, record fields, registration, editor projection
and reconstruction. Keep every existing constructor and factory signature
with an empty requirement by default.

`warningOnUnmatchedName()` applies only to a writable `NAME` with use
`OPEN`. Reject it on any other member or a second time on the same member.
Preserve the request wherever the declaration is copied or reconstructed.
Existing constructors and factories leave it off.

Keep the requirement distinct from the member type and from presentation.
The lookup can later accept a different requirement based on a kind's
checked claims, using the component and name of an `Aspect.Id` as defined
in [aspects.md](aspects.md). The kind list stands on its own. A future
aspect alternative needs no change to existing declarations. A field with
no requirement stays unrestricted.

## Ordering without a kind list

When a field has no kind list, its name can suggest which kind to show
first. Try the field word, then its singular if available.
For each spelling, prefer an exact kind name, then the enclosing kind
followed by an underscore and the spelling, then a unique kind ending in
an underscore and the spelling. Use only visible kind names. Skip an
ambiguous suffix. For example, `voices` can suggest `voice`,
`tone` on a `bell` can suggest `bell_tone`, and `score` can suggest
`song_score` when it is the only such suffix.

Put the preferred kind first and keep all the others. Preserve source
order within each group. With no preference keep source order throughout.
An explicit list takes precedence. Inference never changes validity or
the candidates for a spelling correction.

## Local and open names

Keep `DEFINES` and `REFERS` local to the enclosing element and exact
declared scope. A definition introduces a word. A reference takes only
words defined there. Keep the existing duplicate and undefined errors.
Include definitions from records and expanded nested rows under their
bound names. A name in another scope cannot satisfy the reference.

An `OPEN` word can be used outside its element. For this lookup take
`DEFINES` words of the same scope from elements in the assembly, including
libraries. Include names in the effective kits of those elements, including
defaults. Use the bound kit paths and the same parsed kits as the Engine.
For scopes `role`, `brace`, `section` and `part`, use the corresponding
kit names. Match scope exactly. Ignore unreferenced files and names from
other assemblies. A repeated spelling is one candidate. A word written
only in another open field supplies no definition.

Offer those words at an open field. When a complete lookup finds no
match, warn at the word only if the member requests it. This includes a
scope with no known names. Explain that nothing in the scope defines it.
An extension may deliberately skip unmatched words so one design fits
several shapes. Without a request, give at most an editor hint and say
nothing in the terminal. A missing or unreadable
kit has its own finding. Do not infer absence from a failed read. An open
word remains outside local rename and reference tracking. The lookup
cannot promise that a particular solver will use a matching word.

## Spelling and row words

Use the same field and choice declarations for completions and advice.
Exclude already assigned fields and fields supplied by the nesting.
Keep choice order. Match local names within their own scope and element
names by local spelling. Use the Engine's existing `Near` distance and
limit. Offer “write `levels`” only for a unique closest legal spelling.
A tie or a distant spelling gives no proposed edit. A guessed spelling
is advice for the author, never a mechanical fix. Do not propose a
replacement that would create a duplicate or refer to an ambiguous target.
Keep the existing advice for changing an unknown field to a valid field
and for fixing a value that also needs a change.

Show all accepted values for a list of up to eight. For longer lists show
up to three close values, if any, and tell the author where to see the full
set. Keep existing choice advice that already lists the whole set. Keep
ordering deterministic and independent of locale.

For one row use the declared `singular` when present. Otherwise use the
first applicable rule on the last word of the field name. Change `ies`
to `y`, remove `es` after `s`, `x`, `z`, `ch` or `sh`, or remove
the final `s` except after `s`, `u` or `i`. Require a stem of at least
two letters. Keep the other words, with spaces for underscores in prose.
Use the ordinary article for the resulting word. Thus `levels` gives a
level and `pieces` gives a piece. Without a usable word say a row of
`avoid`. Use the same word in messages and row completions.

## Findings and compatibility

Reserve AE2530 for missing elements and wrong kinds on opted-in fields
and AE2540 for unmatched open names. Keep AE2520 for local names. Preserve
the existing finding fields, exit codes, source ranges and edit safety.
AE2540 is a catalog warning from the outset. It needs no downgrade and
cannot block a solve or plan. Keep it out of the refusal list used during
binding and form checks. Carry it with the successful diagnostics in the
editor and terminal. Never put the warning, hint or its evidence in a
plan file. The lookup adds no design syntax or persisted input to a solve,
plan or payload.

Raise the extension API to 0.5.34 or the next free level in the same change. Update
the build, version checks, bundled pack, API documentation and publication
inventory. A component using any of the new declarations names that level
or later in `component.json`. Refuse a declaration below that
level. Verify that the previous Engine refuses the new level with AE8006
before loading a component class and that the new Engine loads an old
component without recompilation.

## Proof

Pair each finding case with a completion at the same field. Cover a
missing name, a wrong kind, every allowed kind, inference with and without
a match, and an ambiguous suffix. Exercise a mixed list, a record, nested
spelling, another file, a library, a qualified name, an unrelated assembly,
an omitted optional field and a default. Check the exact word ranges and
that a refused design starts no solver. Exercise local and open scopes,
an empty scope, a matching kit, a default kit, a broken kit and a name
in a different scope. Compare identical unmatched words with and without
the warning request. Check terminal output, editor diagnostics, successful
planning without downgrades and the absence of the warning from plan files.
Check unique, tied and distant spellings of fields,
choices and names, short and long lists, declared and inferred row words
and the fallback.

Use an old binary fixture whose solver tests only the presence of an
optional element field. Give it a missing name. Compare the plan and
payload hashes before and after the update. With the new declaration the
same spelling must fail at the word and offer the unique nearest name.
Check the omission path separately. For existing planning fixtures compare
the plan and payload hashes from the same inputs on the base and changed
Engine. Verify that existing solved data stays current. Record the commands,
fixture identities and hash comparisons with the verification results.
