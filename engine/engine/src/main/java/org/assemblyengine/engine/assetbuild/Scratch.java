package org.assemblyengine.engine.assetbuild;

import java.io.EOFException;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import org.assemblyengine.engine.core.EngineIoException;

/// A file in a temporary folder that holds bytes a run does not keep in memory: the entries of the
/// sources, which a higher source may replace before the archive is written, and a nested jar,
/// which a zip reader needs as a file. It is written at its end, read at any place, and removed
/// when it is closed, so a run that ends any way leaves none behind.
final class Scratch implements AutoCloseable {
  private static final int BLOCK = 65_536;

  private final Path file;
  private final FileChannel channel;
  private long size;

  private Scratch(Path file, FileChannel channel) {
    this.file = file;
    this.channel = channel;
  }

  /// A new empty file in the folder.
  static Scratch create(Path folder) throws EngineIoException {
    Path file;
    try {
      file = Files.createTempFile(folder, "ae-assets-", ".tmp");
    } catch (IOException e) {
      throw new EngineIoException(folder.toString(), "creating a scratch file", e);
    }
    // An interrupt ends the process without running the closes of the run, so the file is also
    // removed when the process exits.
    file.toFile().deleteOnExit();

    try {
      return new Scratch(
          file, FileChannel.open(file, StandardOpenOption.READ, StandardOpenOption.WRITE));
    } catch (IOException e) {
      remove(file, e);
      throw new EngineIoException(file.toString(), "opening a scratch file", e);
    }
  }

  /// Where the file is, for a reader that needs a file.
  Path path() {
    return file;
  }

  /// The count of bytes written, which is where the next byte goes.
  long size() {
    return size;
  }

  /// Writes the first `length` bytes of the array at the end of the file.
  void append(byte[] bytes, int length) throws EngineIoException {
    ByteBuffer buffer = ByteBuffer.wrap(bytes, 0, length);
    try {
      while (buffer.hasRemaining()) {
        size += channel.write(buffer, size);
      }
    } catch (IOException e) {
      throw new EngineIoException(file.toString(), "writing a scratch file", e);
    }
  }

  /// Drops every byte from `to` on, so that the entries of a source that is refused leave no room
  /// taken.
  void truncate(long to) throws EngineIoException {
    try {
      channel.truncate(to);
      size = Math.min(size, to);
    } catch (IOException e) {
      throw new EngineIoException(file.toString(), "writing a scratch file", e);
    }
  }

  /// Writes `length` bytes that start at `offset` to the stream.
  void copy(long offset, long length, OutputStream out) throws IOException {
    ByteBuffer buffer = ByteBuffer.allocate(BLOCK);
    long at = offset;
    long left = length;
    while (left > 0) {
      buffer.clear().limit((int) Math.min(BLOCK, left));
      int read;
      try {
        read = channel.read(buffer, at);
      } catch (IOException e) {
        throw new EngineIoException(file.toString(), "reading a scratch file", e);
      }
      if (read < 0) {
        throw new EngineIoException(file.toString(), "reading a scratch file", new EOFException());
      }
      out.write(buffer.array(), 0, read);
      at += read;
      left -= read;
    }
  }

  /// Closes the file and removes it.
  @Override
  public void close() throws EngineIoException {
    try {
      channel.close();
    } catch (IOException e) {
      remove(file, e);
      throw new EngineIoException(file.toString(), "closing a scratch file", e);
    }

    try {
      Files.deleteIfExists(file);
    } catch (IOException e) {
      throw new EngineIoException(file.toString(), "removing a scratch file", e);
    }
  }

  /// Removes a file after a failure, and keeps that failure if the file cannot be removed too.
  private static void remove(Path file, IOException failure) {
    try {
      Files.deleteIfExists(file);
    } catch (IOException e) {
      failure.addSuppressed(e);
    }
  }
}
