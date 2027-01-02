# Guide and validate fixtures

These conformance fixtures cover the two commands that someone uses while writing a design:
`ae guide`, which describes the language and the kinds of a world, and `ae validate`, which checks
the designs of an assembly. `contracts/guide.md` defines both. Every file here is exact bytes, so
`.gitattributes` turns off line-ending conversion for the directory.

## Layout

Every directory in `cases/` is a case, and its name says what it shows:

| Entry | Holds |
|---|---|
| `world.txt` | The worlds to lay over each other, one name per line; absent for an empty folder |
| `command.txt` | The arguments after `ae`, one per line |
| `stdout.txt` | Standard output, byte for byte, with `{version}` for the version of `ae`; absent when empty |
| `stderr.txt` | Standard error, byte for byte; absent when empty |
| `exit.txt` | The exit status |
| `findings.txt` | For a case without `--json`, the findings in order: code, cause, path or `-`, line:column or `-`; absent when there are none |

Every directory in `worlds/` is a layer of a world:

| Entry | Holds |
|---|---|
| `files/` | Files to copy into the folder of the world |
| `store.txt` | Stores of other fixtures to copy into `.ae-world/`, one path per line |

`plain` is a whole world with one clean design. The others add to it: one design each in
`unfinished`, `wrong-member`, `misspelled` and `crossing`, an extension in `extension`, the same
extension without its file in `extension-missing`, a lock that is not JSON in `broken-lock`, and a
stored snapshot with its block list in `stores`.

## Verification

From `engine/`, run `./gradlew :cli:conformance --tests '*GuideConformanceTest'`. Every case must
leave the files of its folder as they were and open no connection. The text names no cause, so the
test reads the findings from the events of the same command. To verify an expected output, compare
its findings with the named entries in `contracts/findings.json`, and its kinds and members with
the language reference and the declarations of the extension.
