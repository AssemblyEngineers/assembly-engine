# Protections that let elements through

A `protection` is a box no plan may write. Its optional `allows` member names the elements that may
write there, so a tunnel can be guarded against every later build and still be planned itself:

```
protection north_bore {
  box = {
    min = [0, 40, 0]
    max = [80, 52, 14]
  }
  allows = [north_tunnel, north_road]
}
```

## Rules

- `allows` is a list of element names, written as a member that names elements is. An empty list is
  `AE2490` `no_names`, and a name it already holds is `duplicate_name`. [R-ALLOW-1]
- Each name must be the name of a `cells` element or an extension element of the site, in any design
  file or library file the site reads. Otherwise the site does not bind: `AE2490` `unknown_element`
  names the protection and is placed at the name in the list. [R-ALLOW-2]
- An element that `allows` names is planned as if the protection were not there. Any other element
  whose cells meet the box is `AE5001` `protected` and held out of the plan, as it is for a
  protection without the member. What a named element carries, requires or is composed with is not let
  through with it. [R-ALLOW-3]
- An element is held out when any protection that holds one of its cells does not name it.
  [R-ALLOW-4]
- Two protections that both have `allows` may share cells. A protection without `allows` still may
  not share a cell with any other protection (`AE3002`). [R-ALLOW-5]
- `.ae/protections.json` holds the boxes of the protections without `allows` only, so `ae apply`
  neither checks a plan against the others nor publishes them. A server cannot tell which element a
  cell belongs to, and would refuse the named element's own cells. [R-ALLOW-6]
- Editors complete, explain, format, and go to the definition of the names in `allows` as they do
  for a member of an extension element that names elements. [R-ALLOW-7]

A protection with `allows` therefore binds the plans of its own site. A plan made before the
protection was added can still be applied, and another site on the same server is not bound by it.
A plan made before a protection gained `allows` can also write in its box, even for an element the
member does not name, once `ae plan` has written `.ae/protections.json` without the box: `ae apply`
then neither publishes nor checks it. A box that must bind such plans or other sites needs a
protection without the member.

Because of `R-ALLOW-2`, a site stops binding when an element is deleted and a protection still names
it. The finding is what tells the author that the protection was left behind.

## Solved files

- `Problem.protections()` gives the boxes of the protections that would hold the target out, which
  leaves out each one that names the target in `allows`. The order is unchanged. [R-ALLOW-8]
- A solve that called `Problem.protections()` records the rows `[name, box]` of the protections it
  was given as `protections` in its context, an empty list when there were none. A solve that did not
  call it writes a context without the field. [R-ALLOW-9]
- A solved file whose context has `protections` is stale when the rows that `R-ALLOW-9` would record
  for its element now are not equal to the recorded ones. One without the field is never stale
  because of a protection. [R-ALLOW-10]
- A file written before the field could be left out is read by the same rule, so it goes stale as it
  did before, whether or not its solver had asked. [R-ALLOW-11]
- A call that the solver catches a failure around, or whose answer it ignores, counts as a call.
  [R-ALLOW-12]

The [new element question](new-element.md) gives every protection of the site, with its own
recorded answer. [R-ALLOW-14 to R-ALLOW-16]

## Settings

`ae/workspace/settings` lists the box of every protection, those with `allows` too, with `min` and
`max` only. A preview built on the list can say that an element is stopped where a plan would let it
through, and never the reverse. [R-ALLOW-13]

## Cases

`LanguageConformanceTest` runs the cases under `language/`, and `PlanConformanceTest` runs the
case under `plan/`.

| Case | Rules | What it shows |
|---|---|---|
| [`protections-allows`](../language/protections-allows/) | `R-ALLOW-1`, `R-ALLOW-2`, `R-ALLOW-5`, `R-ALLOW-7` | A `cells` element and an extension element named, two such boxes sharing cells, and `allows` formatted |
| [`bind-protection-allows`](../language/bind-protection-allows/) | `R-ALLOW-1`, `R-ALLOW-2` | Each cause of `AE2490` and where it is placed |
| [`form-overlapping-protections-allows`](../language/form-overlapping-protections-allows/) | `R-ALLOW-5` | A box without `allows` shares cells with one that has it. [`form-overlapping-protections`](../language/form-overlapping-protections/) is the pair without |
| [`protection-allows`](../plan/protection-allows/) | `R-ALLOW-3` to `R-ALLOW-6` | One element let through a box that stops another, one element named by only one of the two boxes that hold it, and the protections file |

`ProtectionExceptionsConformanceTest` reads [`cases.jsonl`](cases.jsonl). Each row gives the
protections of a site as `[name, [min, max], allows]`, with `null` for a block without the member,
and judges a solved file of the element `current` against the `after` protections. A row with
`asked` also pins the context that a solve of the `before` protections writes. The field says
whether it asked for the target's boxes. A row with `newElement` set to true also asks for all
boxes. A row without `asked` holds the context of a file written when every context had
`protections`.

| Row | Rules | Outcome |
|---|---|---|
| `not-asked-protection-added` | `R-ALLOW-9`, `R-ALLOW-10` | Current |
| `asked-and-allowed` | `R-ALLOW-8`, `R-ALLOW-9`, `R-ALLOW-10` | Current |
| `asked-and-stopped` | `R-ALLOW-8`, `R-ALLOW-9`, `R-ALLOW-10` | Stale |
| `asked-allowance-leaves-the-others` | `R-ALLOW-8`, `R-ALLOW-10` | Current, and the context lists the other box alone |
| `old-file-unchanged` | `R-ALLOW-10`, `R-ALLOW-11` | Current |
| `old-file-protection-added-that-allows` | `R-ALLOW-8`, `R-ALLOW-10`, `R-ALLOW-11` | Current |
| `old-file-protection-now-allows` | `R-ALLOW-8`, `R-ALLOW-10`, `R-ALLOW-11` | Stale |
| `new-element-empty` | `R-ALLOW-15`, `R-ALLOW-16` | Stale even when the added box allows the target |
| `new-element-allowance` | `R-ALLOW-14` to `R-ALLOW-16` | Current when only the allowance changes |
| `both-questions-allowance` | `R-ALLOW-15`, `R-ALLOW-16` | Stale because the target answer changes |

The rest is pinned by module tests, since it needs a running editor, solver or scripted server.

| Test | Rules |
|---|---|
| `ElementsEditorTest`, `ProtectionExplanationsTest` | `R-ALLOW-7` |
| `WorkerProblemTest` | `R-ALLOW-8`, `R-ALLOW-9`, `R-ALLOW-12`, `R-ALLOW-14`, `R-ALLOW-15` |
| `NewElementProtectionsConformanceTest` | `R-ALLOW-14` to `R-ALLOW-16` |
| `ApplyAllowedElementTest` | `R-ALLOW-6` |
| `ProtectionAllowancePlanningTest` | `R-ALLOW-3` for an element an extension composes |
| `SettingsProtectionsConformanceTest` | `R-ALLOW-10`, `R-ALLOW-13` |
