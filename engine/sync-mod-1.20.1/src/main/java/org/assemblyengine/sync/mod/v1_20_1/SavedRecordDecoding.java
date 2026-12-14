package org.assemblyengine.sync.mod.v1_20_1;

import java.io.DataInput;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Optional;
import net.minecraft.ReportedException;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.world.level.chunk.storage.RegionFileVersion;

/// Distinguishes damaged saved data from failures of the raw external record stream.
public final class SavedRecordDecoding {
  private SavedRecordDecoding() {}

  /// A saved record whose bytes cannot be decompressed or decoded as NBT.
  static final class MalformedRecord extends IOException {
    private static final long serialVersionUID = 1L;

    MalformedRecord(Throwable cause) {
      super("A saved chunk record does not decode", cause);
    }
  }

  /// A rejection raised by the NBT parser's own length, list-type or nesting checks.
  private static final class MalformedNbt extends RuntimeException {
    private static final long serialVersionUID = 1L;

    MalformedNbt(String message) {
      super(message);
    }
  }

  /// An error from the filesystem below the decompressor, rather than from compressed content.
  private static final class RawReadFailure extends IOException {
    private static final long serialVersionUID = 1L;

    RawReadFailure(IOException cause) {
      super("An external chunk record could not be read", cause);
    }
  }

  /// Decodes the game's saved NBT, retaining filesystem failures raised below decompression.
  public static CompoundTag read(DataInput input) throws IOException {
    try {
      return NbtIo.read(input);
    } catch (IOException | ReportedException | MalformedNbt failure) {
      if (rawFailure(failure)) {
        throw failure;
      }

      throw new MalformedRecord(failure);
    }
  }

  /// Preserves the origin of the game's explicit NBT parser rejections.
  public static RuntimeException rejectedNbt(String message) {
    return new MalformedNbt(message);
  }

  /// Reads the length before an NBT array or list, rejecting a negative count as damaged content.
  public static int length(DataInput input) throws IOException {
    int length = input.readInt();
    if (length < 0) {
      throw new MalformedNbt("An NBT array or list has a negative length");
    }

    return length;
  }

  /// Opens the game's decompressor without mistaking its raw input failures for damaged data.
  public static InputStream decompress(RegionFileVersion version, InputStream input)
      throws IOException {
    try {
      return version.wrap(input);
    } catch (IOException failure) {
      if (rawFailure(failure)) {
        throw failure;
      }

      throw new MalformedRecord(failure);
    }
  }

  /// Checks an external record's type, distinguishing confirmed absence from failed inspection.
  public static boolean externalFile(Path path, LinkOption[] options) throws IOException {
    return attributes(path, options).map(BasicFileAttributes::isRegularFile).orElse(false);
  }

  /// Reads file attributes, returning absence only when the filesystem confirms it.
  private static Optional<BasicFileAttributes> attributes(Path path, LinkOption[] options)
      throws IOException {
    try {
      return Optional.of(Files.readAttributes(path, BasicFileAttributes.class, options));
    } catch (NoSuchFileException absent) {
      return Optional.empty();
    }
  }

  /// Marks only failures of the external file, before any decompressor sees its bytes.
  public static InputStream openExternal(Path path, OpenOption[] options) throws IOException {
    return new RawInput(Files.newInputStream(path, options));
  }

  /// Finds a raw input failure even when the game's NBT reader has added a crash report.
  private static boolean rawFailure(Throwable failure) {
    for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
      if (cause instanceof RawReadFailure) {
        return true;
      }
    }

    return false;
  }

  /// Preserves the origin of errors raised by the external file's own operations.
  private static final class RawInput extends FilterInputStream {
    RawInput(InputStream input) {
      super(input);
    }

    @Override
    public int read() throws IOException {
      try {
        return in.read();
      } catch (IOException failure) {
        throw new RawReadFailure(failure);
      }
    }

    @Override
    public int read(byte[] bytes, int offset, int length) throws IOException {
      try {
        return in.read(bytes, offset, length);
      } catch (IOException failure) {
        throw new RawReadFailure(failure);
      }
    }

    @Override
    public long skip(long length) throws IOException {
      try {
        return in.skip(length);
      } catch (IOException failure) {
        throw new RawReadFailure(failure);
      }
    }

    @Override
    public int available() throws IOException {
      try {
        return in.available();
      } catch (IOException failure) {
        throw new RawReadFailure(failure);
      }
    }

    @Override
    public void close() throws IOException {
      try {
        in.close();
      } catch (IOException failure) {
        throw new RawReadFailure(failure);
      }
    }
  }
}
