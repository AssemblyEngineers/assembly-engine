# Compatibility between required components

A consumer can require a minimum release of a direct dependency. A provider can require consumers to have been built for a particular release of it or later. Both checks apply to the engine, authoring and Studio parts. They use the exact jars the world locks and work offline.

## Declaration

In the outer jar's `component.json`, add the optional object `minimumVersions`. For example, a component that uses a new class from `sample.pulse` can declare

```json
{
  "id": "sample.chime",
  "api": "0.5.28",
  "requires": ["sample.pulse", "sample.clock"],
  "minimumVersions": {"sample.pulse": "1.10.0"},
  "exports": [],
  "entry": "sample.chime.Entry"
}
```

Every key must be an ID in this component's own `requires` array. The array still defines the dependency graph and access to exports. Here `sample.clock` needs only to be present. An absent or empty object gives the same behavior as today. A component that uses a class from a transitive dependency and needs a particular release must list that dependency directly.

The provider can declare its own compatibility floor in its outer `component.json`. For example, after a breaking change, `sample.pulse` can add

```json
{"compatibleSince": "2.0.0"}
```

Every component that lists `sample.pulse` in `requires` must then declare a minimum for it of at least `2.0.0`. The provider names no consumers. Without `compatibleSince`, the provider accepts all consumers. The Engine uses the declarations alone and never infers compatibility from class names.

Both fields use the distribution index's version syntax. Each of the three decimal numbers has one to nine digits and no leading zero except for zero itself. Compare major, minor and patch numerically in that order. Equality passes. There is no upper limit. Reject duplicate keys, unknown IDs, nulls, nonstrings, malformed versions and ranges as invalid declarations. Name the offending member in the finding. Keep the descriptor closed to other fields.

## Version evidence

Read `Implementation-Version` from the main attributes of the required component's outer `META-INF/MANIFEST.MF`. This is the release of the whole jar. The `api` members describe API levels. The lock holds fingerprints, and the signed index may be unavailable on opening. The manifest is already part of the verified jar bytes, so the lock format and plan evidence stay unchanged.

The provider must have a valid release if it declares `compatibleSince` or any consumer declares a minimum for it. Refuse a missing or malformed release and say which is wrong. Reject a `compatibleSince` higher than the provider's own release even when it has no consumers. Where neither field applies, accept a legacy jar without a release as before. When choosing a versioned dependency from the signed index, verify that the selected jar's release agrees with the index entry. A disagreement is a publication error. Never substitute a filename, an API level or the index label for missing evidence.

## Opening a world

The Engine supplies the compatibility verdict and diagnostic for Studio.
Studio accepts both new members, asks the Engine about the same lock before
starting any extension part and shows its finding and advice. It compares no
versions itself. It starts no parts on a compatibility refusal or when the
Engine cannot answer, and retries after a repair without reopening the world.
Existing handling of an individual missing or broken jar stays in place.

After checking the locked archives and their declarations, check each direct requirement throughout the graph. Keep the existing missing requirement and broken archive findings when the required jar cannot be read. Check the entire set before loading any component class, constructing an entry or starting an authoring or Studio part. A refusal registers nothing. Apply the same check to a proposed lock before committing it.

Use AE8006 with distinct causes for an unverifiable release, an invalid provider floor, a provider below the consumer's minimum and a consumer that falls short of the provider's floor. Identify a bad declaration at the declaring jar. Report failing requirements in code point order by consumer ID and then provider ID.

If the provider's release is below the consumer's minimum, name the provider as the one to update.

> sample.chime requires sample.pulse 1.10.0 or later, but the world locks sample.pulse 1.9.0. Update sample.pulse.

If the provider declares `compatibleSince` and the consumer's minimum is missing or lower, name the consumer as the one to update. State its declared minimum if present, or say that it declares none.

> sample.chime was made for an older sample.pulse. The world locks sample.pulse 2.0.0, which works only with components made for 2.0.0 or later. Update sample.chime.

For a missing release, say that the locked jar gives no version and request a build with a valid `Implementation-Version`. For an invalid release, show the safely escaped value. Keep the same reason and action in the terminal, the JSON message and the diagnostic sent to Studio. Preserve existing JSON members and refusal exit codes. Studio displays the Engine's finding without a second version check.

## Adding and updating

Use one explicit `--replace` flag on either form of `ae component add`. Without it, keep the lock's pins. With it, accept one or more distinct IDs from a single signed index, or one or more files from disk. Permit replacement only for the named IDs or the IDs of the supplied jars. Resolve and check the entire batch together. Preserve the protection for authored files and for every library the section below does not let the run replace. Explain any library conflict before writing a new lock.

The help gives one command with all IDs that must move together, including affected locked consumers and providers. For example, when both need updating, give

```text
ae component add sample.chime sample.pulse --distribution <file> --replace
```

Give the disk alternative with one `--file` per jar in the same invocation. Use the actual IDs in the diagnostic and mark paths the user must supply. When the available releases cannot form a compatible set, explain the conflict instead of promising that a retry will work.

For an index request, keep `--version` as an exact pin for a single ID. Reject it with several IDs because it would be ambiguous. Otherwise prefer the highest compatible releases, visiting requested IDs in code point order first and then newly needed IDs in code point order. Check both directions together, including the requirements of already locked consumers. A later requirement can invalidate an earlier choice. Reconsider unpinned choices, including their dependencies, until a compatible set is found or the finite choices are exhausted. Cycles terminate and each ID has one selected jar. Keep the existing selection for requests with no version constraints. Preserve signature, size and fingerprint checks. A failed integrity check stops the request.

For disk requests, use exactly the supplied jars and the other locked jars. Refuse conflicting files for the same ID. If no set fits, name the blocking requirement and the pinned or highest available release, or say that no release is available. Give the applicable command for changing a pin or supplying the missing jars together. A new or worsened conflict must refuse the operation even when another requirement of the same component was already unmet. Keep the existing repair behavior for unrelated preexisting findings. Never publish a partial lock.

On either form, refuse a jar the run would add or replace whose `authoring.api` the Engine's authoring worker does not accept, with `AE8022 unsupported_api` and the levels it does accept. One such part keeps every authoring part of the world from loading. As for an extension API the Engine does not accept, do not choose an older release in its place. The refusal is for a jar that changes the lock, by being added or by replacing another, so a jar the lock already names stays locked, and is stored again when its file is missing.

## The library of a replaced component

A jar can carry one library, which the lock names under the component's own ID. An update often changes both. The lock does not say where a library came from, and does not need to: the locked jar shows it.

With `--replace`, a run may change the library locked under an ID when all of this is true:

1. The run may replace the component with that ID, and selects another jar for it.
2. The world holds the jar the lock names for the component, and its bytes have the locked fingerprint.
3. That jar carries a library whose fingerprint is the one the lock names for the library.
4. Nothing is at the place of the locked library's directory, or its files still have that fingerprint.

The library then came with the component, so it changes with it. The lock names the library the new jar carries. If the new jar carries none, the lock no longer names a library under that ID. Jars, libraries and the lock are written in the existing order, with the lock last, so a refused or interrupted run leaves the old lock and everything it names in place. The directory of the old library stays, as the old jar does.

Replacing changes nothing in the world, and what is built can still be rolled back. The next plan writes what the new library gives. Where it moves or leaves out an element, the old blocks stay unless the design sets their cells, as after an edit of a design file. AE5009 refuses that plan when the new library leaves out an element it protects.

When only the last condition fails, somebody edited the library where it is stored. The new lock would stop using that directory and the edit would be lost from the design without a word. The run refuses with AE8007 `fingerprint_mismatch` at the directory, as a load of the world does, and leaves the edit as it is. With `--replace` the finding says what happened and how to go on.

> The files of the library sample.chime in <directory> were edited, and this update would stop using them. Copy your changes to a library of your own under another ID, give its elements other names, then delete that directory and repeat this command.

A plain file, or a link whose target is not there, can also be at the directory's place. Somebody put it there, so the run refuses with the AE8007 finding a load gives that place, and says so.

> Something that is not a directory is at <directory>, where the library sample.chime is stored. Move it away, then repeat this command.

When the place cannot be looked at, for example because `libraries` in the store denies access, the run ends as an I/O failure at the directory and the lock stays as it is. Nothing shows then that the library is unedited. The run looks at the place again just before it writes the lock, so an edit made while it downloads or stores is refused the same way. In that case the jars and libraries it has stored may stay, as they do when somebody else changed the lock.

In every other case a library that differs from the one the jar carries is refused with AE8020 `library_locked`, and nothing changes. This protects a library somebody locked under the ID themselves, a library left behind by a component that is gone, and the libraries of components the run may not replace. A run without `--replace` never changes a locked library. An index search applies the same rule to each release it considers, always against the lock it started from. The first release whose library the run may not change ends the search with that refusal alone. Going back to an older release would hide from the user that their library keeps the component from updating. With `--replace`, when the library did not come with the component and the release was not pinned with `--version`, the reason ends by naming the release, so the user can ask for an older one on purpose. The other refusals leave this out, because they say how to clear the way, and the same command can then reach the newest release.

> The search stopped at sample.chime 3.0.0. To choose another release, name it with --version.

When `--replace` is given, the refusal says which condition failed, and what to do.

> The world locks a library under sample.chime that did not come with the locked sample.chime. To use the component's own library, remove sample.chime under libraries in world.lock and repeat this command. To keep the other library too, lock it under another ID and give its elements other names.

> The world does not hold the locked jar of sample.chime, so its library cannot be checked. Add the locked release of sample.chime again with --replace, then repeat this command.

In the terminal, a component whose locked jar changed is a `replaced` line with the release and fingerprint of the old and the new jar. A release is left out when its jar gives no valid one, or when the world does not hold the old jar. With `--json`, a replaced component stays a member of `added`, as its ID and new fingerprint.

The result names each library that changed, after the components, in code point order by ID. In the terminal that is one line each:

```text
replaced: sample.chime 2.0.0 sha256:<old jar> -> 3.0.0 sha256:<new jar>
library replaced: sample.chime sha256:<old> -> sha256:<new>
```

A library the lock no longer names is `library removed: sample.chime sha256:<old>`. With `--json`, the finished event gains the member `libraries` only when a library was replaced or removed, so every other result keeps its bytes. It is an array of objects in the same order with `id` and `from`, and with `to` unless the library was removed.

Test with two synthetic components that carry libraries: a replaced library from a file and from an index, both components in one batch, a batch in which one is refused and neither changes, a library locked by hand, a missing locked jar, a stored library with an edited file, a stored library whose directory is gone, a plain file and a dangling link at the directory's place, an index search that meets an edited library, a library edited while another jar downloads and while the run stores, a library place that cannot be looked at, an edited library of a component the run does not replace, a new jar without a library, and the other component's library left as it was.

## Removing

`ae component remove <id>...` takes one or more distinct IDs and removes them from `world.lock`, each with the library that came with it. The lock is the only file it writes. It never edits `world.ae`, a design or a library, and it deletes nothing. Jars and library directories stay in the store. It contacts no host and loads no extension code, so it can remove a component whose jar is missing or broken.

Judge all IDs of a call together against the lock that would remain, so a component and the one that requires it can go in one call. Report every refusal of every ID in one run, in code point order by ID and then in the order below. When anything refuses, the lock stays as it is. Each refusal is AE8030 with one of these causes, unless the text names another code.

`unknown_component`: the lock names no component with that ID.

`used`: the `uses` list of `world.ae`, or of a locked library that stays, names the ID. The finding is placed at that file. An element's kind is available only through `uses`, so this also protects the elements of the design. Once the ID is gone from `uses`, an element of its kinds is already refused with AE2002, and the lock changes nothing for it. A library's own `uses` cannot be edited without changing the library, so its refusal says how to stop locking the library instead. The refusal holds even when the library also uses an ID that the lock does not name. A library that is missing, edited or broken shows no `uses` and does not refuse. A load of the world already reports it.

> The world uses sample.chime. Take its elements out of the designs, plan and apply that change, then remove sample.chime from uses in world.ae and repeat this command.

> The locked library sample.tower uses sample.chime. Remove sample.tower in the same command, or keep sample.chime.

When no component is locked under the library's ID, the second sentence is "Remove sample.tower under libraries in world.lock first, or keep sample.chime."

`required`: a component that stays lists the ID in `requires`. A jar the world does not hold, or whose descriptor cannot be read, shows no requirement and does not refuse. A load of the world already reports that jar.

> The locked component sample.carillon requires sample.chime. Remove both in one command, or keep sample.chime.

`built`: the ownership index of the world records blocks under a role of the component. The prefix of a role's name is the last segment of the ID of the component that registers it, and no two locked components share that segment. Taking such blocks out can need the component, for example to put back the ground, and the finding that protects a built element from being planned away comes from it too. The index covers every dimension of the world. The finding names the elements in code point order.

> The world still has blocks of sample.chime, built by the elements bell and tower. Add sample.chime to uses in world.ae again. If these elements are still in a design, take them out. Plan and apply, then remove sample.chime from uses and repeat this command. These steps leave the blocks in the world. To take them out too, first roll back the apply that built them.

With one element the text says "the element bell" and "If this element is still in a design, take it out." While `uses` in `world.ae` still names the ID, the sentence that adds it again is left out.

An element that a library declares is in the design as long as the lock names the library, and nobody can take it out of a design file. When a library that would leave with the components declares some of the elements, the text says so before the sentence on the designs:

> Remove sample.chime under libraries in world.lock, because that library declares the element arch.

The sentence on the designs then names the other elements, as in "If the element bell is still in a design, take it out.", and is left out when there are none. When a design file of the library cannot be read, the text does not mention the library.

An index or a receipt that cannot be read, or a change that is still pending, refuses with its own finding, because nothing then shows that no blocks are left.

`library_locked`: the lock names a library under the ID that did not come with the component. The four conditions of the section above decide this, with the removal in place of the new jar. An edited library, or something else at the place of its directory, is refused with AE8007 as in that section.

> The world locks a library under sample.chime that did not come with the locked sample.chime. To keep that library, lock it under another ID. Then remove sample.chime under libraries in world.lock and repeat this command.

> The world does not hold the locked jar of sample.chime, so its library cannot be checked. Add the locked release of sample.chime again with --replace, or remove sample.chime under libraries in world.lock. Then repeat this command.

`lock_changed`: the lock changed while the command ran.

The elements a library declares leave the design with the library. Their blocks stay in the world, and the next plan that is applied gives up the record of them, as for elements deleted from a design file. When AE5009 protects such an element, that plan is refused until the library is back or a downgrade block names the element. The removal itself does not refuse, because the lock can name the library again until a plan is applied. To take the blocks out, roll back the apply that built them before another plan is applied. That undoes everything the apply built, and the next plan writes again what the design still has. The result names the library, and each element the library declares that the ownership index still records blocks of, in code point order. Those blocks belong to components that stay, since `built` refuses the others. When a design file of the library cannot be read, the result names the library alone.

The command takes the lock that `ae component add` takes, and looks at the library's place and the lock's bytes again just before it writes. The new lock must also load at least as well as the old one: a finding that a load of the world gives with the new lock and not with the old one refuses the run. A finding on two releases that do not fit is the same finding when it has the same cause, consumer and provider. Its suggested command lists all components with such findings, so it changes when one of them leaves.

Solved data of the component's elements under `data/solved/` and its private stores under `data/stores/<id>/` stay, in every assembly. The result names them, so the person can delete what they no longer need. A solved file counts when its header names the component and the table of solved bindings ties it only to elements that no design of the assembly declares. A header can name a component only because the world used it during the solve, so the header alone does not show that the file is no longer needed. A file is left out when a design of the assembly still contains its path as a design writes it, without `data/`, since a member that was not solved can read it too. It is also left out when it, its row in the table or a design of the assembly cannot be read. A compile reports it if nothing uses it.

```text
removed: sample.chime 2.0.0 sha256:<jar>
library removed: sample.chime sha256:<library>
blocks stay in the world: arch, pier
to take them out, roll back the apply that built them before you apply another plan
left in place: bay/data/solved/bell.dat
left in place: bay/data/stores/sample.chime/
```

With `--json`, the started event has `ids`, the IDs as the command line gave them. The finished event has `removed`, an array of objects with `id` and `fingerprint`, and `left`, an array of paths relative to the world. It has `libraries`, with the members of a library removed by `ae component add`, only when one was removed, and `withdrawn`, an array of the names of the built elements that left the design with a library, only when there are any. Components and libraries are in code point order by ID, and paths in code point order.

Checking, applying and rolling back a plan made before the removal work as before, because they never load extension code. Editing a design or `world.ae` for the removal is an edit like any other, so `ae check` answers that such a plan was not checked until the designs match it again.

Test with synthetic components: one removed alone, one removed with its library, two that require each other, an ID the lock does not name beside one it does, an ID in `uses` of the world and of a locked library, a component that stays and requires the ID, blocks in a dimension other than the first, blocks of another component only, blocks of a component that only shares the start of a segment, a pending change, an unreadable index, a library locked by hand, an edited library, a missing jar with and without a library, a removed library with built elements, with none built and with a design file that cannot be read, a lock changed during the run, a release finding that stays while its suggested command gets shorter, a finding that only the new lock gives, a library that uses an ID the lock does not name, solved data and stores that stay, a solved file whose path a design still contains, and both output forms. Check that a refused run keeps the bytes of the lock. Follow the steps of the `built` refusal to the end, once for an element of a design and once for an element of a library. Check, apply and roll back a plan from before the removal with the component's jar deleted.

## Compatibility and proof

After 0.6.0 and before implementation, run a synthetic pair on the release Engine. Compile the consumer against a provider with a new exported class and install the provider without that class. Exercise the call and record the actual failure and stage. Separately try each new descriptor field on the release Engine. The current reader rejects extra members as AE8006 `invalid_members`. Its advice lists allowed fields and asks the reader to fix the descriptor. Verify the terminal and JSON behavior on the release binary.

The release notes and extension page must name the first Engine release that includes these fields and tell users to update `ae` first. Take that version from `releaseVersion` in `engine/gradle.properties` for the release that ships the change. The fields ship after 0.6.0. In the new Engine, improve AE8006 advice for unknown members to say that the component may need a newer `ae`. Keep specific advice for malformed known members.

After implementation, use the same pair with the minimum declared. Prove that a lower release fails before any entry runs, including an unrelated entry. Assert both IDs, both releases and the update command in the terminal, JSON and Studio. Run the suggested update and reopen the world offline. Check equal and higher releases, numeric ordering, missing and malformed manifest values, malformed declarations, a missing dependency, multiple minima, a cycle, a pinned conflict, a compatible alternative and a simultaneous disk update. Check that a refused update preserves the lock and libraries.

Test a missing minimum, one below the floor, equality and a higher minimum. Test a floor above the provider's release and a provider with no consumers. Check that a single replacement can fail in either direction and that both the multi-ID index command and the disk batch succeed together. Exercise a shared provider with several consumers and verify the help names every ID that must move. Check that the same command works with the IDs in a different order.

Load published jars without either field unchanged. Compare existing lock, plan and payload bytes for unchanged inputs. Test all four pairings when an extension renames its Java packages. Use an old provider at `1.9.0`, a new provider at `2.0.0` with `compatibleSince` set to `2.0.0`, an old consumer without a minimum and a new consumer requiring `2.0.0`.

| Consumer | Provider | Expected result |
| --- | --- | --- |
| Old | Old | Loads as before |
| Old | New | Refuses before code runs and names the consumer to update |
| New | Old | Refuses before code runs and names the provider to update |
| New | New | Loads and solves the existing design to the same blocks |
