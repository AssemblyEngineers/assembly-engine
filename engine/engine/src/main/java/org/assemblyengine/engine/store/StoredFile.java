package org.assemblyengine.engine.store;

/// The one stored file that a prefix of its digest names. A prefix that names none or several is
/// refused with a finding when the file is looked for, not found here. A class rather than a
/// record, since the bytes of a file are an array that a record should not hold.
public final class StoredFile {
  private final String fileName;
  private final String directory;
  private final byte[] bytes;

  /// Takes ownership of the bytes, which the caller must not change afterwards.
  StoredFile(String fileName, byte[] bytes) {
    this("", fileName, bytes);
  }

  StoredFile(String directory, String fileName, byte[] bytes) {
    this.directory = directory;
    this.fileName = fileName;
    this.bytes = bytes;
  }

  /// The file's world-relative path, including the namespace it was read from.
  public String path(StoredKind kind) {
    return (directory.isEmpty() ? kind.directory() : directory) + "/" + fileName;
  }

  /// The file's name in the kind's directory.
  public String fileName() {
    return fileName;
  }

  /// The file's bytes, which no reader has checked yet and no one may change.
  public byte[] bytes() {
    return bytes;
  }
}
