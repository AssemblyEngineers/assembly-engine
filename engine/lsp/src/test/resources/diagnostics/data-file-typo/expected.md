# data-file-typo

A data file member whose path has a typo; the file it was meant to name exists under `data/`.

## Context

- Stored files selected: none
- Snapshot: unselected
- Registry: unselected
- Checks: components passed, source problems, references blocked, registry unavailable (needs registry), world unavailable (needs snapshot, registry)

## Source

`data/tablet.txt`

```
tablet
```

`reader.ae`

```
reader tablet {
  at = {
    min = [2, 0, 2]
    max = [3, 0, 2]
  }
  data = "tablte.txt"
}
```

## Diagnostics

### AE2340 missing at `reader.ae` 6:10 (error, source)

Before: The data file tablte.txt cannot be used: missing.

After:

> `data/tablte.txt` does not exist. Did you mean `tablet.txt`, which does?
> Use `tablet.txt`.

Facts:

- data_file = tablte.txt
- data_files = tablet.txt

Next steps:

1. Use `tablet.txt`.

Code actions:

- (preferred) Use `tablet.txt`: The element reads `data/tablet.txt`.

Details:

- A raw data member names a file whose bytes the lowerer reads and the model hash covers. malformed_path means the path is not made of Name segments with optional extensions. missing means the path does not identify a regular data file under the owning site or library's data directory. A directory, a link in the path, and the site's private data/stores namespace are not raw inputs. unreadable_kit means the file is a kit, a file whose name ends in .aekit, and has findings of its own, which are reported in the kit. The finding names the path as written and is placed at the opening quote of the member's string.
