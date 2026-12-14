# Barrier component

The archive supplies a lowerer that waits until its thread is interrupted, while an editor compile
retains its captured inputs. It waits in a synchronized method, since a component may not hold a
monitor with a `synchronized` statement. It contains the two classes compiled from `Barrier.java`
and `component.json`.
The source lives outside the test resources, so that IDEs do not compile it as a test source.
From the repository root, after building the extension API classes, reproduce the class files with
`javac --release 25 -cp engine/extension-api/build/classes/java/main -d <classes> engine/engine/src/test/component-sources/generations/Barrier.java`.
Create the archive with `jar --create --file <archive> -C <classes> . -C engine/engine/src/test/resources/generations component.json`.
Archive timestamps can differ. Compare each extracted class with the corresponding compiled class
and compare the descriptor with `component.json` to verify its contents.
