# Settings fixtures

These conformance fixtures cover settings. A case is the design files of a site and
the components and groups of settings they are bound against, or the components alone, and their
expected results: the findings of binding, the reads a lowerer, a rule or a report
contributor makes, the findings of registration, or what the editor offers. Every file here is
exact bytes, so `.gitattributes` turns off line-ending conversion for the directory.

## Layout

Every directory is a case. A case is a directory holding:

| Entry | Holds |
|---|---|
| `case.txt` | What the case shows, citing the requirements it verifies |
| `design.ae` | The first design file of the site, whose values include the number tokens. A case without it is a registration case |
| `more.ae` | A second design file of the site, in canonical form |
| `library.ae` | A design file of a locked library, in canonical form. It stands for a file under `.ae/libraries/`, so its findings come before those of the site's own files |
| `canonical.ae` | The canonical form of `design.ae`; present exactly when `design.ae` is not already in canonical form, and equal to its own canonical form |
| `kinds.txt` | The components the design is bound against, or the components a registration case registers |
| `findings.txt` | The findings the case expects, one to a line, absent when there are none |
| `reads.txt` | The reads of the elements of the design, one `element context call \| answer` to a line |
| `editor.txt` | What the editor offers for the design, one `query \| answer` to a line |

A design case holds files that match the grammar and have no finding of the syntax stage.
`reads.txt` and `editor.txt` belong to a design that binds without a
finding. A registration case holds `kinds.txt`, `findings.txt` and `case.txt` alone.

Each line of `kinds.txt` is one of these, with fields separated by single spaces:

| Line | Holds |
|---|---|
| `component <id>` | Starts a component. The design files of the site and of the library use it |
| `component <id> library` | Starts a component that only the library uses: it is in the `library.json` and not in the site's `uses` |
| `component <id> locked` | Starts a component that the lock holds and nothing lists, so no file uses it |
| `group <name>` | The component makes a `settings` call for a group of that name. A second one is a second call |
| `setting <name> <type> <presence> [<word>...]` | A setting of the latest group, with the type `BOX`, `INTEGER`, `RESOURCE_ID`, `ELEMENT`, `DATA_FILE`, `POSITIONS`, `CHOICE`, `RECORDS`, `ELEMENTS` or `NUMBER`, the presence `required` or `optional`, and for a choice its words |
| `field <name> <type> <presence> [<word>...]` | A field of the latest setting, which is of type `RECORDS` |
| `kind <name> [empty]` | The component registers an element kind of that name, which declares no member. The elements of an `empty` kind set no cell; those of any other kind set some |

The model binds the settings blocks of the design and nothing else of binding: a block of an
element kind, of `cells` or of another kernel block type is held to its name alone, and its members
are not checked. A name that is none of those is a problem of the case. The blocks of a design that
the model does not bind are written as the engine would accept them, so that a conformance run
reports the findings the case lists.

A line of `findings.txt` is a finding of the binding stage as the language fixtures write it, `code
cause path line:column`, and for an `AE2003` finding the name of its member after the place, or a
refusal of the registry, `code cause name`, where the name is the group, or the kind for
`kernel_name`. The findings are in language finding order, and the refusals in order
of code, cause and name. A design that binds without a finding goes on to lowering, and its
`findings.txt` holds the `AE3510` findings that the reads of `reads.txt` give, as `code cause
path line:column named`, where the named part is the setting with its group, written `<setting> in
settings <group>`, and the place is the name of the element whose lowerer, rule or report contributor
made the first read of a required setting the site has no block for. The named part is the one
string that fills `{member}` of the message. The `AE5007` warning
`sets_no_cells` of each element of an `empty` kind that is not refused, as `code cause path
line:column`.

A line of `reads.txt` is an element of the design, the context the read is made in, `lowerer`,
`rule` or `report`, and a call of the element, with the names written bare and `null` for a null.
The answer is the value the call gives, or the name of the exception the call throws. The calls
are:

| Call | Answer |
|---|---|
| `setting(<name>)` | `ok`, or the exception `setting` throws |
| `setting(<name>).has()` | `true` or `false` for an optional setting, and `IllegalArgumentException` for a required one |
| `setting(<name>).integer()` | The value of a setting of type `INTEGER` |
| `setting(<name>).resourceId()` | The characters of the string of a setting of type `RESOURCE_ID` |
| `setting(<name>).choice()` | The index of the word of a setting of type `CHOICE` |
| `setting(<name>).number()` | The `Rational` of a setting of type `NUMBER`, as `numerator/denominator` |
| `setting(<name>).hashCode()`, `.toString()` | `0` and `setting` |
| `setting(<name>).box()`, `.positions()`, `.count()` | The exception they throw, since the model writes no value of those types |

A query of `editor.txt` is one of these:

| Query | Answer |
|---|---|
| `completion members` | The settings of the first block's group that the block does not hold, as `name/TYPE` in code point order |
| `hover <name>` | `type=<TYPE> presence=<required\|optional>` |
| `completion type <prefix>` | The block types that begin with the prefix, as `label/7/detail` sorted by label |
| `completion group <prefix>` | The groups of the used components that begin with the prefix, as `label/7/detail` sorted by label |
| `symbols` | The names of the document symbols of `design.ae`, in source order |

The `settingsFixtures` task checks each case with a validator of its own, independent of every
implementation. A conformance run maps a design case to the engine's reader, binder and lowerer
with the components registered in a test component, and compares the findings, the canonical form
and the answers of each read with the case. It maps a registration case to registrations made
through the engine's `Registry`.

## Fixture jars and plan fixtures the implementation adds

No case here needs a jar, since the declarations a jar would use are not in the API yet. The
implementation adds these cases to the components fixtures, built with `tools/FixtureJars.java`, and
these to the plan fixtures:

| Case | What it shows |
|---|---|
| A component built against `0.5.0` that registers a kind with `new Member(name, type)` | It loads at level `0.5.5` |
| A component whose `register` calls `Registry.settings` and whose lowerer reads a setting with `Element.setting` | It passes the allow-list, and the lowerer is given the values of the reads cases |
| A component that registers a kind named `settings` | The load gives `AE8008` `kernel_name` |
| A component that makes two `settings` calls | The load gives `AE8016` `duplicate_group` |
| A site that plans with a settings block, and the same site with the value changed | The two plan ids differ, and the cells differ as the lowerer makes them |
| A site that plans with a settings block, and the same site with the block reformatted | The two plan ids are the same |
| A site that plans with a settings block, and the same site with the block moved to another design file | The two plan ids differ |
| A component whose lowerer reads a required setting for a site with no block, and one whose lowerer catches the exception and returns forms | Each element is refused with `AE3510` `missing_setting`, sets no cell, gets no `AE5007`, and the plan is published with the other elements |
| A component whose rule reads a required setting for a site with no block, and one whose report contributor does | Each element is refused with `AE3510`, keeps its cells and writes no report, the call ends and the compile goes on, and the plan blocks |
| A component whose rule reads a required setting and then throws another exception | The compile aborts with no plan, as for any exception of a rule |
| An element that reads the feature of a refused element | It gets `dependency` of `AE3003` |

## Cases

| Case | Requirements | What it shows |
|---|---|---|
| `bind-valid` | `R-SET-6`, `R-SET-7` | A settings block binds with a decimal, an integer and a fraction for number settings, an integer, a word of a choice and a resource id, and leaves out an optional setting |
| `bind-empty-block` | `R-SET-11` | An empty block is clean when every setting is optional, and missing for each required setting |
| `bind-members` | `R-SET-6` | A required setting left out, a setting twice and a setting the group does not declare |
| `bind-values` | `R-SET-7` | A value of the wrong type, a decimal and a fraction for an integer setting, a malformed resource id and a word outside a choice |
| `bind-unknown-group` | `R-SET-2`, `R-SET-4`, `R-SET-8` | A group no used component registers, and a group only a component the site leaves out registers, with nothing checked inside, and two blocks of one such name with no several |
| `bind-ambiguous-group` | `R-SET-3`, `R-SET-4`, `R-SET-8` | A group two used components register, with nothing checked inside against either, and two such blocks with no several |
| `bind-locked-twin` | `R-SET-3` | A group that a used and a locked component register is the used component's alone |
| `bind-several-one-file` | `R-SET-4` | Two blocks of one group in one file, each still checked |
| `bind-several-two-files` | `R-SET-4` | One block of a group in each of two files |
| `bind-in-library` | `R-SET-5`, `R-SET-8` | A block in a library's design file, of a known, an unknown and an ambiguous group, gets `in_library` alone, with nothing checked inside and the site's block not counted as a second |
| `bind-names` | `R-SET-9` | A group named as an element, as `settings` and as `cells` |
| `bind-duplicate-name-kept` | `R-SET-9` | Two elements of one name are found although a group has that name too |
| `bind-settings-is-no-element` | `R-SET-10` | An `owns` and a `downgrade` block named for a group are `unknown_element` |
| `layout-same-canonical` | `R-SET-26` | A block laid out oddly has the canonical form of any block |
| `reads-own-values` | `R-SET-13`, `R-SET-14` | The values of a number written as a decimal and as an integer, an integer, a choice and a resource id, `has` of a held optional setting, and `has` of a required one |
| `reads-absent` | `R-SET-13`, `R-SET-15` | `has` is false and a typed read throws for an optional setting left out and for a group with no block |
| `reads-required-absent` | `R-SET-13`, `R-SET-15`, `R-SET-32`, `R-SET-33`, `R-SET-34` | A lowerer's, a rule's and a report contributor's read of a required setting of a group with no block refuses the element naming group and setting, for the first read in whichever context, in a library element too, and an element that sets no cell and is not refused gets `AE5007` |
| `reads-library-twin` | `R-SET-16` | A library element of a component that only the library uses reads nothing of the site's block of the same group name |
| `reads-refusals` | `R-SET-12`, `R-SET-14` | A null name, an undeclared setting, a component with no group, and a read of another type |
| `reads-own-group-only` | `R-SET-16` | Two components with a setting of one name read their own values |
| `reads-rule-and-report` | `R-SET-17` | A rule and a report contributor read the settings as the lowerer does |
| `reads-library-element` | `R-SET-18` | An element of a library reads the site's settings |
| `reads-guard` | `R-SET-19` | A `Setting` has the hash code 0 and the text `setting` |
| `register-kernel-name` | `R-SET-20` | A kind named `settings` is refused with the six other kernel names |
| `register-duplicate-group` | `R-SET-21` | A second `settings` call of a component is `duplicate_group`, also after a first group that was refused |
| `register-duplicate-member` | `R-SET-22` | Two settings of one name are `duplicate_member` |
| `register-setting-types` | `R-SET-23` | A data file setting, an element setting and an elements setting are refused |
| `register-member-shapes` | `R-SET-24` | The refusals of the member shapes apply to a group, naming it, and to a choice that is a field |
| `register-order` | `R-SET-25` | A group gets the finding of the first rule it breaks, and one finding for a rule broken twice |
| `register-order-pairs` | `R-SET-25` | Each cause of the registration order comes before the next one it neighbors |
| `editor-types` | `R-SET-28` | Completion offers `settings` among the kernel block types |
| `editor-groups` | `R-SET-29` | Completion in the name of a settings block offers the groups of the used components |
| `editor-members` | `R-SET-30` | Completion offers the settings the block does not hold, and hover gives type and presence |
| `editor-symbols` | `R-SET-31` | A settings block is no document symbol |
