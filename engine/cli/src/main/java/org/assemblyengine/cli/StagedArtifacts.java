package org.assemblyengine.cli;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/// What one job has created in its directory, so that a job that cannot stage all of its files can
/// take them back. Each removal starts at the handle that pins the job directory and opens every
/// directory below it without following links, so it reaches nothing outside, whatever the job
/// directory's path names by then.
final class StagedArtifacts {
  private final StoreDirectory job;
  private final List<Created> created = new ArrayList<>();

  /// One entry the job created, by its path below the job directory.
  private record Created(Path path, Kind kind) {}

  /// Decides which call removes an entry.
  private enum Kind {
    FILE,
    DIRECTORY
  }

  StagedArtifacts(StoreDirectory job) {
    this.job = job;
  }

  /// Records a directory that the job has just made.
  void made(Path path) {
    created.add(new Created(path, Kind.DIRECTORY));
  }

  /// Writes a new file and records it as the job's once it is open, which a file that was there
  /// before never is.
  ///
  /// @param directory the pinned directory that holds the file
  /// @param path the file's path below the job directory
  void write(StoreDirectory directory, Path path, ByteBuffer data) throws IOException {
    Path name = path.getName(path.getNameCount() - 1);
    try (var channel = directory.channel(name, WorkerResult.NEW_ARTIFACT)) {
      created.add(new Created(path, Kind.FILE));
      WorkerResult.write(channel, data);
    }
  }

  /// Removes what was recorded, the latest first, so that a directory is empty by its turn unless
  /// something else is in it, which then stays with it. What cannot be removed joins the failure.
  void remove(Exception failure) {
    for (Created entry : created.reversed()) {
      try {
        remove(job, entry, 0);
      } catch (IOException kept) {
        failure.addSuppressed(kept);
      }
    }
  }

  /// Removes an entry from the pinned directory that is `depth` names down its path.
  private static void remove(StoreDirectory parent, Created entry, int depth) throws IOException {
    Path name = entry.path().getName(depth);
    if (depth < entry.path().getNameCount() - 1) {
      try (var child = parent.child(name)) {
        remove(child, entry, depth + 1);
      }
    } else if (entry.kind() == Kind.DIRECTORY) {
      parent.deleteDirectory(name);
    } else {
      parent.deleteFile(name);
    }
  }
}
