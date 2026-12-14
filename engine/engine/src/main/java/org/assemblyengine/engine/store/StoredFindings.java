package org.assemblyengine.engine.store;

import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.reader.Refusal;

/// The findings for a stored file a command cannot use, so that `ae plan` and `ae render` say the
/// same thing about the same file. The finding names the file as the command line gave it, a prefix
/// of its digest or all of it.
public final class StoredFindings {
  private StoredFindings() {}

  /// A file that is not there, or that a prefix does not single out; it has no place.
  public static Finding absent(String name, Cause cause) {
    return new Finding.Named(Code.STORED_FILE, cause, Place.NONE, name);
  }

  /// A file that is there and that its reader refused, placed at the file.
  public static Finding refused(StoredKind kind, StoredFile found, String name, Refusal refused) {
    return placed(kind, found, name, refused.cause());
  }

  /// A file that is there and whose members the protocol's model does not accept.
  public static Finding invalidMembers(StoredKind kind, StoredFile found, String name) {
    return placed(kind, found, name, Cause.INVALID_MEMBERS);
  }

  /// A snapshot the reader accepted whose dimension is not the site's, placed at the file the
  /// selector selected: the manifest of a tiled snapshot, whose dimension it is.
  public static Finding otherDimension(SnapshotLoad loaded, String name) {
    var place = new Place.WholeFile(loaded.path());
    return new Finding.Named(Code.STORED_FILE, Cause.OTHER_DIMENSION, place, name);
  }

  /// A lock file of the store that a running command holds, named by that command and placed at the
  /// lock file, which a prune finds before it reads anything.
  static Finding busy(Cause cause, String command, String directory, String lockFile) {
    var place = new Place.WholeFile(directory + "/" + lockFile);
    return new Finding.Named(Code.ENVIRONMENT_BUSY, cause, place, command);
  }

  /// A journal or a plan that a command cannot read, named by its digest or its plan id and placed
  /// at its file.
  static Finding unreadable(Cause cause, String name, String path) {
    return new Finding.Named(Code.ENVIRONMENT_UNREADABLE, cause, new Place.WholeFile(path), name);
  }

  /// A store that is a symbolic link, placed at the link, which a prune finds before it takes a
  /// lock.
  static Finding storeIsLink(String link) {
    return new Finding.Plain(Code.SNAPSHOT_PRUNE, Cause.STORE_IS_LINK, new Place.WholeFile(link));
  }

  private static Finding placed(StoredKind kind, StoredFile found, String name, Cause cause) {
    var place = new Place.WholeFile(kind.directory() + "/" + found.fileName());
    return new Finding.Named(Code.STORED_FILE, cause, place, name);
  }
}
