# Local names fixtures

These fixtures cover members of type `NAME`: the names an element gives things of its own, such as
the guides, braces and slots of a structure type. A local name is a bare word, spelled as an
element's name is, but it names no element. It means something only inside the element that
defines it.

## Declaring names

A member or a record field of type `NAME` declares a scope and a use. The scope is a word its kind
chooses for one sort of thing, such as `guide`. The use says what a value does in that scope.

| Use | Java declaration | What a value does |
|---|---|---|
| `defines` | `Member.definesName(name, scope)` | Gives a thing its name |
| `refers` | `Member.refersToName(name, scope)` | Names a thing the same element defines |
| `open` | `Member.openName(name, scope)` | Names a thing the design files do not define, such as a role of whichever kit a structure uses |

`Member.names()` holds the scope and the use as a `Member.LocalNames`, and is empty for a member of
any other type. Each declaration is required, and `Member.optional(Member)` makes it optional.

The Engine checks `refers` against `defines`, since both are written in one element. It cannot check
an `open` name. What a part name means depends on the kit, and each structure picks its own kit, so
the same type can be right with one kit and wrong with another. The solver that reads both reports
the miss.

## Rules

| Rule | Text |
|---|---|
| `R-NAMES-1` | An element kind and a part kind may declare `NAME` members and `NAME` fields of a records member. |
| `R-NAMES-2` | A group of settings may not. A `NAME` setting is refused with `AE8016` `name_setting`, and a `NAME` field of a setting with `AE8014` `field_type`. |
| `R-NAMES-3` | A feature may not be a `NAME`. It is refused with `AE8014` `name_feature`, checked after `integers_feature`. |
| `R-NAMES-4` | A kind with a `refers` in a scope that none of its members and fields `defines` is refused with `AE8014` `undefined_scope`, checked once every member and field is declared as the other rules of `AE8014` want it, and before the defaults and presentation of members, which are checked when registration ends. An `open` scope needs no definition. |
| `R-NAMES-5` | A value is one word. A string is `AE2004` `quoted_word` or `wrong_type`, and any other value is `wrong_type`, as for a member of type `ELEMENT`. |
| `R-NAMES-6` | Each scope of each element is separate. One word may be defined in two scopes, and in two elements, and may be the name of an element. |
| `R-NAMES-7` | A `refers` value that its scope does not define in the same element is `AE2520` `undefined_name` at the value. Order does not matter: a name may be used before the record that defines it. |
| `R-NAMES-8` | A name defined more than once in a scope of an element is `AE2520` `duplicate_name` at each definition. A `refers` value of that name gets no finding. |
| `R-NAMES-9` | An `open` value is never looked up, so it never gets `AE2520`. |
| `R-NAMES-10` | `AE2520` is raised only for an element whose members gave no other binding finding, since a value that was refused may be the missing definition. |
| `R-NAMES-11` | A `NAME` value is not a reference to an element. It adds no dependency or read, nothing waits on it, and a solve does not take in an element of that name. It is part of its own element's digest, as every value is. |
| `R-NAMES-12` | `Element.name(Name)` and `RecordValue.name(Name)` give the word as a `Name`, in a lowerer and in a solver. They fail for a member of another type and for an absent one as `integer(Name)` does. |
| `R-NAMES-13` | In the value of a `refers`, completion offers the names the element defines in the scope. In a `defines` or `open` value it offers nothing. |
| `R-NAMES-14` | Definition goes from a `refers` value to the word that defines it, and gives nothing when no word or several do. References gives every `refers` value of the name in the scope of that element, in order of place, with the definition when it is asked for. Neither gives anything on an `open` value or counts one. |
| `R-NAMES-15` | Rename changes the definition and every `refers` value of the name in that scope of that element, and nothing else. It is offered on a `defines` or a `refers` value whose name is defined exactly once. A value written as a string is not a name, so rename leaves it as it is and does not count it among the names of the element. `AE2004` is reported there. |
| `R-NAMES-16` | Rename is refused for a new name that is not a name, and for one the scope already holds, defined or referred to, since the two names would become one. It is not offered on an `open` value, whose thing is defined elsewhere, or on an element's own name, since a renamed element is a new element and releases the cells the old one wrote. |
| `R-NAMES-17` | Hover on a member or a field of type `NAME` gives its scope and use. Hover on a value gives the scope and, for a `defines` or `refers` value, the place of the definition. |
| `R-NAMES-18` | `ae/workspace/members` describes a `NAME` member or field with a `names` object holding `scope` and `use`, and gives its value as a string. Printing accepts a string that is a name and refuses any other value as invalid. It does not look the name up. |
| `R-NAMES-19` | Rename is not offered, and is refused, in a design file that does not parse, since the values of the name cannot all be found. It is also not offered, and is refused, in a file of a locked library, whose lock entry holds the digest of its files. |
| `R-NAMES-20` | The message for a value of another type asks for a name of this element at a `defines` or `refers` member, and only for a name at an `open` one. Hover on the member says the same. |

A list of names has no type of its own. Use a records member with one `NAME` field.

## Layout

`base/kinds.txt` declares the kinds a design case uses. Every other directory is a case.

| Entry | Holds |
|---|---|
| `case.txt` | What the case shows, citing the rules it verifies |
| `design.ae` | The design file, which the grammar accepts. A case without it is a registration case |
| `kinds.txt` | The kinds a registration case registers, or `group <name>` and its settings |
| `findings.txt` | The findings, one to a line, absent when there are none |
| `reads.txt` | Reads a lowerer makes, one `element \| call \| answer` to a line, in the calls of the [member shapes fixtures](../member-shapes/README.md#layout) with `name(member)` added. The same calls hold for a solver |
| `editor.txt` | What the editor offers, one `query \| answer` to a line |
| `members.json` | The descriptors `ae/workspace/members` gives the members of the first block, without their ranges, by member name |

Lines of `kinds.txt` are those of the [member shapes fixtures](../member-shapes/README.md#layout),
with the type `NAME`, whose line ends in its use and its scope:
`field braces from NAME required refers guide`.

A line of `findings.txt` for a design is `code cause name line:column`, where the name is the local
name for `AE2520` and the member for `AE2004`. For a registration case it is `code cause name`, where
the name is the kind's or the group's.

A place is `line:column`, both counted from 1. The queries of `editor.txt` are:

| Query | Answer |
|---|---|
| `completion <place>` | The items as `label/kind/detail` in code point order. A local name has kind 6, and its scope as detail |
| `definition <place>` | The place of the defining word, or `-` |
| `references <place>` | The places of the references without the definition, or `-` |
| `references+ <place>` | The same with the definition |
| `prepare <place>` | The place and text of the word a rename would change, or `-` when rename is not offered |
| `rename <place> <new name>` | The places changed, or `refused` |
| `hover <member>` or `hover <member>.<field>` | `type=NAME presence=<required\|optional> names=<use>:<scope>` |

## Cases

| Case | Rules |
|---|---|
| `bind-defined` | `R-NAMES-1`, `R-NAMES-5`, `R-NAMES-6`, `R-NAMES-7`, `R-NAMES-9` |
| `bind-duplicate` | `R-NAMES-8` |
| `bind-element-name` | `R-NAMES-6`, `R-NAMES-11` |
| `bind-later-element` | `R-NAMES-10` |
| `bind-not-a-word` | `R-NAMES-5`, `R-NAMES-10` |
| `bind-other-element` | `R-NAMES-6`, `R-NAMES-7` |
| `bind-top-level` | `R-NAMES-6`, `R-NAMES-7`, `R-NAMES-8`, `R-NAMES-9` |
| `bind-undefined` | `R-NAMES-7`, `R-NAMES-9` |
| `editor` | `R-NAMES-13`, `R-NAMES-14`, `R-NAMES-15`, `R-NAMES-16`, `R-NAMES-17` |
| `editor-top-level` | `R-NAMES-13`, `R-NAMES-14`, `R-NAMES-15`, `R-NAMES-16` |
| `reads` | `R-NAMES-12`, `R-NAMES-18` |
| `register-accepted` | `R-NAMES-1`, `R-NAMES-4` |
| `register-feature` | `R-NAMES-3` |
| `register-order` | `R-NAMES-3`, `R-NAMES-4` |
| `register-scope` | `R-NAMES-4` |
| `register-setting` | `R-NAMES-2` |
| `register-setting-field` | `R-NAMES-2` |
