# unknown-snapshot

The selected snapshot names no stored file. The input problem is reported once, the world checks are unavailable, and the source checks still run and pass.

## Context

- Stored files selected: unknown-snapshot
- Snapshot: unusable (unknown, selector ffff)
- Registry: loaded 0fd2c7ae
- Checks: components passed, source passed, references passed, registry passed, world unavailable (needs snapshot)

## Source

`floor.ae`

```
cells floor {
  box = {
    min = [0, 0, 0]
    max = [15, 0, 15]
  }
  block = "minecraft:stone"
}
```

## Diagnostics

### AE8003 unknown at `world.ae` 1:1 (error, input)

Before: The stored file ffff cannot be used: unknown.

After:

> No stored snapshot has a digest that starts with `ffff`.
> Select a stored snapshot the world has, or fetch one with `ae fetch snapshot` (see `ae fetch --help`).

Facts:

- input = snapshot
- selector = ffff

Next steps:

1. Select a stored snapshot the world has, or fetch one with `ae fetch snapshot` (see `ae fetch --help`).

Details:

- The checks that need it, lowering, composition, physical checks and planning, did not run; the design files were still read, bound and checked.
- ae plan reads only the files ae fetch stored in .ae-world/snapshots and .ae-world/registry, and reads each with the snapshot store's rules. unknown and ambiguous are a hash that names no file or several. not_canonical, misnamed, invalid_members and invalid_chunks are a stored file the reader refuses at the stage of that name. other_dimension is a stored snapshot of a dimension other than the assembly's: it gives the assembly's cells no content, so for a design that compiles the plan is still published, with no cells, and blocks. The other causes refuse the plan. ae check and ae index diff answer not checked with the finding ae plan raises for the --snapshot they are given, and ae index accept-drift refuses with it. ae query raises unknown and ambiguous for the --snapshot it is given, and the causes of a stored snapshot the reader refuses, but never other_dimension, since it has no assembly dimension to compare. The scene request ae/scene/tiles reads the stored snapshot its snapshot parameter names by the same rules and refuses with the same finding, and a snapshot parameter that is not a hash or a prefix of one names no file. It reads the stored registry dump its registry parameter names the same way, after the snapshot and before the asset archive, and a registry parameter that is not a hash or a prefix of one names no file. The finding names the hash by its digits as the command line or the request gave them, without any sha256:, and its place is the file when there is one.
