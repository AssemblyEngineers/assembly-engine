# Transitive requires fixtures

These conformance fixtures cover transitive requirements. A case is a site directory
laid out as in `engine/conformance/fixtures/components/`, with the closure of each component, the
class lookups the case exercises and the outcome of loading it. Every file here is exact bytes, so
`.gitattributes` turns off line-ending conversion for the directory.

## Layout

Every directory is a case. A case holds:

| Entry | Holds |
|---|---|
| `case.txt` | What the case shows, citing the requirements it verifies |
| `ae.lock` | The lock |
| `.ae/components/<digest>.jar` | The jar of each locked component |
| `sources/<component id>/` | The Java source of the classes in that component's jar, which a load never reads |
| `stubs/<component id>/` | The Java source of classes that component's classes name and another component's jar holds, which they are compiled against so that no component's sources depend on the order the tool compiles the others in. No jar gets them |
| `closure.txt` | For a case that loads, one line for each locked component in code point order of its id: the id, a space, and the ids of its closure in code point order separated by commas, or `-` for an empty closure |
| `lookups.txt` | For a case that loads, one line for each class lookup, in code point order of the requesting id and then of the class: the requesting component's id, the binary name of the class, the id of the component whose class loader defines it or `missing`, and the name of the element kind the requesting component registers once the lookup resolves or `-` for a lookup that does not |
| `registrations.txt` | For a case whose lookups all resolve, the registrations of the load in the order of `R-COMP-46`: the element kind's name and the component id, as in the components fixtures |
| `thrown.txt` | For a case with a lookup that is `missing`, the throwables in the chain of causes, the thrown one first |
| `findings.txt` | For a case the lock refuses, the findings of the load as in the components fixtures |

A case holds `findings.txt` and nothing of `closure.txt`, `lookups.txt`, `registrations.txt` and
`thrown.txt`, or it holds `closure.txt`, `lookups.txt` and exactly one of `registrations.txt` and
`thrown.txt`. A case with a `missing` lookup has that one lookup, since the first one ends the
load.

A lookup is a class the requesting component's classes name. The result is the requesting
component's own id for a class its own jar holds, the id of the component in its closure that
holds the class when that component exports the package of the class, and `missing` otherwise. The
requesting component's source names the class by its binary name. A component registers the kind
once the lookup resolves, so the registrations are the found lookups' kinds.

## Jars

The jars are made as the jars of the components fixtures are: stored entries dated 1980-01-01 00:00,
and each class entry the output of `javac --release 25 -g:none` for the source under `sources/`,
compiled against the API, the components the component's `component.json` requires and the case's
`stubs/`. In a case with findings, each class entry of a jar that is not refused before `R-COMP-60`
has the major version 65535, and the jar of a component refused by `R-COMP-17` holds empty class
entries. The test build materializes every source-reproducible jar from those inputs. Compilation dependencies are
explicit source-unit edges, independent of runtime `requires`. The chain's transport unit names
the infrastructure unit for `Link` and its separate stub unit for `Grade`. Cases with cyclic
runtime dependencies use separate stubs, so their compilation graph remains acyclic.

## The check

The `transitiveRequiresFixtures` task checks each case with a reader of its
own:

- it reads the lock and the jars with the components check's reader, and a case whose lock that
  reader refuses lists exactly those findings in `findings.txt`;
- it takes each component's `requires` and `exports` from the `component.json` of its jar and
  works out the closure of each component by walking `requires` with a visited set, so a cycle
  ends, and compares it with `closure.txt`. A walk that takes more steps than the lock has
  `requires` members fails the check, so a wrong walk cannot hang it;
- it works out the result of each lookup from the package of the
  class and the jars that hold a class in it, and compares it with `lookups.txt`;
- a case with no `missing` lookup lists exactly the registrations of its lookups in
  `registrations.txt`, and a case with one has the expected `thrown.txt`;
- the source of the requesting component names each lookup's class;
- a case cites only requirements it exercises, and `case.txt` cites those of its row.

## Cases

| Case | Shows | Requirements |
|---|---|---|
| `chain` | `fixture.transport` requires `fixture.infrastructure`, which requires `fixture.earthworks`. `fixture.transport` reaches `Grade`, which `fixture.earthworks` exports and `fixture.infrastructure` does not mention, and `Link`, which `fixture.infrastructure` exports. `fixture.infrastructure` reaches `Grade` directly | `R-REQUIRES-1`, `R-REQUIRES-2`, `R-REQUIRES-4` |
| `chain-not-exported` | The same chain. `fixture.transport` names `Spoil` with a class literal. `fixture.earthworks` is in its closure and holds `Spoil` in a package it does not export, so the literal throws a `NoClassDefFoundError`. `Spoil` is compiled from a stub that no jar holds | `R-REQUIRES-1`, `R-REQUIRES-3`, `R-REQUIRES-4` |
| `cycle` | `fixture.north` and `fixture.south` require each other and each reaches the other's export. `fixture.outer` requires `fixture.north` only and reaches the export of `fixture.south` through the cycle. No component is in its own closure and the load finishes | `R-REQUIRES-1`, `R-REQUIRES-2`, `R-REQUIRES-5` |
| `diamond` | `fixture.apex` requires `fixture.left` and `fixture.right`, which both require `fixture.base`. `fixture.base` is in the closure of `fixture.apex` once, and all three components get `Grade` from its class loader. `fixture.left` and `fixture.right` each export a method that gives `Grade` as they get it, and `fixture.apex` registers the kind of each only when its own `Grade` is the class that method gives, so a copy of `fixture.base`'s classes for each chain leaves a kind unregistered. The comparison names no member, so the jars stay within the API | `R-REQUIRES-1`, `R-REQUIRES-2`, `R-REQUIRES-6` |
| `long-chain` | `fixture.transport` requires `fixture.infrastructure`, which requires `fixture.earthworks`, which requires `fixture.bedrock`. `fixture.transport` reaches `Footing`, which `fixture.bedrock` exports, three steps of `requires` away, so a closure that takes the `requires` and their `requires` only does not hold it | `R-REQUIRES-1`, `R-REQUIRES-2`, `R-REQUIRES-4` |
| `outside-closure` | `fixture.infrastructure` requires `fixture.earthworks`, which does not require it. `fixture.earthworks` names `Link`, which `fixture.infrastructure` exports, with a class literal. The two are joined in the lock, but `fixture.infrastructure` is not in the closure of `fixture.earthworks`, so the literal throws a `NoClassDefFoundError`. A closure of every other component of the lock, or of `requires` taken as undirected edges, finds `Link` | `R-REQUIRES-1`, `R-REQUIRES-3` |
| `cycle-three` | `fixture.bay` requires `fixture.cove`, which requires `fixture.dock`, which requires `fixture.bay`. Each names the export of the member two steps ahead of it along `requires`, so each reaches a component its own `requires` do not name. A walk that reuses the closure it has half taken of a component already in progress gives one member a closure that lacks the next | `R-REQUIRES-1`, `R-REQUIRES-2`, `R-REQUIRES-4`, `R-REQUIRES-5` |
| `missing-deep` | `fixture.transport` requires `fixture.infrastructure`, which requires `fixture.earthworks`, which requires `fixture.ghost`, an id the lock does not name. The one finding is at the jar of `fixture.earthworks`, which holds empty class entries | `R-REQUIRES-7` |
| `closure-escape` | `fixture.user` requires `fixture.relay`, which requires `fixture.helper`, whose `Classes` gives the class of an object through `getClass`. `fixture.user` calls `Class.getClassLoader` on it. The one finding, `unlisted_member`, is at the jar of `fixture.user`, and the components it reaches through its closure have none | `R-REQUIRES-8` |
| `scan-deep` | `fixture.user` requires `fixture.relay`, which requires `fixture.helper`, whose `Loaders` calls `Class.getClassLoader`. `fixture.user` names `Loaders` with a class literal. The one finding, `unlisted_member`, is at the jar of `fixture.helper`, which holds the class, and `fixture.user` and `fixture.relay`, which reach it through their closures, have none | `R-REQUIRES-8` |
