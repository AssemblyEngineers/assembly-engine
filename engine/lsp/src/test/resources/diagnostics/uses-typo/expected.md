# uses-typo

The site's `uses` names a component id with a typo; the lock locks the correctly spelled one.

## Context

- Stored files selected: none
- Snapshot: unselected
- Registry: unselected
- Checks: components passed, source problems, references blocked, registry unavailable (needs registry), world unavailable (needs snapshot, registry)

## Source

`site.ae`

```
site yard {
  language = 1
  dimension = "minecraft:overworld"
  bounds = {
    min = [0, -8, 0]
    max = [47, 15, 15]
  }
  uses = ["fixture.shape"]
}
```

## Diagnostics

### AE2006 not_locked at `site.ae` 8:11 (error, source)

Before: The site cannot use the component fixture.shape: not_locked.

After:

> The site uses `fixture.shape`, which `ae.lock` does not lock. Did you mean `fixture.shapes`, which it does?
> Use `fixture.shapes` instead of `fixture.shape`.

Facts:

- component = fixture.shape
- locked_components = fixture.shapes

Next steps:

1. Use `fixture.shapes` instead of `fixture.shape`.

Code actions:

- (preferred) Use `fixture.shapes` instead of `fixture.shape`: The site uses the locked component `fixture.shapes` and its kinds.

Details:

- The site block's uses names the components whose element kinds the design files may use. not_locked is a string that names no component ae.lock locks, so the site would depend on a component no fingerprint pins. duplicate is a component named twice in one uses, and the finding is placed at each string of that text.
