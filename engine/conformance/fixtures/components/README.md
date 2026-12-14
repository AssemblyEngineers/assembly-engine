# Components fixtures

These conformance fixtures cover components. Each case is a site directory and the
outcome of one load of it. Every file here is exact bytes, so `.gitattributes` turns off
line-ending conversion for the directory.

## Layout

A case is a directory that stands for a site directory. It may hold:

- `ae.lock`, the lock;
- `.ae/components/<digest>.jar`, the jar of a locked component;
- `.ae/libraries/<digest>/`, the files of a locked library;
- `sources/<component id>/`, the Java source of the classes in that component's jar, which the
  load never reads;
- `stubs/<component id>/`, the Java source of classes that component's classes name and no jar
  of the case holds, such as classes of the engine, which those classes are compiled against and
  the load never reads.
- `class-refusals.txt`, required when a case cites `R-COMP-167`: the exact message of each class
  scan finding, in the order of the corresponding `findings.txt` lines. `findings.txt` still
  records only the code, cause, place and named part.

And it holds exactly one of these, which is the outcome:

- `findings.txt`: the load's findings, one per line, as the code, the cause, the place's path and
  the named part, or `-` when the code names none, separated by single spaces, in the order of
  `R-COMP-49`;
- `registrations.txt`: the load gives no finding and these registrations, one per line, as the
  element kind's name and the component id, in the order of `R-COMP-46` (an empty file is a load
  with none);
- `thrown.txt`: the load ends by throwing, and each line is the binary name of a throwable in the
  chain of causes, the thrown one first.

A conformance test loads each case's directory and compares the outcome with the case's file. It
then loads a case that has `registrations.txt` a second time in the same Java Virtual Machine and
compares that outcome too, since a load starts from nothing another load left (`R-COMP-121`,
`R-COMP-122`).

## Jars

A jar is a zip file of stored entries, each dated 1980-01-01 00:00, in the order the case
needs, except where a case's row says otherwise. A class entry may be empty only in a case that
expects it not to read or whose jar is refused by a rule that `R-COMP-64` orders before
`R-COMP-60`. Every other class entry is the output of `javac --release 25 -g:none` for
the source under `sources/`, compiled against the classes of `org.assemblyengine.extension.api`,
of the components its `component.json` requires and of its `stubs/`, except where the row of
`not-a-class`, `run-dependent-calls` or `run-dependent-joins` gives a change to those bytes, since
`javac` writes no such class, and except that in a case whose files give load findings,
each non-empty class entry of a readable jar has its major version, bytes 6 and
7, set to 65535.

That version is far past any Java release's, so the Java Virtual Machine refuses to define the
class and throws an `UnsupportedClassVersionError`. The allow-list checks read no version, so
such a class reads as it did. A load that defined one, even without initializing it, would throw
instead of giving the case's findings (`R-COMP-29`). Every other class keeps the output of
`javac`, since a load of a case without such findings defines its classes. Setting bytes 6 and 7
back to `0x0045` gives that output. `jar tf` lists a jar's entries and `javap -v` shows a class
and its constant pool, so a jar can be read against its source.

The test build materializes the source-reproducible jars from those inputs before a fixture
consumer runs. It preserves the metadata and transformations above without using a committed
copy of the generated jar. Deliberately malformed or unbuilt jars remain exact inputs unless
their recipe names the transformation that makes them.

## The check

The `componentsFixtures` task checks each case with a reader of its own,
independent of every implementation. It reads each jar's bytes directly
rather than through `java.util.zip.ZipFile`, which checks neither a local header's name nor an
entry's CRC-32, and it reads each class with a class file reader of
its own, which finds a class of the platform through the platform class loader. The check:

- it works out the load findings from the case's files, with the order of
  `R-COMP-64` and `R-COMP-28`, and a case with `findings.txt` lists exactly those findings when
  there are any;
- a case that cites `R-COMP-167` lists exactly the class scan messages its classes give, rendered
  from the finding catalog with one example per broken class rule, in `class-refusals.txt`;
- in a case whose files give load findings, each class entry of each readable jar under
  `.ae/components` is empty or has the major version 65535;
- each class and member of the allow-list is named by some class that the check reads;
- a case with `registrations.txt` or `thrown.txt`, or whose `findings.txt` lists other findings,
  has none of those findings;
- a registration finding has its expected place and named part; one with cause `kernel_name`
  names a kernel block type, and one with cause
  `duplicate` names a `Name` that is no kernel block type;
- no component refused by `R-COMP-37` has a registration finding;
- the lines of `findings.txt` and `registrations.txt` are in the order of `R-COMP-49` and
  `R-COMP-46`, none twice, and `thrown.txt` lists at least one binary name;
- a registration names a `Name` that is no kernel block type and a component the lock names;
- a case cites each requirement whose rule its findings show broken, and every requirement is
  cited by some case.

It also checks that the codes, names and causes match the finding catalog, that the API packages are exactly the packages
the API's module exports, and that each class of the allow-list is one the
platform class loader finds and declares each member the allow-list gives it.

## Cases

| Case | Shows | Requirements |
|---|---|---|
| `lock-absent` | A site with no `ae.lock` locks nothing, even with a jar under `.ae/components` | `R-COMP-2` |
| `lock-not-a-value` | A lock that repeats a key | `R-COMP-3`, `R-COMP-48` |
| `lock-not-a-file` | `ae.lock` is a directory | `R-COMP-3` |
| `lock-dangling-link` | `ae.lock` is a symbolic link to no file | `R-COMP-3` |
| `lock-invalid-members` | A component id with capitals | `R-COMP-4` |
| `lock-no-libraries` | A lock without `libraries` | `R-COMP-4` |
| `jar-missing` | No jar where the lock says | `R-COMP-5`, `R-COMP-48` |
| `jar-fingerprint-mismatch` | A jar at the path of another fingerprint | `R-COMP-6` |
| `jar-not-a-zip` | A text file locked as a jar | `R-COMP-7` |
| `jar-unreadable-entry` | A central directory that reads and an entry whose local header does not | `R-COMP-7` |
| `jar-disk-number` | An end of central directory record whose number of this disk is 1 | `R-COMP-7` |
| `jar-directory-disk` | An end of central directory record whose disk of the central directory is 1 | `R-COMP-7` |
| `jar-disk-entry-count` | An end of central directory record whose number of entries on this disk is one more than its total | `R-COMP-7` |
| `jar-directory-size` | An end of central directory record whose central directory size is one byte too many | `R-COMP-7` |
| `jar-directory-size-short` | An end of central directory record whose central directory size is one byte too few | `R-COMP-7` |
| `jar-directory-count` | An end of central directory record that counts one header fewer than the central directory holds, so the last header it counts ends before the record | `R-COMP-7` |
| `jar-encrypted` | A central directory header for `component.json` with bit 0 of its flag set, over data that is not encrypted | `R-COMP-7` |
| `jar-name-not-utf8` | An entry whose name, the same bytes in both headers, has the byte `0xff` | `R-COMP-7` |
| `jar-stored-size` | A stored `component.json` whose central uncompressed size is one more than its data | `R-COMP-7` |
| `jar-stored-long` | A stored `component.json` whose data, a JSON value with a second final newline and the CRC-32 its central directory header gives, is one byte more than its central uncompressed size | `R-COMP-7` |
| `jar-inflates-short` | A deflated `component.json` whose stream inflates to one byte fewer than its central uncompressed size | `R-COMP-7` |
| `jar-deflated` | A jar as `java.util.jar.JarOutputStream` writes it, with deflated entries, data descriptors and extra fields, is accepted | `R-COMP-7`, `R-COMP-46` |
| `jar-deflate-trailing` | A deflated `component.json` with a byte after its DEFLATE stream | `R-COMP-7` |
| `jar-entries-at-bound` | A jar of component `fixture.bound` with a stored `component.json` of 115 bytes, a stored `fixture/bound/Entry.class` of 608 bytes and a deflated `padding.bin` of 67,108,141 bytes of `0x00`, whose uncompressed sizes sum to 67,108,864, is accepted | `R-COMP-55`, `R-COMP-46` |
| `jar-entries-too-large` | A jar of component `fixture.toolarge` with a stored `component.json` of 121 bytes, a stored `fixture/toolarge/Entry.class` of 611 bytes and a deflated `padding.bin` of 67,108,133 bytes of `0x00`, whose uncompressed sizes sum to 67,108,865, so no entry is past the bound and all of them together are one byte past | `R-COMP-55` |
| `jar-entries-too-large-first` | A stored `component.json` whose central uncompressed size is 67,108,865, past the bound and past its data | `R-COMP-55`, `R-COMP-64` |
| `jar-local-name-mismatch` | A local header that names `component.json` as `Xomponent.json` | `R-COMP-50` |
| `jar-crc-mismatch` | A stored `component.json` whose data, still the same JSON value, no longer has its CRC-32 | `R-COMP-51` |
| `jar-name-and-crc-mismatch` | `component.json` with both the local name of `jar-local-name-mismatch` and the data of `jar-crc-mismatch` | `R-COMP-50`, `R-COMP-64` |
| `jar-duplicate-entry` | Two entries of one name | `R-COMP-8` |
| `jar-duplicate-class` | Entries `fixture/dual/Entry.class` and `fixture.dual.Entry.class` | `R-COMP-52` |
| `jar-duplicate-class-first` | The two entries of `jar-duplicate-class` in a jar with a `Class-Path`, a versioned entry and no `component.json` | `R-COMP-52`, `R-COMP-64` |
| `jar-duplicate-class-before-manifest` | Entries `fixture/dualmanifest/Entry.class` and `fixture.dualmanifest.Entry.class` in a jar whose manifest has a line with no colon | `R-COMP-52`, `R-COMP-64` |
| `jar-invalid-manifest` | A manifest line with no colon | `R-COMP-9` |
| `jar-class-path` | A `class-path` attribute, in lower case, in the main section | `R-COMP-10` |
| `jar-class-path-in-entry-section` | `Class-Path` only in an entry's section is accepted | `R-COMP-10`, `R-COMP-46` |
| `jar-versioned-classes` | An entry under `META-INF/versions/` | `R-COMP-11` |
| `jar-no-component-file` | `component.json` only in a directory | `R-COMP-12` |
| `component-not-a-value` | `component.json` cut short | `R-COMP-13` |
| `component-invalid-members` | A `version` member | `R-COMP-14` |
| `component-wrong-id` | An `id` other than the lock's | `R-COMP-15` |
| `component-unsupported-api` | Levels `0.6.0`, `0.5.999`, `1.5.0` and `0.4.0`, a higher minor, higher patch, higher major and lower minor, refused, and `0.5.0`, a lower patch, accepted | `R-COMP-16`, `R-COMP-49` |
| `component-unknown-requirement` | A requirement the lock does not name, and one on itself | `R-COMP-17` |
| `component-unknown-export` | An export of a package with a file and no class | `R-COMP-18` |
| `component-unknown-entry` | An entry class the jar does not hold | `R-COMP-19` |
| `reserved-segment` | Ids ending in `core` and `kernel`, one with no jar, beside `fixture.kernels` and `kernel.beam`, which are accepted | `R-COMP-53`, `R-COMP-64` |
| `shared-segment` | Two components ending in `beam`, one with no jar | `R-COMP-20`, `R-COMP-64` |
| `shadows-api` | A class in `org.assemblyengine.extension.api.space`, an API package below the root one | `R-COMP-21` |
| `shadows-component` | Two components with classes in `fixture.common` | `R-COMP-22` |
| `shadows-unnamed-package` | Two components that each hold one class, `First` and `Second`, in the unnamed package, which is a package they share | `R-COMP-22` |
| `shadows-component-after-other-rules` | A shared package between a component another rule refuses and one it does not | `R-COMP-10`, `R-COMP-22`, `R-COMP-64` |
| `shadows-component-after-shadows-api` | A shared package between a component with a class in an API package and one with none | `R-COMP-21`, `R-COMP-22`, `R-COMP-64` |
| `first-rule-only` | A jar with a `Class-Path`, a versioned entry and no `component.json` | `R-COMP-10`, `R-COMP-64` |
| `malformed-class-barrier` | A jar with empty `Last.class` and `First.class` entries in that archive order, beside a readable `Entry.class` that names `java.io.File`. The only example names `First` | `R-COMP-60`, `R-COMP-64`, `R-COMP-167` |
| `not-a-class` | Entry classes that do not read as class files: `fixture.empty` with an empty entry and no source, and each other one the `javac` output with one change beside its major version, which is `0xCB` for the first byte of the magic (`fixture.magic`), only the first half of the constant pool's bytes (`fixture.cut`), tag 2 for entry 1 (`fixture.tag`), `0xC1 0xB2` for the first two bytes of the `Utf8` entry `register` (`fixture.overlong`), `0x00` for its first byte (`fixture.zero`), `0xF0 0x9F 0x98 0x80` for its first four bytes (`fixture.four_byte`), `/` for the ninth byte of the `Utf8` entry of its own class name (`fixture.class_name`), the first `Methodref`'s `name_and_type_index` for its `class_index` (`fixture.ref_class`), the index of the first `Class` entry for the first `NameAndType`'s `name_index` (`fixture.nat_name`), the index of the first `Utf8` entry for `super_class` (`fixture.superclass`), 0 for the first interface (`fixture.superinterface`), a `Long` added as the last constant pool entry, with `constant_pool_count` one more (`fixture.long_last`), the index of the first `Utf8` entry for the first `MethodHandle`'s `reference_index` (`fixture.handle_reference`) and for the first `InvokeDynamic`'s `name_and_type_index` (`fixture.site_type`), the index of the first `Class` entry for the first method's `name_index` (`fixture.method_name`), the bytes only as far as the interfaces and `fields_count` (`fixture.methods_cut`), and the bytes only as far as the middle of the first method's first `attribute_length` (`fixture.attribute_cut`) | `R-COMP-60` |
| `jdk-clock` | A class that calls `System.currentTimeMillis` | `R-COMP-61` |
| `jdk-environment` | A class that calls `System.getenv` | `R-COMP-61` |
| `jdk-file` | A class that constructs a `java.io.File` | `R-COMP-61` |
| `unlisted-member` | A class that calls `ClassLoader.getSystemClassLoader`, of a class of the allow-list | `R-COMP-63` |
| `class-loader-escape` | Components that each call members of `java.lang.Class` or `java.lang.ClassLoader`, none of which the allow-list gives: `fixture.object_class` calls `getClass` and `Class.getClassLoader` on its own class loader and `ClassLoader.getResource` on the result, `fixture.registry_class` calls `Class.getClassLoader` on the class of the `Registry` it registers with, then `getResource` and `Class.forName` on that loader, and `fixture.class_loader`, `fixture.for_name`, `fixture.platform_loader` and `fixture.resource` each call one of `Class.getClassLoader`, `Class.forName`, `ClassLoader.getPlatformClassLoader` and `ClassLoader.getResource` alone | `R-COMP-63` |
| `class-loader-escape-required` | The same calls split across two components, both ways round. `fixture.helper` exports a method that gives the class of an object through `getClass`, which the allow-list gives, and `fixture.user`, which requires it, calls `Class.getClassLoader` on what it gives, then `getResource` and `Class.forName`. `fixture.lender` exports methods that call `Class.getClassLoader` and `ClassLoader.getResource`, and `fixture.borrower`, which requires it, calls them on the classes `getClass` gives of the `Registry` and of the loader the first call gives. `fixture.user` and `fixture.lender` are refused, and the two that name only `getClass` are not | `R-COMP-63` |
| `unlisted-collection-member` | A class that calls `List.size` and `List.get`, refused at level `0.4.0` and accepted by the level `0.4.1` allow-list, and classes that call `Map.get` and `Optional.get`, refused at both levels | `R-COMP-63`, `R-COMP-149` |
| `collections` | A class that calls each member the allow-list gives of `java.util.List`, `java.util.Map` and `java.util.Optional`, and so names `java.util.Map$Entry`, is accepted | `R-COMP-61`, `R-COMP-63`, `R-COMP-46` |
| `byte-buffer` | A class of API level `0.5.0` that calls each member the allow-list gives of `java.nio.ByteBuffer`, the type of the bytes `Element.dataFile` gives, is accepted. Its `remaining` is declared by `java.nio.Buffer`, which `ByteBuffer` inherits, and the class file names it through `ByteBuffer` | `R-COMP-61`, `R-COMP-63`, `R-COMP-46` |
| `ordered-collections` | A component of API level `0.5.1` whose `ordered` lowerer queues the cells of its box in an `ArrayDeque`, puts each in a `TreeMap` keyed by `Position` with a `Long` for the whole number below its distance from the origin column, which it takes with `StrictMath.sqrt` and `StrictMath.floor`, and walks `entrySet` into an `ArrayList` of forms. Its `rest` method names every other member the level adds, among them `String.equals` and `String.length`, and the `for` statement's `iterator`, `hasNext` and `next` over each collection, `keySet` and `values`. It is accepted, and the `engine` plan test lowers it and plans it twice | `R-COMP-61`, `R-COMP-63`, `R-COMP-151`, `R-COMP-46` |
| `near-misses` | Components that each name one class or member a step past the level `0.5.1` rows, all refused: `fixture.hash_map` constructs a `HashMap`, `fixture.integer_box` boxes an `int` as an `Integer`, `fixture.math_root` calls `Math.sqrt`, `fixture.strict_random` calls `StrictMath.random`, `fixture.map_entries` calls `Map.entrySet` on a `Map.of`, and `fixture.own_record` and `fixture.own_enum` declare a record and an enum, whose supertypes `java.lang.Record` and `java.lang.Enum` the allow-list does not give | `R-COMP-61`, `R-COMP-63` |
| `unlisted-supertype` | A class that extends `java.lang.Exception`, which the allow-list gives only one member of | `R-COMP-62` |
| `reach-first-rule-only` | Classes that break `R-COMP-61`, `R-COMP-62` and `R-COMP-63`, beside classes that break only the last two. Each jar has one finding whose message names a class for every rule broken, and a member when the rule checks it | `R-COMP-61`, `R-COMP-62`, `R-COMP-63`, `R-COMP-64`, `R-COMP-167` |
| `reach-code-point-order` | A jar holds U+10400 before U+FF21, both naming unlisted platform classes. U+FF21 is first in code point order even though U+10400 sorts first in UTF-16. The message also names U+10400 for its run-dependent `hashCode` declaration | `R-COMP-61`, `R-COMP-64`, `R-COMP-150`, `R-COMP-167` |
| `array-names` | A class that names the array class `[Ljava/io/File;`, beside one that names `[[I` and calls `clone` on `[I`, which is accepted | `R-COMP-61` |
| `object-identity-members` | Classes for which `javac` names `hashCode` or `toString` of `java.lang.Object`, which the allow-list does not give: `fixture.object_hash` and `fixture.object_text` call them on a new `Object`, `fixture.proxy_text` on the class of the `Registry` proxy, and `fixture.own_inherited` on itself, through a class that inherits them, beside `fixture.system_identity`, whose `System.identityHashCode` is refused by its class | `R-COMP-61`, `R-COMP-63` |
| `run-dependent-calls` | Each `hashCode` or `toString` call on a class other than `java.lang.Object`: `fixture.side_hash` and `fixture.side_text` on an enum of the API, `fixture.role_hash` and `fixture.role_text` on a record of the API, `fixture.own_text` on its own class, which declares `toString`, and in each of these changed from the `javac` output, whose `Methodref` of the method names `java.lang.Object`, the `class_index` of that `Methodref` set to the `Class` entry of `[I` (`fixture.array_hash`, `fixture.array_text`) or of its own class, which inherits the method (`fixture.inherited_hash`, `fixture.inherited_text`) | `R-COMP-150`, `R-COMP-64` |
| `run-dependent-methods` | Classes that name nothing the allow-list does not give and declare a method the Java runtime calls at a time or in an order that differs between runs: `fixture.declares_equals` declares `equals` and counts the calls `Map.of` makes on keys of the identity hash, `fixture.declares_hash` declares `hashCode` and sees which key `equals` of such a map reaches first, `fixture.declares_text` declares `toString` and records the order in which the text of an `AssertionError` built from a `Map.of` of six such keys reads them, and `fixture.declares_finalize` declares `finalize` and counts what it allocates until the collector calls it. Each message names the jar class | `R-COMP-150`, `R-COMP-167` |
| `run-dependent-handlers` | Classes that name nothing the allow-list does not give and hold a handler that takes the error of a stack that runs out, in the three ways `javac` writes one: `fixture.catches_throwable` catches `Throwable` and counts the depth it reached, `fixture.finally_block` registers that depth from a `finally` block, which is a handler with no catch type, and `fixture.synchronizes` holds a monitor with a `synchronized` statement, which is a handler with no catch type too | `R-COMP-150` |
| `unlisted-handlers` | Classes that catch the errors a limit throws in a handler of a class the allow-list does not give: `fixture.catches_error` catches `Error` and `fixture.catches_machine_error` catches `VirtualMachineError`, so the handlers are refused as classes of the platform that the allow-list does not list | `R-COMP-61` |
| `run-dependent-joins` | Classes `javac` writes to join a `String` with `+`, each with one change: the `Utf8` entry of the call site's and method's descriptor `(Ljava/lang/String;)Ljava/lang/String;` holds a parameter of `java.lang.Object` (`fixture.object_parameter`), of its own class (`fixture.own_parameter`) or of `int[]` (`fixture.array_parameter`), and the `MethodHandle`'s `reference_index` is the index of the `Methodref` of the class's own `boot` (`fixture.own_bootstrap`) | `R-COMP-150` |
| `identity-free` | What those rules leave a class: methods named `equals`, `hashCode` and `toString` with other descriptors, `Object.equals` on itself and on a `Map.of` of strings, a string join of a string and an integer and one of a value of each primitive type (`B`, `C`, `D`, `F`, `I`, `J`, `S` and `Z`), and the class literals of `IllegalArgumentException` and `NullPointerException`, compared with what a `Name` throws inside a handler of `Exception`, each of which is accepted | `R-COMP-150`, `R-COMP-61`, `R-COMP-63`, `R-COMP-46` |
| `library-locked` | A library and a component locked together | `R-COMP-1`, `R-COMP-24`, `R-COMP-26`, `R-COMP-27` |
| `library-missing` | No directory where the lock says | `R-COMP-24` |
| `library-not-a-file` | A symbolic link in a library | `R-COMP-25` |
| `library-fingerprint-mismatch` | A library whose file changed | `R-COMP-26` |
| `library-code-point-order` | A library fingerprint over paths with U+E000 and U+1F600, whose code point order is not their UTF-16 order | `R-COMP-26` |
| `library-no-library-file` | `library.json` only in a subdirectory | `R-COMP-27` |
| `library-first-rule-only` | A link for `library.json` in a library of another fingerprint | `R-COMP-25`, `R-COMP-28` |
| `library-not-a-value` | A `library.json` that ends inside its array | `R-COMP-130` |
| `library-invalid-members` | A `library.json` with a member beside `uses`, and one whose `uses` lists an id twice that the lock does not lock, which gives only its first finding | `R-COMP-131`, `R-COMP-28` |
| `library-not-locked` | A `library.json` whose `uses` lists a component the lock does not lock | `R-COMP-132` |
| `library-uses` | A `library.json` across several lines that uses the component locked beside it | `R-COMP-130`, `R-COMP-131`, `R-COMP-132` |
| `refused-loads-nothing` | A component whose class throws when loaded, beside one with no jar | `R-COMP-5`, `R-COMP-29`, `R-COMP-30` |
| `registered` | Two components registering in their own order, one name shared | `R-COMP-1`, `R-COMP-38`, `R-COMP-39`, `R-COMP-46` |
| `fresh-load` | A component that counts the runs of `register` in a static field and registers the kind `once` on the first, `twice` on the second and `thrice` on the third, so a load that reused a class from an earlier load would register another kind; and a kind `pile`, whose lowerer counts its calls in a static field of its own class (the plan test of `engine` plans it twice) | `R-COMP-38`, `R-COMP-39`, `R-COMP-46`, `R-COMP-121`, `R-COMP-122` |
| `visibility` | Which classes a component's class loader finds, with two components that require each other. `fixture.probe` names each class with a class literal and registers `sees_` and a label once the literal resolves: `java.util.List` of the platform, `Registry` and `Box` of the API, `Beam` that `fixture.base` exports and `Own` of its own jar. `Beam.word` calls `Hidden`, which only `fixture.base`'s own class loader finds, so `linked` shows that loader defined `Beam`. A class the loader does not find is in the cases `hidden-*`, since a component cannot take the error its class literal throws (`R-COMP-150`) | `R-COMP-17`, `R-COMP-18`, `R-COMP-31`, `R-COMP-32`, `R-COMP-34`, `R-COMP-38`, `R-COMP-39`, `R-COMP-68` |
| `hidden-internal` | `fixture.probe`, which requires `fixture.base`, names `Hidden` in a package `fixture.base` does not export with a class literal. The literal throws a `NoClassDefFoundError` when it runs, which ends the load | `R-COMP-35`, `R-COMP-40` |
| `hidden-not-required` | `fixture.probe` requires `fixture.base`, which requires nothing, so `fixture.other`, which requires `fixture.base`, is outside the closure of `fixture.probe`. It names `Thing`, which `fixture.other` exports, with a class literal. `Thing` is compiled from a stub that no jar holds | `R-COMP-35`, `R-COMP-40` |
| `hidden-engine-core` | A class literal of `EngineFault`, a class of the engine's `core` package, compiled from a stub that no jar holds | `R-COMP-35`, `R-COMP-40` |
| `hidden-engine-registry` | A class literal of the engine's `ComponentRegistry`, compiled from a stub that no jar holds | `R-COMP-35`, `R-COMP-40` |
| `hidden-engine-isolation` | A class literal of the engine's `ComponentClassLoader`, compiled from a stub that no jar holds | `R-COMP-35`, `R-COMP-40` |
| `hidden-canonical-json` | A class literal of canonical JSON's `JsonValue`, compiled from a stub that no jar holds | `R-COMP-35`, `R-COMP-40` |
| `invalid-entry` | Entry classes that are not public, abstract, not a `Component`, with only a constructor that takes an argument, an interface and with a private constructor, beside a component that still registers, and registers a kernel name | `R-COMP-37`, `R-COMP-38`, `R-COMP-43`, `R-COMP-48`, `R-COMP-49` |
| `kernel-name` | Kernel block type names registered | `R-COMP-43`, `R-COMP-47` |
| `invalid-name` | A `Name` made of `Beam`, which throws an `IllegalArgumentException` that ends the load, after a kind it registered | `R-COMP-40` |
| `duplicate-registration` | A name registered three times, and once by another component | `R-COMP-146`, `R-COMP-147` |
| `null-name` | A null element kind passed to `elementKind` | `R-COMP-40`, `R-COMP-133` |
| `kind-refused` | One kind for each rule that refuses the parts of an element kind or a part kind, each named for its rule, then `site` with a repeated member, refused only as a kernel name, and `beam` with a repeated member and then again without one, the second a duplicate though the first was refused | `R-COMP-43`, `R-COMP-134`, `R-COMP-135`, `R-COMP-136`, `R-COMP-137`, `R-COMP-138`, `R-COMP-139`, `R-COMP-145`, `R-COMP-146`, `R-COMP-48`, `R-COMP-49` |
| `report-refused` | A report contributor for a kind the component never registers, and two of one name for two kinds it does | `R-COMP-142`, `R-COMP-144` |
| `register-throws` | An exception from `register` | `R-COMP-40` |
| `register-throws-error` | An error from `register` | `R-COMP-40` |
| `constructor-throws-error` | An error from the constructor | `R-COMP-40` |
| `constructor-throws-checked` | A checked exception from the constructor | `R-COMP-41` |
| `register-throws-checked` | A checked exception from `register` | `R-COMP-54` |
| `initializer-throws` | An exception from the entry class's initializer | `R-COMP-40` |
| `condition-seam-null` | A seam condition made with a null element kind, whose `NullPointerException` ends the load (`R-EXTCOND-19`) | `R-COMP-40` |
| `condition-seam-empty` | A seam condition with no kind and no block | `R-COMP-140` |
| `condition-support-null` | A support condition made with a null role, whose `NullPointerException` ends the load (`R-EXTCOND-19`) | `R-COMP-40` |
| `condition-support-empty` | A support condition with no block whose sturdy face does not meet it | `R-COMP-141` |
| `conditions-declared` | An element kind with two seam conditions and a support condition on the cell below and one on the neighbor to the north, which the load accepts (`R-EXTCOND-5`) | `R-COMP-39`, `R-COMP-46` |
| `rule-null` | A rule declaration made with a null name, whose `NullPointerException` ends the load (`R-EXTRULE-7`) | `R-COMP-40` |
| `rule-margin-low` | A rule declaration made with margin 0, whose `IllegalArgumentException` ends the load (`R-EXTRULE-8`) | `R-COMP-40` |
| `rule-margin-high` | A rule declaration made with margin 17, whose `IllegalArgumentException` ends the load (`R-EXTRULE-8`) | `R-COMP-40` |
| `rule-name` | A rule named by a `Name` of `Low`, whose `IllegalArgumentException` ends the load | `R-COMP-40` |
| `rule-unknown-kind` | A rule for `beam` declared before the component registers `beam` | `R-COMP-142` |
| `rule-duplicate` | Three rules named `low` for one element kind, which give one finding | `R-COMP-143`, `R-COMP-147` |
| `rules-declared` | Rules named `low` and `high` for `beam`, with margins 1 and 16, and a rule named `low` for `arch`, with margin 8, which the load accepts, so the margins 1 and 16 and one rule name for two kinds are not refused (`R-EXTRULE-8`) | `R-COMP-46`, `R-COMP-120` |
| `shapes-legacy-member` | A component of API level `0.5.0` whose kind declares its members with the two-part `Member` constructor, which the load accepts at level `0.5.10`, and whose members are required | `R-COMP-16`, `R-COMP-46` |
| `shapes-optional-choice` | A component of API level `0.5.3` whose kind declares an optional data file, an optional integer, a choice and an optional choice, and whose `lower` tests `has`, reads `choice` as an index and gets an `IllegalStateException` for an absent integer, which the load accepts | `R-COMP-46`, `R-COMP-61` |
| `shapes-records` | A component of API level `0.5.5` whose kind declares a list of records with a box, an integer, a resource id and a choice for fields and an optional list of records, and whose `lower` reads `count` and `record`, tests `has`, reads each field and finds that a record it is given equals itself and no other view, which the load accepts | `R-COMP-46`, `R-COMP-61` |
| `shapes-elements` | A component of API level `0.5.7` whose kinds declare a list of element names and an optional element, whose junctions read the facet and feature of each name of the list by index and check their own reads, and whose eight other kinds read through an optional element the design leaves out, testing `has` first or going about the failure by letting it propagate, catching it and returning forms, throwing a refusal, returning a null, throwing a checked exception, throwing an error or returning a part of a role the component did not register, which the load accepts | `R-COMP-46`, `R-COMP-61` |
| `numbers-declared` | A component of API level `0.5.6` whose kind declares three numbers, an optional number and an integer, and whose `lower` reads each number as a `Rational` and rounds it with `floor`, `ceil` and `round`, which the load accepts and the allow-list passes without an entry for `Rational`; `NumbersComponentTest` in the engine compiles a design against its kind, binds the numbers, and runs the lowerer | `R-COMP-46`, `R-COMP-61` |
| `numbers-wrapping` | A component of API level `0.5.6` whose `lower` adds the numerators of two numbers, which wraps as a `long` does, and whose kind the load accepts; `NumbersComponentTest` lowers it twice and finds the same forms | `R-COMP-46`, `R-COMP-61` |
| `digest-legacy-feature-read` | A component of API level `0.5.0` whose kind reads a feature of the element its `on` member names, which the load accepts at level `0.5.10` | `R-COMP-16`, `R-COMP-46` |
| `digest-reads` | A component of API level `0.5.8` whose kind declares a read of a digest through an optional element member, and whose `lower` reads `digest` and `digestOf`, finds 32 bytes in a buffer of its own for each call and a digest of the named element that differs from the digest of its members, and gets the exceptions of a read it may not make, and whose rule and report contributor do the same, which the load accepts and `DigestComponentTest` in the engine lowers and runs | `R-COMP-46`, `R-COMP-61` |
| `digest-solved-file` | A component of API level `0.5.8` whose `lower` compares the digest of its element with the first 32 bytes of the data file its `solved` member names and refuses the element with a `LoweringRefusal` when they differ or the file is shorter, which the load accepts and the allow-list passes without a new entry; `DigestComponentTest` lowers it with a file that holds the digest and with other members | `R-COMP-46`, `R-COMP-61` |
| `digest-integer-member` | A component of API level `0.5.8` that registers a read of a digest through a member of type `INTEGER`, which the load refuses as `not_element_member` | `R-COMP-43`, `R-COMP-137`, `R-COMP-48` |
| `settings-declared` | A component of API level `0.5.9` that declares a group of settings, `transport`, with a required integer, an optional number, an optional choice and an optional resource id, and six element kinds whose lowerers, rules and report contributors read the group with `Element.setting` and `Setting`: `route` lowers to a row of cells from the settings and publishes its radius, `lazy` catches the exception of a read, `dependent` reads the radius of a `route`, `ruled` and `reported` read a required setting in a rule and in a contributor, and `aborting` has a rule that reads one, catches the exception and throws another. The load accepts it and the allow-list passes it without an entry for `Setting` or `SettingsDeclaration`; `SettingsComponentTest` and `SettingsPlanTest` in the engine bind designs against its kinds and group and run its lowerers, rules and contributors | `R-COMP-46`, `R-COMP-61` |
| `settings-kernel-name` | A component of API level `0.5.9` that registers an element kind named `settings`, which is a kernel block type from that level, and one named `route` | `R-COMP-43`, `R-COMP-48`, `R-COMP-49` |
