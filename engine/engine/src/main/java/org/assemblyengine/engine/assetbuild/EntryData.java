package org.assemblyengine.engine.assetbuild;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;
import org.assemblyengine.engine.core.EngineIoException;

/// The inflated bytes of one entry of a zip file. Data that cannot be inflated is told apart from a
/// failure of the system to read the file: the first says the zip file is damaged, which is a
/// finding about an input, and the second is an I/O failure of the run.
final class EntryData implements AutoCloseable {
  /// The data of an entry cannot be inflated.
  static final class Damaged extends Exception {
    private static final long serialVersionUID = 1L;

    Damaged(Throwable cause) {
      super(cause);
    }
  }

  private final InputStream bytes;
  private final String source;

  private EntryData(InputStream bytes, String source) {
    this.bytes = bytes;
    this.source = source;
  }

  /// Starts reading the entry of the zip file, which the path `source` names in a failure.
  static EntryData open(ZipFile zip, ZipEntry entry, String source)
      throws Damaged, EngineIoException {
    try {
      return new EntryData(zip.getInputStream(entry), source);
    } catch (ZipException e) {
      throw new Damaged(e);
    } catch (IOException e) {
      throw new EngineIoException(source, "reading the file", e);
    }
  }

  /// Reads the next bytes into the array and returns how many, or -1 at the end of the entry.
  int read(byte[] block) throws Damaged, EngineIoException {
    try {
      return bytes.read(block);
    } catch (ZipException | EOFException e) {
      throw new Damaged(e);
    } catch (IOException e) {
      throw new EngineIoException(source, "reading the file", e);
    }
  }

  @Override
  public void close() throws EngineIoException {
    try {
      bytes.close();
    } catch (IOException e) {
      throw new EngineIoException(source, "reading the file", e);
    }
  }
}
