# Distribution fixtures

These conformance fixtures cover `ae component add` and `ae component remove`. A case gives the command line, the site it runs in, the files a fake host serves, its requests, standard output, standard error, exit status, finding lines and the files it writes. Every file here is exact bytes, so `.gitattributes` turns off line-ending conversion for the directory.

`engine/tools/DistributionFixtures.java` specifies the case files and signatures. The test build materializes the jars from the component jars of `transitive-requires` and the two block packs of `block-packs/shared-family`. Each sound copy has the zip file comment `assembly engine distribution fixture`. The jars of `fixture.kit` and `fixture.twin`, which carry libraries, are built from the files of `engine/conformance/jar-inputs/distribution/libraries/` by the recipes of `engine/conformance/jars.json`, each with that comment followed by its own name. The corruption cases keep the changes their rows specify, including wrong lengths, flipped bytes and bytes that are not a zip file. The index, signatures, locks and expected outputs retain their literal byte assertions.

## Keys

The signatures are made by three Ed25519 keys for the fixtures only. Each private key is the SHA-256 digest of a phrase in the tool, so anyone can sign as them and no machine trusts them unless its distribution file lists them. The base site's `distribution.json` lists the first key. The second key and the third, a key no case lists as a signer of the base index, are listed by the cases that need a different set of keys. They are not keys of the project, and no key of the project exists yet.

## Layout

`base/site/` is a site directory with an empty `ae.lock`. `base/config/` is a directory outside the site that holds a `distribution.json` whose address holds `{port}`, and a command names it as `{config}/distribution.json`. `base/served/` is the directory the fake host serves: `index.json`, `index.json.sig` and `components/<digest>.jar` for each jar. The base index lists, among others, `fixture.earthworks` with the versions 1.9.0, 1.10.0 and 1.2.0 in that order, `fixture.mislabeled`, which lists the jar of `fixture.bedrock`, `fixture.chests`, a block pack that declares a block another pack of the fixtures declares, and `fixture.broken`, whose bytes are not a zip file.

Every directory but `base` is a case. A case is a directory holding:

| Entry | Holds |
|---|---|
| `case.txt` | What the case shows, citing the requirements it verifies |
| `command.txt` | The arguments after `ae`, one per line |
| `site/` | Files laid over `base/site/` before the run; absent when the base is enough |
| `served/` | Files laid over `base/served/`, at the paths the fake host serves them; absent when the base is enough |
| `config/` | Files laid over `base/config/`; absent when the base is enough |
| `site-removed.txt` | Paths of `base/site/` the site does not have, one per line; absent when the base is enough |
| `removed.txt` | Paths of `base/served/` the fake host does not serve, one per line; it answers 404 |
| `statuses.txt` | Paths the fake host answers with a status and an empty body, each as the path, a space and the status, and for a redirect a space and a `Location` that points at a path the host serves |
| `hangs.txt` | Paths the fake host accepts a request for and never answers |
| `endless.txt` | Paths the fake host answers with the bytes of its file and then goes on sending without end |
| `closes.txt` | Lines of a path and a count: the fake host reads each of its first requests for the path, as many as the count, and closes the connection with no status line; it answers the later ones as it answers any path |
| `during.txt` and `during/` | Lines of a path and a site file: when the fake host receives a request for the path, the test replaces that file of the site with the one under `during/`, and the replaced file is what the run's site was from then on |
| `requests.txt` | The requests the fake host must receive, in order, each as `GET` and the path; absent when the command must send none |
| `stdout.txt` | Standard output, byte for byte; absent when empty |
| `stderr.txt` | Standard error, byte for byte; absent when empty |
| `exit.txt` | The exit status |
| `findings.txt` | For a case that prints finding lines or a usage error, the findings in order: code, cause, path or `-`, line:column or `-` |
| `written.txt` | The files the run creates or replaces, in the order it writes them; absent when the run writes nothing |
| `lock.txt` | The bytes of `ae.lock` after the run; present exactly when `ae.lock` is in `written.txt` |
| `libraries/` | The bytes of each file of a library in `written.txt`, at its path below `.ae/`; absent when the run stores none |

A conformance test starts a fake host on a free port of 127.0.0.1 for each case, serving `base/served/` with the case's changes, runs the command in a copy of `base/site/` with the case's `site/` laid over it, and compares everything above. Where a file holds `{port}`, the test writes the fake host's port, `{closed}` is a port nothing listens on, and `{config}` is the absolute path of a directory outside the copy that holds `base/config/` with the case's `config/` laid over it. A case that writes a jar has the bytes of the jar among the files it was served or given, found by the digest in `written.txt`.

The test compares the whole site before and after the run. A file `written.txt` names counts as named, and so does each directory that holds one, such as `.ae/` and `.ae/components/`. A file or directory the run leaves behind that is not named fails the case, a refused or failed run included, with one exception: `.ae/components.lock`, the lock file of a run, may stay, and so may the `.ae/` directory that holds it. A refused or failed run leaves the site as it began, except that a jar whose bytes have the fingerprint of its path may remain, and so may a library's directory whose files have the fingerprint of its path.

Only the requests are compared, not the order in which the host's answers arrive. The fake host answers 404 for a path it does not serve. The two cases of `hangs.txt` need the run to give up on a read that brings no byte, with a limit of 120 seconds, so a test of an implementation may shorten that limit through a hook of its own for them. The connect limit of 30 seconds has no case, since a fake host on the loopback cannot refuse to complete a connection.

Durability of the jars, of the libraries and of `ae.lock` before the rename is held by the implementation's own test, since a finished run leaves no trace of it. So are a library's directory that holds something that is not a file and a link at the place of a library's directory, which the fixtures cannot hold.

## Carried libraries

A component can carry one library: the kits, defaults and other design files that go with its kinds. These rules say how a jar holds it and what a run does with it. "The run is refused" means what it means everywhere here: the findings are printed, the exit status is 1 and nothing is stored or locked.

`R-DIST-42`. The library of a jar is its entries under `META-INF/assembly/library/` that are not directories, each at the rest of its name as its path. A jar with no such entry carries no library. `component.json` has no member for it. A component that carries a library declares extension API 0.5.24 or later, so that an older engine names the level it needs instead of a part it does not know.

`R-DIST-43`. The path of a carried file is one or more segments joined by `/`, each one or more groups of lowercase letters, digits, `_` and `-` joined by single dots, and no path is a directory of another. An entry that breaks this rule is no library file, so the registry refuses the jar with `AE8021 undeclared_part`, in a load as in a run. A path is at most 200 characters. The paths of a library then name different files on a file system that ignores case, and none leaves the library's directory.

`R-DIST-44`. A run that adds a component whose jar carries a library locks the library in `libraries` under the component's id, by the fingerprint the registry gives a directory with those files, and stores the files in `.ae/libraries/<digest>/`. This holds for each component a run adds, a required one included, and for both forms of the command.

`R-DIST-45`. The registry's check of the new lock covers the carried libraries with the rules of a locked library, over the bytes in the jars, before anything is stored. A library with no `library.json`, one whose `library.json` is not valid and one that uses a component the new lock does not lock are refused as `AE8007` with the library's directory as the place, although that directory is not there yet. A finding of a component whose jar carries a library, named by the component or placed at its jar, refuses the run even when a load of the site as it was gives the same finding. The exceptions are the findings of the component's id, of the lock or of another component: `missing`, `reserved_segment`, `shared_segment`, `shadows_component` and `unknown_requirement` of `AE8006`, and `asymmetric_transition` and `shared_family` of `AE8011`. The registry gives a component one finding, reads no `families.json` while a component or a library has a finding, and checks no family while a `families.json` cannot be read or two packs declare one block. So a finding the site already had can stand in the place of one that would refuse the run, and then the run is not refused for it.

`R-DIST-46`. A run without `--replace` never changes an entry of `libraries` that the lock has, and a run with it changes one only as `R-DIST-51` says. In every other case, when the lock locks another library under the id of a component whose jar carries one, the run is refused as `AE8020 library_locked`, named by the component. So is a run that adds a component the lock does not name, whose jar carries no library, while the lock locks a library under its id. The check comes as soon as the jar is checked and before the components it requires are looked up.

`R-DIST-47`. A library's directory that is already in the site is kept as it is. When its files do not have the library's fingerprint, or it holds something that is not a file, the run is refused with the `AE8007` finding a load gives that directory, even when a load of the site as it was gives the same finding. The edits in it are the author's to keep or to remove. Anything else at the directory's place is the author's too: the run is refused with the `AE8007` finding a load gives there, and nothing is stored. A directory with nothing at its place is stored again.

`R-DIST-48`. A component is unchanged when the lock names it with the fingerprint chosen, the site holds its jar, and, when the jar carries a library, the lock names that library under the component's id and the site holds its directory. Otherwise the run stores what is missing and meets the component as added. So a component that an earlier engine added with no library gets it from a second run, with no jar fetched when the site holds the jar.

`R-DIST-49`. A run writes the jars first, then each library in the order its component was met, its files in code point order of their paths, and `ae.lock` last. A library's directory is made whole and durable under a temporary name and then moved into place, so a stop never leaves part of one. Two components that carry the same files share one directory, which is stored once. A refused or failed run may leave a library's directory whose files have the fingerprint of its path, as it may leave a jar.

`R-DIST-50`. A component that brought a library is one `added` line or one member of `added`, with the fingerprint of its jar. A component whose locked jar changed is a line `replaced: <id> <old> -> <new>` instead, each side the release its jar gives, if any, and the fingerprint, and with `--json` it is a member of `added` with its new fingerprint. A run that replaced or removed a locked library also names each such library after the components, in code point order of their ids: a line `library replaced: <id> <old> -> <new>` or `library removed: <id> <old>`, or, with `--json`, a member `libraries` of the finished event holding objects with `id`, `from` and, unless removed, `to`. No other result of the command has the member.

`R-DIST-51`. With `--replace`, a run may change the library locked under an id when the run may replace that component and chooses another jar for it, the site holds the jar the lock names with the locked fingerprint, that jar carries the library the lock names, and either nothing is at the place of the library's directory, not even a link, or the files of the directory there still have that fingerprint. The lock then names the library of the new jar, or none under the id when the new jar carries none, and the old directory stays. The other refusals of `R-DIST-46` give a reason with `--replace` that says which condition failed and what to do. An index search judges each release it considers against the lock it started from, and the first release whose library it may not change ends the search with that refusal alone. With `--replace`, when that release was not pinned with `--version`, the reason ends by naming it if the library did not come with the component. The other reasons say how to clear the way for the same command.

`R-DIST-52`. When only the last of those conditions fails, because the directory's files were edited or because something that is not a directory is at its place, such as a plain file or a link whose target is not there, the run is refused with the `AE8007` finding a load gives there, with a reason, and what is there stays. A run in which any component is refused stores and locks nothing of the others. When the place cannot be looked at, the run ends as an I/O failure, since nothing shows that it is empty. The place is looked at again after the jars and libraries are stored, just before the lock is moved into place, and a change there by then is refused the same. What the run stored may stay, and no `ae.lock` is written.

## Removing

The rules are in [component versions](../../../../contracts/component-versions.md#removing). The engine's own tests hold the refusals that need a built world or an edited library.

`R-DIST-53`. `ae component remove <id>...` takes the components out of `ae.lock`, each with the library that came with it, writes no other file and sends no request. The result has a line `removed: <id> <jar>` for each component, with the release its jar gives, if any, and the fingerprint, then a line `library removed: <id> <library>` for each library, both in code point order of the ids. With `--json`, the started event has the ids as `ids`, and the finished event has `removed`, `left` and, when a library was removed, `libraries`.

`R-DIST-54`. All ids of a run are judged together against the lock that would remain. Every refusal is reported in code point order of the ids, and a refused run leaves `ae.lock` as it is.

## Cases

| Case | Requirements | What it shows |
|---|---|---|
| `usage-second-id` | `R-DIST-7`, `R-DIST-10` | A repeated id is an unexpected argument. |
| `usage-distribution-twice` | `R-DIST-7`, `R-DIST-10` | --distribution twice is an unexpected argument. |
| `usage-version-twice` | `R-DIST-7`, `R-DIST-10` | --version twice is an unexpected argument. |
| `usage-version-twice-without-value` | `R-DIST-7`, `R-DIST-10` | A second --version with no word after it is an unexpected argument, not a missing option. |
| `usage-distribution-without-value` | `R-DIST-7`, `R-DIST-10` | --distribution with no word after it is a missing option. |
| `usage-version-without-value` | `R-DIST-7`, `R-DIST-10` | --version with no word after it is a missing option. |
| `usage-file-without-value` | `R-DIST-7`, `R-DIST-10` | --file with no word after it is a missing option. |
| `usage-unknown-option` | `R-DIST-7`, `R-DIST-10` | An option the command does not take. |
| `usage-id-and-file` | `R-DIST-8`, `R-DIST-10` | An id and --file together are an unexpected argument. |
| `usage-file-and-distribution` | `R-DIST-8`, `R-DIST-10` | --file with --distribution is an unexpected argument. |
| `usage-file-and-version` | `R-DIST-8`, `R-DIST-10` | --file with --version is an unexpected argument. |
| `usage-nothing-to-add` | `R-DIST-8`, `R-DIST-10` | Neither an id nor --file is a missing option. |
| `usage-id-without-distribution` | `R-DIST-8`, `R-DIST-10` | An id with no --distribution is a missing option. |
| `usage-invalid-id` | `R-DIST-9`, `R-DIST-10` | A word that is not a component id. |
| `usage-invalid-version` | `R-DIST-9`, `R-DIST-10` | A version with two numbers. |
| `usage-version-leading-zero` | `R-DIST-9`, `R-DIST-10` | A version with a leading zero. |
| `usage-option-as-value` | `R-DIST-7`, `R-DIST-9`, `R-DIST-10` | --version takes the next word as its value, whatever it is, so --distribution here is a bad version and not an option. |
| `usage-help-as-value` | `R-DIST-9`, `R-DIST-10` | --version takes --help as its value, so the line is a bad version and not a request for help. |
| `usage-earliest-word-id` | `R-DIST-7`, `R-DIST-9`, `R-DIST-10` | A bad id before an unknown option: the earliest word decides. |
| `usage-earliest-word-option` | `R-DIST-7`, `R-DIST-9`, `R-DIST-10` | An unknown option before a bad id: the earliest word decides. |
| `usage-second-id-invalid` | `R-DIST-7`, `R-DIST-10` | A second id outside the component id form is an invalid value. |
| `usage-json` | `R-DIST-10` | A usage error with --json prints the line on standard error and no event. |
| `usage-before-lock` | `R-DIST-10`, `R-DIST-13` | A usage error with a lock the registry refuses: the usage error comes first. |
| `usage-component-alone` | `R-DIST-11` | ae component with no word after it. |
| `usage-component-unknown` | `R-DIST-11` | ae component followed by a word that is none of its commands. |
| `help-add` | `R-DIST-12` | The help of ae component add: both usage lines, then the options. |
| `help-component` | `R-DIST-12` | The help of ae component lists its commands. |
| `config-not-a-value` | `R-DIST-1`, `R-DIST-39` | A distribution file that is not a JSON text: refused, named and placed by the file as written, and no request is sent. |
| `config-invalid-members` | `R-DIST-2` | A distribution file with no key does not match its schema. |
| `config-small-order-key` | `R-DIST-2` | A distribution file that lists the all-zero key, an encoding of a point of small order, does not match its schema: refused before any request, since a signature under that key needs no private key. |
| `config-index-without-slash` | `R-DIST-2` | An address that does not end in a slash does not match the schema. |
| `config-missing` | `R-DIST-35`, `R-DIST-38` | A distribution file that cannot be read is an I/O failure at its path, with exit status 4. |
| `config-refused-json` | `R-DIST-36`, `R-DIST-39` | A distribution file refused, as a JSON stream: the finding carries its place. |
| `add-one` | `R-DIST-15`, `R-DIST-31`, `R-DIST-32`, `R-DIST-37`, `R-DIST-38` | A component with no requirement is requested, checked and stored by its digest, and ae.lock names it. The requests are the index, its signature and the jar, in that order. |
| `add-json` | `R-DIST-36` | The same run as a JSON event stream: started with the id, then finished with the component added and nothing unchanged. |
| `add-highest-version` | `R-DIST-20` | Without --version the highest version is added, compared as numbers. fixture.earthworks lists 1.9.0, then 1.10.0, then 1.2.0, so the highest is neither the first nor the last listed and not the highest as text. |
| `add-version` | `R-DIST-20`, `R-DIST-22` | --version names a lower version than the highest. Its jar requires fixture.bedrock, which is added after it at its only version. |
| `add-chain` | `R-DIST-22`, `R-DIST-31` | A component that requires one that requires another adds all three, each jar fetched after the one that names it, and each required component at its highest version. |
| `add-diamond` | `R-DIST-22` | fixture.apex requires fixture.left and fixture.right, which both require fixture.base. The walk is breadth first, so fixture.base comes after both, and it is fetched once. |
| `add-cycle` | `R-DIST-22` | fixture.north and fixture.south require each other. Each is added once, and the walk ends when it meets a component it has. |
| `add-keeps-lock` | `R-DIST-32` | The lock the run reads is kept: every component and library it names stays, a component sorting before the new one and one sorting after it, and the file is written in canonical layout whatever layout it had. |
| `add-no-lock` | `R-DIST-32` | A site with no ae.lock gets one that names the added component alone, with no library. |
| `add-prefix` | `R-DIST-15` | The address of the distribution file has a path, and every request is that path followed by the name. |
| `add-second-key` | `R-DIST-6` | The distribution file lists two keys and the second one signed the index. |
| `add-index-at-limit` | `R-DIST-18` | An index of exactly 1,048,576 bytes is read. |
| `dependency-locked` | `R-DIST-23` | fixture.transport requires fixture.infrastructure, which the lock names already, at a fingerprint the index does not list. It is not fetched, replaced or refused, and its own requirement, fixture.earthworks, is not walked into. |
| `unchanged` | `R-DIST-24`, `R-DIST-38` | The lock names the component with the fingerprint of the chosen version and the site holds the jar. No jar is fetched, nothing is written, and the run finishes with the id unchanged. |
| `unchanged-json` | `R-DIST-36`, `R-DIST-24` | The same run as a JSON stream: nothing added and the id unchanged. |
| `unchanged-version` | `R-DIST-24`, `R-DIST-20` | --version names a lower version than the highest and the lock names that version, with its jar in the site: unchanged, where the highest version would be a different fingerprint. |
| `restore-missing-jar` | `R-DIST-24`, `R-DIST-31` | The lock names the component as chosen, but the site lost its jar: the jar is fetched, checked and stored again, and the component is met as added. |
| `restore-mismatched-jar` | `R-DIST-24`, `R-DIST-31` | The file at the jar's path has other bytes than the lock's fingerprint: the jar is fetched and replaces it. |
| `locked-other` | `R-DIST-25`, `R-DIST-30` | The lock names the component with another fingerprint. The run is refused and the lock is never changed for a component it names. |
| `unknown-component` | `R-DIST-21`, `R-DIST-30` | An id the index does not list. |
| `unknown-version` | `R-DIST-21` | A version the index does not list for an id it lists. |
| `unknown-dependency` | `R-DIST-22`, `R-DIST-30`, `R-DIST-39` | The jar requires fixture.ghost, which the index does not list. The first jar was fetched, nothing is stored, and the finding names the required id. |
| `index-unavailable` | `R-DIST-16`, `R-DIST-39` | The host answers index.json with 404. The finding is named by the address, and no other request is sent. |
| `index-status` | `R-DIST-16` | The host answers index.json with 500: any status but 200 is unavailable. |
| `index-redirect` | `R-DIST-16` | A redirect to a path the host serves is not followed: the host receives one request. |
| `signature-status` | `R-DIST-16` | The host answers index.json.sig with 500: the index is unsigned, whatever the status. |
| `jar-status` | `R-DIST-16` | The host answers a jar with 503: unavailable, whatever the status. |
| `signature-unavailable` | `R-DIST-16` | The host answers index.json.sig with 404: the index is unsigned. |
| `jar-unavailable` | `R-DIST-16`, `R-DIST-30` | The host does not serve a jar the index lists, with an AE8020 finding named by the component. |
| `connection-refused` | `R-DIST-17`, `R-DIST-38` | Nothing listens at the address: an I/O failure at the address requested, with exit status 4. |
| `connection-refused-json` | `R-DIST-36`, `R-DIST-17` | The same I/O failure as a JSON stream. |
| `index-over-limit` | `R-DIST-18` | An index of 1,048,577 bytes is refused as too large before it is verified or read, and the signature is not requested. |
| `signature-wrong-key` | `R-DIST-6`, `R-DIST-39` | The index is signed, but by a key the distribution file does not list. |
| `signature-tampered` | `R-DIST-6` | The host serves an index that differs from the one the signature covers by one character. |
| `signature-uppercase` | `R-DIST-5` | The signature in uppercase hexadecimal digits. |
| `signature-no-line-feed` | `R-DIST-5` | The signature with no line feed after it. |
| `signature-extra-bytes` | `R-DIST-5` | The signature followed by a second line feed, however well it would verify. |
| `signature-before-parse` | `R-DIST-19`, `R-DIST-13` | An index that is not JSON and that no listed key signed: the signature is refused first. |
| `index-not-json` | `R-DIST-3`, `R-DIST-19` | An index that is not JSON, signed by a listed key. |
| `index-duplicate-key` | `R-DIST-3` | A signed index that is a JSON text but not a value, because it repeats a key. |
| `index-other-format` | `R-DIST-4` | A signed index of another format number does not match the schema. |
| `index-size-out-of-range` | `R-DIST-4` | A signed index that gives a jar a length above 134,217,728. |
| `jar-wrong-size` | `R-DIST-26`, `R-DIST-30` | A jar shorter than the index says. Its fingerprint is wrong too, but the length is checked first. |
| `jar-longer-than-listed` | `R-DIST-26` | A jar one byte longer than the index says is refused on its length too. |
| `jar-fingerprint-mismatch` | `R-DIST-27` | A jar of the right length with one byte changed. |
| `jar-not-a-zip` | `R-DIST-28` | The index lists bytes that are not a zip file, with the right length and fingerprint. |
| `jar-id-differs` | `R-DIST-29`, `R-DIST-30` | The index lists the jar of fixture.bedrock as fixture.mislabeled. The registry's check of the new lock refuses it as wrong_id, placed at the jar, and nothing is written. |
| `later-jar-fails` | `R-DIST-27`, `R-DIST-30` | The second jar of a walk does not match its fingerprint. The first was fetched, and nothing is stored and no lock is written. |
| `unknown-dependency-after-listed` | `R-DIST-13`, `R-DIST-15`, `R-DIST-22` | fixture.apex requires fixture.left, which the index lists, and then fixture.right, which it does not. The unlisted one is refused as soon as the jar of fixture.apex is checked, before any request for fixture.left, whose jar the host does not serve. |
| `add-highest-patch` | `R-DIST-20` | Two versions that differ only in the patch number: 1.10.10 is higher than 1.10.2, though not as text. |
| `add-highest-major` | `R-DIST-20` | Two versions that differ in the major number: 2.0.0 is higher than 1.9.0, whatever their minor numbers are. |
| `pack-shared-family` | `R-DIST-29`, `R-DIST-30` | A signed block pack declares minecraft:chest, which a locked pack declares too. The registry would refuse both packs, so the run is refused with a finding at each jar and nothing is written. |
| `pack-shared-family-after-finding` | `R-DIST-29` | The lock already has a finding of the registry (fixture.mislabeled names a jar of another id). The block pack checks run only once the lock and its components have none, so the colliding pack adds no finding and the run goes on. |
| `jar-id-differs-twice` | `R-DIST-29` | Two ids that the index lists with one jar, both reached by the walk: the registry's wrong_id is given for each, at the one place, and both are shown. |
| `file-locked-other` | `R-DIST-25`, `R-DIST-34` | A jar given with --file whose id the lock names with another fingerprint is refused as locked: the lock is never changed for a component it names. |
| `file-two-refused` | `R-DIST-29` | Two jars that each require a component the lock lacks: both findings are given, in the order of the registry, placed at their jars. |
| `file-mixed` | `R-DIST-34`, `R-DIST-37` | Three jars from disk: the first and the last are in the lock already and met as unchanged, the one between them is added. The lines come in the order of the command line. |
| `file-mixed-json` | `R-DIST-34`, `R-DIST-36` | The same run as a JSON stream: started lists the files in the order given, finished lists the unchanged ids in the order met. |
| `file-restored` | `R-DIST-34`, `R-DIST-31` | A jar given with --file that the lock names, but whose file the site lost: it is stored again and met as added. |
| `signature-crlf` | `R-DIST-5` | The signature followed by a carriage return and a line feed. |
| `index-not-utf8` | `R-DIST-3` | A signed index with a byte that is not UTF-8 is not a value. The signature is checked over the bytes served, not over text decoded from them. |
| `signature-endless` | `R-DIST-5` | The host answers index.json.sig with its bytes and then goes on without end: the run reads 130 bytes at most and refuses the signature. |
| `index-endless` | `R-DIST-18` | The host answers index.json without end: the run stops at 1,048,577 bytes and refuses it as too large. |
| `index-hangs` | `R-DIST-40` | The host accepts the request for index.json and never answers: the run ends as an I/O failure with a time-out. |
| `jar-hangs` | `R-DIST-40` | The host never answers the request for a jar: the same time-out, with nothing written. |
| `connection-closed-twice` | `R-DIST-15`, `R-DIST-17` | The host reads the request for index.json and closes the connection with no status line, both times: the same GET is sent once more and not a third time, and the run ends as an I/O failure. |
| `connection-closed-once` | `R-DIST-15`, `R-DIST-17` | The host closes the connection of the first request for index.json with no status line and answers the second: the run goes on, with the requests of a run that was never interrupted after the repeated one. |
| `lock-changed-during` | `R-DIST-41` | A person edits ae.lock while the second of two jars is downloading. Just before the lock is moved into place its bytes differ from those read at the start, so the run writes no ae.lock and is refused, named by the first component it met. |
| `lock-not-a-value` | `R-DIST-14` | A lock that is not a JSON text is refused with the registry's finding before the distribution file is read. |
| `lock-invalid-members` | `R-DIST-14` | A lock with no libraries member does not match its schema. |
| `lock-before-config` | `R-DIST-13`, `R-DIST-14` | A refused lock and a distribution file that cannot be read: the lock is refused first. |
| `file-add` | `R-DIST-31`, `R-DIST-32`, `R-DIST-33`, `R-DIST-34` | Three jars from disk, in an order that is not the lock's: no request, no distribution file, ids from the component.json of each jar, jars stored in the order given, and the lock in code point order. |
| `file-unknown-requirement` | `R-DIST-29`, `R-DIST-33` | A jar that requires a component the lock does not name: the registry's check of the new lock refuses it, and the second form does not look for the requirement. |
| `file-not-a-jar` | `R-DIST-28`, `R-DIST-39` | A file that is not a zip file is refused, named by its path as written. |
| `file-missing` | `R-DIST-35` | A jar that cannot be read is an I/O failure at its path. |
| `file-same-component-twice` | `R-DIST-34` | Two files of the same bytes: the second adds nothing and is unchanged. |
| `file-unchanged` | `R-DIST-34` | A jar the lock names already, with its fingerprint, and the site holds it: nothing is written. |
| `file-conflict` | `R-DIST-25`, `R-DIST-34` | Two jars of one component with different bytes: the second is refused as locked. |
| `file-json` | `R-DIST-36` | A jar from disk as a JSON stream: started lists the files as written. |
| `refused-json` | `R-DIST-36`, `R-DIST-38` | A refusal as a JSON stream: started with the id, then refused with the finding, which has no place. |
| `add-library` | `R-DIST-42`, `R-DIST-43`, `R-DIST-44`, `R-DIST-49` | The jar of fixture.kit 1.0.0 carries a library of a library.json, a design file and a data file. The lock names it under the component's id and its files are stored in the directory of its fingerprint. |
| `add-library-json` | `R-DIST-44`, `R-DIST-50` | The same run as a JSON stream: the component that brought a library is one member of added, with the fingerprint of its jar. |
| `add-library-new-version` | `R-DIST-44`, `R-DIST-46` | The author removed both entries of fixture.kit 1.0.0 and adds 2.0.0, whose library differs. The new library is locked and stored beside the old directory, which stays as it is. |
| `add-library-required` | `R-DIST-44`, `R-DIST-49` | fixture.twin carries a library and requires fixture.kit, whose highest version carries another. Both are locked and stored, each under its component's id, in the order the components were met. |
| `add-library-shared` | `R-DIST-44`, `R-DIST-49` | fixture.twin and the fixture.kit it requires carry the same files, so both entries of libraries name one fingerprint and one directory, stored once. |
| `file-library` | `R-DIST-44`, `R-DIST-49` | A jar given with --file brings its library as one from the index does. |
| `file-library-shared` | `R-DIST-44`, `R-DIST-49` | Two jars from disk that carry the same files: one directory, named by both entries. |
| `library-unchanged` | `R-DIST-48` | The lock names the component and its library, and the site holds the jar and the directory: unchanged, with no request for the jar and nothing written. |
| `library-restore` | `R-DIST-47`, `R-DIST-48` | The site lost the library's directory: it is stored again from the jar the site holds, and the component is met as added. |
| `library-completed` | `R-DIST-48` | The lock names the component and no library, as an engine that stored none left it. The library comes from the jar the site holds, with no request for it. |
| `file-library-completed` | `R-DIST-48` | The same completion with the jar given with --file. |
| `library-completed-directory` | `R-DIST-47`, `R-DIST-48` | The lock names the component and no library, and the site holds the library's directory. The component is not unchanged: the library is locked, and the directory is kept. |
| `library-bare-unchanged` | `R-DIST-46`, `R-DIST-48` | The named version carries no library and the lock, which names it, has a library the author locked under its id: unchanged, and the library is left alone. |
| `library-lock-changed` | `R-DIST-41`, `R-DIST-49` | A person edits ae.lock while the jar is downloading. The jar and the library are stored, and may stay, but no ae.lock is written. |
| `library-replaced-file` | `R-DIST-50`, `R-DIST-51` | The jar given with --file and --replace carries another library than the locked one, which came with the locked jar. The lock names the new one, and the result says so. fixture.twin locks the old library under its own id, and that entry and the directory stay. |
| `library-replaced-index-json` | `R-DIST-50`, `R-DIST-51` | The same replacement chosen from the index, as a JSON stream: the finished event gains the member libraries. |
| `library-removed` | `R-DIST-50`, `R-DIST-51` | The new jar carries no library, and the locked library came with the locked jar: the lock stops naming it and its directory stays. |
| `library-removed-json` | `R-DIST-50`, `R-DIST-51` | The same removal as a JSON stream: the member of libraries has no to. |
| `library-replaced-directory-gone` | `R-DIST-51` | The directory of the locked library is absent, so it holds no edit to lose: the library is replaced. |
| `library-entry-left` | `R-DIST-46` | The component's entry is gone but its library's is not, and the version added carries another library: refused, since a run without --replace never changes a library the lock names. |
| `library-entry-left-no-library` | `R-DIST-46` | The same lock, and the version added carries no library: refused, since the library would stay locked as the component's. |
| `library-hand-locked` | `R-DIST-46` | The author locked a library of their own under the component's id: refused. |
| `library-locked-component-other` | `R-DIST-46`, `R-DIST-48` | The lock names the component and, under its id, a library that is not the one its jar carries: refused, with no request for the jar the site holds. |
| `library-locked-before-requirements` | `R-DIST-46` | fixture.twin requires fixture.kit, which this index does not list. The lock has another library under the id of fixture.twin, and that is refused first. |
| `library-edited` | `R-DIST-47` | The author edited a file of the locked library. The run is refused with the finding a load gives, although the load before the run gave it too, and the edit stays. |
| `library-edited-unlocked` | `R-DIST-45`, `R-DIST-47` | The directory of the library is there, edited, and the lock names neither the component nor its library. The run is refused and the directory is left as it is. |
| `library-place-is-file` | `R-DIST-47` | A file is at the place of the library's directory. The run is refused with the finding a load gives a locked library there, and neither the jar nor the library is stored. |
| `library-no-library-file` | `R-DIST-45` | A carried library with no library.json is refused, at the directory it would have. |
| `library-invalid` | `R-DIST-45` | A carried library whose library.json does not match its schema is refused. |
| `library-not-locked` | `R-DIST-45` | A carried library that uses a component the new lock does not lock is refused, and nothing is stored. |
| `library-uppercase-path` | `R-DIST-43` | An entry under META-INF/assembly/library/ with an uppercase letter in its path is no library file, so the jar holds a part no member declares. |
| `library-nested-path` | `R-DIST-43` | A library entry whose path is a directory of another one's is no library file. |
| `library-part-refused` | `R-DIST-43`, `R-DIST-45` | The lock names the component and no library, and the site holds its jar, which has a library and an entry with an uppercase letter beside it. A load refuses the jar already, and the run is refused all the same: no library is stored or locked. |
| `library-bytes-refused` | `R-DIST-45` | The same with a jar in which one byte of the carried posts.ae is changed: the damaged bytes are neither stored nor locked. |
| `library-families-refused` | `R-DIST-45` | The same with a jar that has a sound library and a families.json that is not JSON. The registry names the block pack it cannot read, and the library is neither stored nor locked. |
| `library-replaced-edited` | `R-DIST-52` | A file of the locked library was edited, and the new jar carries another library. The run is refused at the directory and the edit stays. |
| `library-removed-edited` | `R-DIST-52` | The same edit, and the new jar carries no library: refused, since the lock would stop naming the directory. |
| `library-replaced-batch-refused` | `R-DIST-52` | Two jars, of which fixture.twin could be added and the library of fixture.kit cannot be replaced: nothing of either is stored or locked. |
| `library-replaced-hand-locked` | `R-DIST-51` | The author locked a library of their own under the id, and it did not come with the locked jar: --replace leaves it and says why. |
| `library-replaced-same-jar` | `R-DIST-51` | The same lock, and the jar given is the locked one: there is no other jar to take a library from, so --replace changes nothing. |
| `library-replaced-jar-missing` | `R-DIST-51` | The site does not hold the locked jar, so nothing shows where the locked library came from: refused. |
| `library-replaced-not-a-directory` | `R-DIST-52` | A plain file is at the place of the locked library's directory, which is not absent: the library is not replaced and the file stays. |
| `library-removed-not-a-directory` | `R-DIST-52` | A plain file is at the place of the locked library's directory, which is not absent: the library is not removed and the file stays. |
| `library-replaced-index-edited` | `R-DIST-51`, `R-DIST-52` | An index search with --replace meets an edited library. It goes back to no older release, and the refusal names none, since no release would replace it. |
| `library-replaced-edited-during` | `R-DIST-52` | The author edits the library after the run judged it, while the jar of another component is downloading. It is judged again, and nothing is stored. |
| `library-replaced-index-hand-locked` | `R-DIST-51` | The same search meets a library the author locked by hand, and names the release it stopped at. It goes back to no older release. |
| `library-replaced-index-pinned` | `R-DIST-51` | The library locked by hand again, with the release pinned by --version: there is no search, so the refusal names no release. |
| `remove-one` | `R-DIST-53` | ae component remove takes one component out of the lock. The jar stays, nothing else is written and no host is asked. |
| `remove-together` | `R-DIST-53` | fixture.twin requires fixture.kit, and both go in one run, each with its library. |
| `remove-json` | `R-DIST-53` | The removal of one component with its library as a JSON stream. |
| `remove-refused` | `R-DIST-54` | One id the lock does not name beside one that a component that stays requires and its library uses: every reason is reported and the lock stays. |
| `remove-refused-json` | `R-DIST-54` | A component that a staying one requires, refused as a JSON stream. |
| `usage-remove-nothing` | `R-DIST-10` | ae component remove with no id. |
| `usage-remove-twice` | `R-DIST-10` | One id given twice to ae component remove. |
| `usage-remove-option` | `R-DIST-10` | An option of ae component add that ae component remove does not take. |
| `help-remove` | `R-DIST-12` | The help of ae component remove. |
