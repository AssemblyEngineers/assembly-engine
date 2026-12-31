# read-dependency

A cascade with both stored files selected: `bust` cannot read `floor`, and `echo` reads `bust`, so `echo` cannot be lowered either. The second finding points at the first as its root cause.

## Context

- Stored files selected: both
- Snapshot: loaded bda553f6
- Registry: loaded 9e134178
- Checks: components passed, source passed, references problems, registry passed, world problems

## Source

`hall.ae`

```
shadow bust {
  mode = 0
  on = floor
}

shadow echo {
  mode = 0
  on = bust
}

cells floor {
  box = {
    min = [0, 0, 0]
    max = [15, 0, 15]
  }
  block = "minecraft:stone"
}
```

## Diagnostics

### AE3003 unknown_read at `hall.ae` 1:8 (error, source)

Before: bust cannot be lowered: unknown_read: no extension element is named floor, so correct the name or declare it

After:

> `bust` cannot read `floor` through `on`: `shadow` reads the `shapes:body` facet of the element `on` names, and `floor` is a `cells` block, which is not an extension element and publishes no facets or features.
> No element of the assembly can be read through `on`. Declare an element of an extension kind and name it in `on`.

Facts:

- element = bust
- kind = shadow
- component = fixture.shapes
- member = on
- target = floor
- requires = the shapes:body facet
- candidates = 

Next steps:

1. No element of the assembly can be read through `on`. Declare an element of an extension kind and name it in `on`.

Related:

- `hall.ae` 3:8: `on` names `floor` here.
- `hall.ae` 11:7: `floor` is declared here as `cells floor`.

Details:

- ae plan calls the lowerer of each extension element's kind to turn the element into forms, then resolves each element in dependency order into the cells it sets. An element that cannot be resolved gets this finding, sets no cell, and the plan blocks, while every other element is still resolved and planned. refused is a lowerer that threw a LoweringRefusal. When the refusal was made with a message, the finding's message has it after the cause, in place of the final full stop, as a rule's text is in the message of AE4360. foreign role, duplicate mark, duplicate slot, undeclared feature, duplicate feature, feature type and missing feature are the causes of a lowerer that returned output that breaks the extension contract, each naming the rule it broke. foreign role is a part whose role the kind's component did not register. duplicate mark is two marks of one name, and duplicate slot two slots of one name. malformed resource id is a part whose block id is not a resource location of at most 256 characters, and malformed property a part whose block sets a property whose name or value is not 1 to 64 lowercase letters, digits and underscores, whether or not the part wins a cell. invalid payload is a part whose payload text is not a compound of the payload text grammar or breaks a limit of it, such as a name given twice, a number out of the range of its type, a list of several tag types, nesting deeper than 32, a string longer than a payload can hold or a surrogate with no partner, or whose planned payload is charged more than the bound a client's reader allows. A block id with an unpaired surrogate is malformed resource id wherever a form holds it: in a part, in over of a GuardedSolid, passes of Columns or of a ground anchor, blocks of a Removal, or a feature whose value is a resource id. malformed tag is a part whose tag holds an unpaired surrogate. malformed report is a report with a key or a string that holds one. A report is made after composition, so that element keeps its cells, the report's file holds no member for it and the plan blocks. Of the rules one form breaks, foreign role comes first, then duplicate slot, malformed resource id, malformed property, invalid payload and malformed tag. undeclared feature is a feature the kind does not declare, duplicate feature a feature published twice, feature type a feature with a value of another type than the kind declares, and missing feature a declared feature not published at all. When the output breaks several rules, the cause is that of the rule broken by the earliest form. terminal outside and terminal inward are the causes of a lowerer that returned a Form.Terminal that breaks the extension contract. terminal outside is a terminal whose position is not a cell the element's forms set, and terminal inward one whose seam cell, the cell one step from its position toward its facing, is a cell they set. The cells are those of the forms as the lowerer returned them, before an owns block drops the roles it does not list and before the assembly's bounds, so no owns block can cause either cause, and the bounds only through the ground that a Columns or a Removal reads inside them. The first terminal in the list that breaks a rule names the cause, terminal outside for one that breaks both, and the two come after every other cause: an element that gets another cause of this finding, or a cause of its resolution, keeps that cause alone. unfit path is a sweep whose path is walked, one face at a time, since it rounds a corner with an arc or its lowerer makes it walked, and whose corners, once its anchors are resolved, describe a line that cannot be laid: corners at more than one height, a corner, a radius or a section's across farther than 33554432 cells from 0, a corner given twice in a row, a corner that turns straight back or so nearly back that its arc cannot be worked out, arcs that need more of a leg than its length, a section on the inside of a sharp turn whose line would reach past the far end of a leg, or a line that runs back along itself over more cells than the radius of its turn and its section's across allow. inverted run is a sweep with a section whose bottom is above its top, in its profile or in one of its keys, and unknown section a sweep with a slot that follows, or a brace that ends on, a section name that no section of its profile or keys has. unknown anchor is a named anchor whose element is no extension element of the assembly or publishes no mark of that name. unknown slot is a part element whose on names no extension element of the assembly, or one whose sweeps have no slot of the name its slot holds. no ground is a ground anchor whose read passes the lowest y of the stored snapshot without finding ground, and unknown ground a ground read that reaches a cell with no content first, such as one in a chunk the snapshot did not read. undeclared direction is a turned stamp, or a sweep with a brace instance that does not face east, with a part whose block has a directional property that no rule turns, or with a part that has a payload text, which is never turned. unseen ground is a ground read that reaches a cell another element changes from ground to not ground or back, when this element does not depend on that element, so the ground the read found is not the ground the plan leaves. unknown read is a read of a feature, of cells or of a digest, through a member that names an element, whose element is no extension element of the assembly or, for a feature, does not publish it. The finding's message has after the cause the first such name, or the name and the feature it does not publish. An editor lists the elements that could be named instead in the candidates fact of the diagnostic, at most 20 of them: first those whose names are close to the written one, closest first, then the others in code point order, and when some are left out the candidatesOmitted fact gives their number. unsettled facet is a read of another element's cells that were not settled when the element was lowered: that element's cells came out differently once resolved, or could not be worked out before. composed chain is a read of the composition across elements through an element that reads a composed facet itself, which is lowered after the elements that read none and so has no composition to read when the reader is lowered, and composed unsettled a read of that composition whose cells came out differently once every element was lowered, because an element lowered after the composition was read took or gave up a cell that the element read was awarded. cycle is an element in a loop of dependencies, and dependency an element that depends on one with this finding or with a finding of AE3510, or whose lowerer read through an optional element member that the design left out. A lowerer that fails any other way ends the plan without publishing it, unless it made such a read first, which refuses its element whatever else it does. The finding is placed at the element's name.

### AE3003 dependency at `hall.ae` 6:8 (error, source)

Before: echo cannot be lowered: dependency.

After:

> `echo` cannot be lowered because it reads `bust`, which cannot be lowered itself (a required element cannot be read). This is a consequence: fix `bust` and this finding clears with it.
> Fix the finding on `bust` first.

Facts:

- element = echo
- kind = shadow
- component = fixture.shapes
- depends_on = bust

Next steps:

1. Fix the finding on `bust` first.

Related:

- `hall.ae` 1:8: This is the root cause: bust cannot be lowered: unknown_read: no extension element is named floor, so correct the name or declare it

Root cause: AE3003 unknown_read

Details:

- ae plan calls the lowerer of each extension element's kind to turn the element into forms, then resolves each element in dependency order into the cells it sets. An element that cannot be resolved gets this finding, sets no cell, and the plan blocks, while every other element is still resolved and planned. refused is a lowerer that threw a LoweringRefusal. When the refusal was made with a message, the finding's message has it after the cause, in place of the final full stop, as a rule's text is in the message of AE4360. foreign role, duplicate mark, duplicate slot, undeclared feature, duplicate feature, feature type and missing feature are the causes of a lowerer that returned output that breaks the extension contract, each naming the rule it broke. foreign role is a part whose role the kind's component did not register. duplicate mark is two marks of one name, and duplicate slot two slots of one name. malformed resource id is a part whose block id is not a resource location of at most 256 characters, and malformed property a part whose block sets a property whose name or value is not 1 to 64 lowercase letters, digits and underscores, whether or not the part wins a cell. invalid payload is a part whose payload text is not a compound of the payload text grammar or breaks a limit of it, such as a name given twice, a number out of the range of its type, a list of several tag types, nesting deeper than 32, a string longer than a payload can hold or a surrogate with no partner, or whose planned payload is charged more than the bound a client's reader allows. A block id with an unpaired surrogate is malformed resource id wherever a form holds it: in a part, in over of a GuardedSolid, passes of Columns or of a ground anchor, blocks of a Removal, or a feature whose value is a resource id. malformed tag is a part whose tag holds an unpaired surrogate. malformed report is a report with a key or a string that holds one. A report is made after composition, so that element keeps its cells, the report's file holds no member for it and the plan blocks. Of the rules one form breaks, foreign role comes first, then duplicate slot, malformed resource id, malformed property, invalid payload and malformed tag. undeclared feature is a feature the kind does not declare, duplicate feature a feature published twice, feature type a feature with a value of another type than the kind declares, and missing feature a declared feature not published at all. When the output breaks several rules, the cause is that of the rule broken by the earliest form. terminal outside and terminal inward are the causes of a lowerer that returned a Form.Terminal that breaks the extension contract. terminal outside is a terminal whose position is not a cell the element's forms set, and terminal inward one whose seam cell, the cell one step from its position toward its facing, is a cell they set. The cells are those of the forms as the lowerer returned them, before an owns block drops the roles it does not list and before the assembly's bounds, so no owns block can cause either cause, and the bounds only through the ground that a Columns or a Removal reads inside them. The first terminal in the list that breaks a rule names the cause, terminal outside for one that breaks both, and the two come after every other cause: an element that gets another cause of this finding, or a cause of its resolution, keeps that cause alone. unfit path is a sweep whose path is walked, one face at a time, since it rounds a corner with an arc or its lowerer makes it walked, and whose corners, once its anchors are resolved, describe a line that cannot be laid: corners at more than one height, a corner, a radius or a section's across farther than 33554432 cells from 0, a corner given twice in a row, a corner that turns straight back or so nearly back that its arc cannot be worked out, arcs that need more of a leg than its length, a section on the inside of a sharp turn whose line would reach past the far end of a leg, or a line that runs back along itself over more cells than the radius of its turn and its section's across allow. inverted run is a sweep with a section whose bottom is above its top, in its profile or in one of its keys, and unknown section a sweep with a slot that follows, or a brace that ends on, a section name that no section of its profile or keys has. unknown anchor is a named anchor whose element is no extension element of the assembly or publishes no mark of that name. unknown slot is a part element whose on names no extension element of the assembly, or one whose sweeps have no slot of the name its slot holds. no ground is a ground anchor whose read passes the lowest y of the stored snapshot without finding ground, and unknown ground a ground read that reaches a cell with no content first, such as one in a chunk the snapshot did not read. undeclared direction is a turned stamp, or a sweep with a brace instance that does not face east, with a part whose block has a directional property that no rule turns, or with a part that has a payload text, which is never turned. unseen ground is a ground read that reaches a cell another element changes from ground to not ground or back, when this element does not depend on that element, so the ground the read found is not the ground the plan leaves. unknown read is a read of a feature, of cells or of a digest, through a member that names an element, whose element is no extension element of the assembly or, for a feature, does not publish it. The finding's message has after the cause the first such name, or the name and the feature it does not publish. An editor lists the elements that could be named instead in the candidates fact of the diagnostic, at most 20 of them: first those whose names are close to the written one, closest first, then the others in code point order, and when some are left out the candidatesOmitted fact gives their number. unsettled facet is a read of another element's cells that were not settled when the element was lowered: that element's cells came out differently once resolved, or could not be worked out before. composed chain is a read of the composition across elements through an element that reads a composed facet itself, which is lowered after the elements that read none and so has no composition to read when the reader is lowered, and composed unsettled a read of that composition whose cells came out differently once every element was lowered, because an element lowered after the composition was read took or gave up a cell that the element read was awarded. cycle is an element in a loop of dependencies, and dependency an element that depends on one with this finding or with a finding of AE3510, or whose lowerer read through an optional element member that the design left out. A lowerer that fails any other way ends the plan without publishing it, unless it made such a read first, which refuses its element whatever else it does. The finding is placed at the element's name.
