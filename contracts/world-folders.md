# Folders of a world while a command writes

A command that solves or saves an offer writes and deletes files in the world's solver store. Another program with access to the world can rename one of those folders in the meantime and put a link in its place. This contract keeps such a swap from leading the command to a file outside the world.

It covers these folders with everything below them, and the folders between them and the world:

- `<assembly>/data/stores` and `<assembly>/data/solved`, in an older site `data/stores` and `data/solved`
- `.ae-world/bindings` and `.ae-world/jobs`, in an older site the same folders in `.ae`
- `.ae`, which holds the accept lock `solver-store-accept.lock` and the journal of an interrupted accept in both layouts

## The promise

The path of the world is trusted when a command starts. Below it, the command follows no link to a folder or a file, and that includes the folder of an assembly. Nothing another program does to the name of a folder leads it to read, write or delete a file outside the world.

The command opens each folder relative to the one above it, from the world down. While it works in a folder, it keeps the promise in one of two ways:

- Every operation is relative to the open folder. A folder that was moved is still the one the command works in.
- The folder in use and every folder above it cannot be renamed, deleted or turned into a link, so its path stays true. Another program that tries is refused for that time.

A command that cannot open or protect a folder this way refuses before it writes anything there, and never continues without the protection. Files it wrote before the refusal follow the rules for an interrupted command.

Commands that only read a design, such as `ae check`, don't need this protection and work on every file system.

## Several commands at once

The protection never keeps a second `ae` command from working in the same world. An editor session and a command in a terminal can have the same folder open at once.

| Folder | Who uses it |
| --- | --- |
| The world, the assembly folder, its `data`, `data/stores` and the stores in it, `data/solved`, `.ae-world`, `.ae-world/bindings`, `.ae` | Any number of commands read them. Accepting a solve writes there under the accept lock. |
| `.ae-world/jobs` | Every session keeps its ledger here. Commands create and delete job folders and replace the record of the last stale solve. |
| `.ae-world/jobs/<job>` and everything below | One command writes there. A later `ae solve --stale` reads the results of finished jobs. |

## Code that runs during a solve

An extension's code, or a program it starts, can create, replace and delete files in the folder of its own job while the command works there. Where the system refuses changes to the folder itself, that code cannot rename, delete or replace it either.

## Windows

Windows keeps the promise in the second way. Java does not report a junction as a symbolic link, so ask the open folder whether it is a link, not its path. Windows can also turn an empty folder into a junction while another program has it open, whatever that program shares. A folder with something in it cannot become one.

For each folder from the world down:

1. Open it relative to the open folder above, without following a link. Let others read and write in it, but not delete or rename it. Create a missing folder the same way. Only the world itself is opened by its path.
2. Refuse if it is a link.

In the folder in use, one more step comes before any other operation:

3. Create the kept file relative to the open folder, and have it open from its creation without allowing its deletion. Windows refuses to create it if the folder has become a link since step 2.

From then on no folder on the way can change. The kept file cannot leave the folder in use, and each folder above holds the next one. The folders above can be closed after step 3, because Windows refuses to rename or delete a folder while something below it is open this way.

The name of a kept file is `.ae-held-` and the lowest number that is free in the folder. Creating it never opens an existing file. If another command has just taken the number, try the next one. Every command, on every system, ignores files with such a name when it reads a folder, and they are never part of an offer.

When the work in a folder is done, delete the kept file and then close the folder. To delete the folder itself, empty it first, delete the kept file and then remove the folder without following a link. A command that was interrupted leaves its kept file behind. Any later command may delete it, and Windows refuses that while the file is still in use.

Two `ae` commands can take these steps in one folder at the same moment, because each lets others read and write. Virus scanners, search and file windows can have a folder or a file open for a moment in a way that prevents opening, creating, replacing or deleting it. Try each of these a fixed number of times with a fixed pause, without reading the clock, and then refuse with the path. A kept file that still cannot be deleted stays behind and does not change the result of the command.

## Supported file systems

Windows needs a file system that refuses the changes above, gives every folder an identity that survives a rename, and can make a change to a folder durable.

| On Windows | Supported | Reason |
| --- | --- | --- |
| NTFS and ReFS on a disk of this computer | yes | |
| exFAT | no | It gives folders no lasting identity. |
| A network share | no | It follows a folder that has become a link, and it cannot make a change to a folder durable. |
| Any other | no | It has not been tested. |

A share reports the file system of the computer behind it, so the name `NTFS` alone is not enough. Ask whether the folder is remote as well.

On an unsupported file system a command that would write to the solver store refuses before its first write. The refusal names the file system, or says that the world is on a network share, and advises keeping the world on an NTFS disk of this computer.

## Tests

The same tests run on every supported system. They swap the folder in use, each folder above it and the world: before the command opens them, between opening one folder and the next, and between the operations of a command. They accept a refusal or a file in the right folder, and never a file outside.

On Windows they also cover a junction in place of an empty folder, set before step 3 and by a program that may only write attributes, two commands in one folder, a folder or kept file that another program keeps open, a separate program working in the folder of a job, and an unsupported file system.
