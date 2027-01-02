# Folders of a world while a command writes

A command that solves or saves an offer writes and deletes files in the world's solver store. Another program with access to the world can rename one of those folders in the meantime and put a link in its place. This contract keeps such a swap from leading the command to a file outside the world.

It covers these folders with everything below them, and the folders between them and the world:

- `<assembly>/data/stores` and `<assembly>/data/solved`, in an older site `data/stores` and `data/solved`
- `.ae-world/jobs`, in an older site `.ae/jobs`
- `.ae-world/bindings`, which an older site does not have
- `.ae`, which holds the accept lock `solver-store-accept.lock` in both layouts
- `.ae-world/solver-store-accept.pending`, the journal of an interrupted accept, in an older site `.ae/solver-store-accept.pending`
- a folder directly in the world in which an accept prepares its files, with a name that starts with `.solver-accept-`
- the folders of the design files and of other files under `<assembly>/data` that accepting a solve changes, in an older site the same folders of the site

`ae` does not accept a solve. An editor that does, such as Assembly Studio, writes to all of these folders except `.ae-world/jobs`. In this contract a command is also each of these actions of an editor:

- accepting a solve
- undoing or redoing an accepted solve
- restoring an earlier state of files in these folders
- opening a world in which one of these actions was interrupted, because that undoes or finishes it

## The promise

The path of the world is trusted when a command starts, and only then. The command opens the world once and keeps it open until it ends. Below it, the command follows no link to a folder or a file, and that includes the folder of an assembly. Nothing another program does to the name of a folder leads the command to read, write or delete a file outside the world it opened, with one exception: if another program moves a folder the command has open out of the world, the command may finish its work in that folder, and that includes deleting the files of its own job there.

The command opens each folder relative to the one above it, from the open world down. It never opens the world or a folder below it a second time by path. While it works in a folder, it keeps the promise in one of two ways:

- Every operation is relative to the open folder. A folder that was moved is still the one the command works in.
- The folder in use and every folder above it cannot be renamed, deleted or turned into a link, so its path stays true. Another program that tries is refused for that time. The path starts with the one the system reports for the open world, not with the one the command was given, because a link above the world can change.

A command that starts another `ae` process for a solve tells it the identity of the open world, meaning the volume and the number of the folder on it. The new process opens the world itself and refuses if the identity differs.

A command that cannot open or protect a folder this way refuses before it writes anything there, and never continues without the protection. Files it wrote before the refusal follow the rules for an interrupted command.

Commands that only read a design, such as `ae check`, don't need this protection and work on every file system.

## Several commands at once

The protection never keeps a second `ae` command from working in the same world. An editor session and a command in a terminal can have the same folder open at once.

| Folder | Who uses it |
| --- | --- |
| The world, the assembly folder, its `data`, `data/stores` and the stores in it, `data/solved`, `.ae-world`, `.ae-world/bindings`, `.ae` | Any number of commands read them. The actions of an editor listed above write there under the accept lock. |
| The journal of an interrupted accept and the folder in which an accept prepares its files | Only an editor that holds the accept lock writes, replays or deletes them. Other commands look whether the journal is there. |
| `.ae-world/jobs` | Every session keeps its ledger here. Commands create and delete job folders and replace the record of the last stale solve. |
| `.ae-world/jobs/<job>` and everything below | One command writes there and deletes the folder. A later `ae solve --stale` or `ae check-solve` reads the results of finished jobs. |

Deleting a job's folder is work in `.ae-world/jobs`. The command empties the folder, closes it and then deletes it by its name in the open `jobs` folder, without following a link. If another program prevents that, the folder stays and the result of this command does not change. Three rules keep such a folder from disturbing a later job:

- The command leaves its ledger in place as well. The name of a job depends on the number of the ledger, so no job of another command or session gets the name of a folder that stayed.
- The same solve started again in one editor session has the same name. The session empties the folder that stayed before the new job uses it, and refuses the job if it cannot.
- A command that replaces the result of its own job with a failure report empties the folder and writes the report there. It does not need the folder to be gone first.

No other command deletes a folder that stayed, because it did not start that job.

## Code that runs during a solve

An extension's code, or a program it starts, can create, replace and delete files in the folder of its own job while the command works there. Where the system refuses changes to the folder itself, that code cannot rename, delete or replace it either.

## Windows

Windows keeps the promise in the second way for commands that write. Java does not report a junction as a symbolic link, so ask the open folder whether it is a link, not its path. Windows can also turn an empty folder into a junction or a symbolic link while another program has it open, whatever that program shares. A folder with something in it cannot become one.

For each folder from the world down:

1. Open it relative to the open folder above, without following a link. Let others read and write in it, but not delete or rename it. Create a missing folder the same way. Only the world itself is opened by its path, and only there a link is followed, because that path is trusted at the start.
2. Refuse if the open folder is a link.

In the folder in use, one more step comes before any other operation:

3. Create the kept file relative to the open folder, without allowing others to delete it, and have Windows delete it when it is closed. Windows refuses to create it if the folder has become a link since step 2.

From then on no folder on the way can change. The kept file cannot leave the folder in use, and each folder above holds the next one. The folders between the world and the folder in use can be closed after step 3, because Windows refuses to rename or delete a folder while something below it is open this way.

The name of a kept file is `.ae-held-` and the lowest number that is free in the folder. Creating it never opens an existing file. If another command has just taken the number, try the next one. Every command, on every system, ignores files with such a name when it reads a folder, and they are never part of an offer.

When the work in a folder is done, close the kept file and then the folder. Windows deletes the kept file at that moment, and also when the command is stopped before it gets there. Only a failure of the computer can leave one behind. Any later command may delete it like any other file, and Windows refuses that while the file is in use.

Every deletion names the file or folder relative to the open folder it is in and does not follow a link, so that a link is deleted itself and nothing behind it. To delete the folder of a job:

1. Hold `jobs` with a kept file of its own.
2. Delete everything in the job's folder, including kept files left behind.
3. Close the kept file in the job's folder, then that folder.
4. Delete it by its name in `jobs`, then look whether it is gone. Windows can report success for a folder that stays because another program still has a file in it open.

Reading the results of a finished job needs no kept file. Open the job's folder and then each file relative to it, and let others delete both, so that Windows does not refuse the deletion while a reader has a file open. The folder can still stay then, as in step 4. Windows refuses to open a file this way if the folder has become a link.

Two `ae` commands can take these steps in one folder at the same moment, because each lets others read and write. Virus scanners, search and file windows can have a folder or a file open for a moment in a way that prevents opening, creating, replacing or deleting it. Try each of these a fixed number of times with a fixed pause, without reading the clock, and then refuse with the path. A file or folder that only had to be tidied up stays behind instead and does not change the result of the command.

## Supported file systems

Windows needs a file system that refuses the changes above, gives the world an identity to compare, and can make a change to a folder durable.

| On Windows | Supported | Reason |
| --- | --- | --- |
| NTFS and ReFS on a disk of this computer | yes | |
| exFAT | no | Windows gives no identity for its folders. |
| A network share | no | On a share of the same computer, a file created in a folder that had become a link landed behind the link, and a change to a folder could not be made durable. Shares of other computers have not been tested. |
| A disk that Windows shows as a folder of another disk | no | It has not been tested whether a kept file also holds the folders on the other disk. |
| Any other | no | It has not been tested. |

A share reports the file system of the computer behind it, so the name `NTFS` alone is not enough. Ask whether the folder is remote as well.

On an unsupported file system a command that would write to the solver store refuses before its first write. The refusal names the file system, or says that the world is on a network share, and advises keeping the world on an NTFS disk of this computer. `ae serve` writes its ledger when a session starts, so it refuses the session.

## Tests

Code that implements a part of this contract comes with the tests for it. They accept a refusal or a file in the folder the command opened, wherever that folder is now, and never a file anywhere else outside the world.

On every supported system they swap the folder in use, each folder above it and the world: between opening one folder and the next, between the operations of a command, and between two folders the command works in one after the other. They also swap each folder below the world before the command opens it, put a link in place of the assembly's folder, and start the process for a solve after the world was swapped.

On Windows they use a junction and a symbolic link for each swap. They also cover:

- a junction in place of an empty folder, set before step 3 by a program that may only write attributes
- two commands that start in one folder at the same moment
- a folder, file or kept file that another program keeps open, also while a job is deleted, and the same solve again after the job's folder stayed
- a command that is stopped while it has a kept file
- a separate program working in the folder of a job
- an unsupported file system
