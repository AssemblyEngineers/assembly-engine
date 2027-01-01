# Update fixtures

These fixtures cover the refusals of `ae update` that need no network: each case is one way `ae`
can be installed. [The contract](../../../../contracts/new-versions.md) has the full list of
refusals. `UpdateCommandTest` covers the others, which need an answer about the newest version.

| File | Holds |
|---|---|
| `case.txt` | What the case shows |
| `stdout.txt` | Standard output, byte for byte |
| `findings.txt` | The finding: code, cause, path or `-`, line:column or `-` |

From `engine/`, run `./gradlew :cli:conformance --tests '*UpdateConformanceTest'`.
