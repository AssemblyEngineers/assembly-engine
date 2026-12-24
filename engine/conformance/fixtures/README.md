# Finding and running conformance cases

From the repository root, search for a requirement ID or case name.

```sh
git grep -n -w -e R-SHAPE-32 -e R-JSON-14 -e R-LSP-115 -- contracts engine/conformance/fixtures
```

Start with the matching `case.txt` or family README. The family layout tells you which files
provide input, which record expected results, and how to resolve any named base cases. Fixture
IDs are stable local keys for finding examples of the same behavior and linking cases to coverage
tables. A family can also use them as checked inputs. Keep a case's keys aligned with the coverage
it exercises.

Read the [language grammar](../../../contracts/language.ebnf) for syntax,
the [schemas](../../../contracts/schemas/) for data shapes, the
[sync protocol](../../../contracts/sync-protocol.openapi.yaml) for wire behavior, and the
[finding catalog](../../../contracts/findings.json) for diagnostics and their causes. The
[extension API](../../extension-api/src/main/java/) and
[authoring API](../../authoring-api/src/main/java/) document their Java contracts. Case files
pin concrete outcomes. Where a build check uses a separate reference model, that model checks
the fixture expectations and the conformance test exercises the Engine or CLI implementation.

## Member registration

In [`register-feature-types`](member-shapes/register-feature-types/), `case.txt` and the
[family table](member-shapes/README.md#cases) use `R-SHAPE-32` as a label.
`MemberShapesRegistrationConformanceTest` registers the declarations in `kinds.txt` and compares
the result with `findings.txt`. Read kind `f` for `AE8014 data_file_feature` and kinds `g` and
`h` for which refusal takes precedence. Kind `e` uses a data file as a member and registers
successfully. The finding catalog and the extension API's
[`Value`](../../extension-api/src/main/java/org/assemblyengine/extension/api/read/Value.java)
explain why a data file can be read as a member and which values a lowerer can publish.
This case's files and the contracts are enough to follow the checks.

## Canonical JSON

The [refusal table](canonical-json/README.md#refusals) links `R-JSON-14` to
[`keys-in-utf16-order`](canonical-json/refuse/keys-in-utf16-order/). The bytes in `input.hex`
are the input. The row's `canonical` stage is the expected refusal, since U+1F600 precedes
U+FF61 in the input and the reference reader requires ascending code point order. The row
and bytes explain this case on their own. The `canonicalJsonFixtures` task reads the
[ID list](../../../contracts/canonical-json.ids), matches table rows to case directories, and
checks the bytes and refusal stages with
[`ReferenceJson`](../../build-logic/src/main/java/org/assemblyengine/build/reference/ReferenceJson.java).

## Language server coverage

[`R-LSP-115`](../../../contracts/lsp.ids) leads to
[`format-canonical`](lsp/format-canonical/). Read `scenario.json` for the turns and the
base [`plan-directory/one-box`](plan-directory/one-box/) whose stored data the case borrows.
`site/` and `client.jsonl` supply the design and requests. `server.jsonl` records the expected
replies, including the formatting edit. The case and its base are enough to follow the
edit, which the fixture check computes from the language grammar.
Checking coverage takes the whole family. The `lspFixtures` task reads the citations in
`lsp/*/case.txt` and the `requirements` arrays in `lsp-lifetime/*.json` and checks that they
cover every ID in the inventory.

`R-LSP-191`. When the Java virtual machine fails on a thread the language server needs, as it does
when memory or the stack runs out, the server does not go on. It writes one line that names the
error to standard error, cut to 1,000 characters, and exits with status 3, without waiting for the
compiles and requests that are under way, or for more than a second for the line to be written. A
process that has no memory left at all may end without the line. Nothing more is answered or
published, so the connection closing is how the client is told. The same holds for any other Java
error that ends the publication of a compile, or a compile that no later change has replaced, such
as a failed assertion, which no request may be waiting to hear of. Such an error of a replaced
compile is dropped with it. [`machine-failure`](lsp-lifetime/machine-failure.json) traces it.

## Run the families locally

To find another family's runner, search for its directory name under the modules'
`src/conformance/` and `src/test/` directories. The test class's path identifies the module
and the source set for its `conformance` or `test` task.

Run these commands from `engine/` with Java 25. The Gradle build prepares the fixture tree
and any generated fixture jars.

```sh
./gradlew --daemon --max-workers=2 :engine:conformance --tests '*MemberShapes*'
./gradlew --daemon --max-workers=2 :canonical-json:conformance
./gradlew --daemon --max-workers=2 :lsp:conformance --tests '*LspRuntimeConformanceTest'
./gradlew --daemon --max-workers=2 :canonicalJsonFixtures :lspFixtures
```
