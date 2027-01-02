package org.assemblyengine.engine.registry;

import java.io.ByteArrayOutputStream;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.zip.CRC32;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Utf8;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.reader.Refusal;

/// A component's jar read as a zip file, in the order its rules are checked: the end record and the
/// central directory, the bound on the sizes the directory records, each entry's name, flags,
/// method and data, then that each entry's two file names agree and its CRC-32 matches. The engine
/// reads the bytes itself rather than through `java.util.zip.ZipFile`, which trusts the central
/// directory and checks neither a local header's name nor an entry's CRC-32, so a jar that another
/// reader sees differently is refused.
final class Zip {
  private static final long END_SIGNATURE = 0x06054b50L;
  private static final long CENTRAL_SIGNATURE = 0x02014b50L;
  private static final long LOCAL_SIGNATURE = 0x04034b50L;
  private static final int END_SIZE = 22;
  private static final int CENTRAL_SIZE = 46;
  private static final int LOCAL_SIZE = 30;
  private static final int ENCRYPTED = 1;
  private static final int STORED = 0;
  private static final int DEFLATED = 8;
  private static final int CHUNK = 8192;
  private static final long ENTRIES_BOUND = 67_108_864L;

  private Zip() {}

  /// The entries of a jar that keeps every rule of a zip file.
  ///
  /// @param names the name of each entry in the order of the central directory, a repeated name as
  ///   often as it appears
  /// @param data the data of each entry by its name, in code point order, the first of a repeated
  ///   name only
  record Entries(List<String> names, SortedMap<String, byte[]> data) {}

  /// An entry as the read of the entries gives it: its name, its data, the CRC-32 its central
  /// directory header gives, and where its two headers hold its file name. A class rather than a
  /// record, since the data is an array that a record should not hold.
  private static final class Located {
    private final String name;
    private final byte[] data;
    private final long crc;
    private final Names names;

    /// Takes ownership of the data, which nothing changes afterwards.
    Located(String name, byte[] data, long crc, Names names) {
      this.name = name;
      this.data = data;
      this.crc = crc;
      this.names = names;
    }

    String name() {
      return name;
    }

    byte[] data() {
      return data;
    }

    long crc() {
      return crc;
    }

    Names names() {
      return names;
    }
  }

  /// Where an entry's central directory header and its local header hold its file name.
  private record Names(Span central, Span local) {
    /// Whether the two hold the same bytes.
    boolean agree(byte[] jar) {
      return Arrays.equals(jar, central.from(), central.to(), jar, local.from(), local.to());
    }
  }

  /// Bytes of the jar from one offset up to another.
  private record Span(int from, int to) {}

  /// A central directory whose end record and headers are consistent: where it starts, and the
  /// offset of each of its headers in order.
  private record Directory(long start, List<Long> headers) {}

  /// Reads a jar's bytes as a zip file, or gives the cause of the first rule they break.
  static Reading<Entries> read(byte[] jar) {
    return switch (located(jar)) {
      case Reading.Refused<List<Located>> refused -> new Reading.Refused<>(refused.refusal());
      case Reading.Accepted<List<Located>> accepted -> checked(jar, accepted.value());
    };
  }

  /// Reads a jar's bytes by the steps that make it a zip file and no further: the entries of its
  /// central directory, whose names the local headers need not repeat and whose data need not have
  /// the CRC-32 the directory gives. A caller that reads one entry of a jar it checks afterwards
  /// uses this, so that a rule broken only there is left to the check.
  static Reading<Entries> steps(byte[] jar) {
    return switch (located(jar)) {
      case Reading.Refused<List<Located>> refused -> new Reading.Refused<>(refused.refusal());
      case Reading.Accepted<List<Located>> accepted ->
          new Reading.Accepted<>(entries(accepted.value()));
    };
  }

  /// The name of the first entry that keeps a jar from being read, or nothing when every entry
  /// reads or the jar is refused before any entry is read. A name that is not UTF-8 is given with
  /// replacement characters, since it is only printed.
  static Optional<String> unreadable(byte[] jar) {
    Optional<Directory> found = directory(jar);
    if (found.isEmpty() || tooLarge(jar, found.get())) {
      return Optional.empty();
    }

    long start = found.get().start();
    return found.get().headers().stream()
        .filter(at -> entry(jar, at, start).isEmpty())
        .findFirst()
        .map(at -> {
          int name = Math.toIntExact(at + CENTRAL_SIZE);
          return new String(jar, name, u16(jar, at + 28), StandardCharsets.UTF_8);
        });
  }

  /// Whether the sizes the central directory records pass the bound. They are summed before any
  /// entry is read, so a jar recording sizes past the bound is never inflated.
  private static boolean tooLarge(byte[] jar, Directory directory) {
    return directory.headers().stream().mapToLong(at -> u32(jar, at + 24)).sum() > ENTRIES_BOUND;
  }

  /// The entries of a jar's central directory with their data, or the cause of the first of the
  /// steps they break.
  private static Reading<List<Located>> located(byte[] jar) {
    Optional<Directory> directory = directory(jar);
    if (directory.isEmpty()) {
      return refused(Cause.NOT_A_ZIP);
    }
    if (tooLarge(jar, directory.get())) {
      return refused(Cause.ENTRIES_TOO_LARGE);
    }

    Optional<List<Located>> read = located(jar, directory.get());
    return read.isPresent() ? new Reading.Accepted<>(read.get()) : refused(Cause.NOT_A_ZIP);
  }

  /// The entries of a jar whose steps held, once each name and each CRC-32 is checked.
  private static Reading<Entries> checked(byte[] jar, List<Located> located) {
    // Each rule is checked across every entry before the next, so a jar breaking both gives the
    // finding of the name mismatch whichever entry breaks which.
    if (!located.stream().allMatch(entry -> entry.names().agree(jar))) {
      return refused(Cause.NAME_MISMATCH);
    }
    if (!located.stream().allMatch(Zip::crcMatches)) {
      return refused(Cause.CRC_MISMATCH);
    }

    return new Reading.Accepted<>(entries(located));
  }

  private static Entries entries(List<Located> located) {
    var data = new TreeMap<String, byte[]>(CodePointOrder.INSTANCE);
    located.forEach(entry -> data.putIfAbsent(entry.name(), entry.data()));
    return new Entries(located.stream().map(Located::name).toList(), data);
  }

  private static <T> Reading<T> refused(Cause cause) {
    return new Reading.Refused<>(new Refusal(cause));
  }

  /// The central directory of a jar, or nothing when its end record or its headers are
  /// inconsistent.
  private static Optional<Directory> directory(byte[] jar) {
    OptionalLong found = end(jar);
    if (found.isEmpty()) {
      return Optional.empty();
    }

    long end = found.getAsLong();
    int count = u16(jar, end + 10);
    long start = u32(jar, end + 16);
    if (u16(jar, end + 4) != 0
        || u16(jar, end + 6) != 0
        || u16(jar, end + 8) != count
        || start + u32(jar, end + 12) != end) {
      return Optional.empty();
    }

    var headers = new ArrayList<Long>();
    long at = start;
    for (int i = 0; i < count; i++) {
      if (at + CENTRAL_SIZE > end || u32(jar, at) != CENTRAL_SIGNATURE) {
        return Optional.empty();
      }
      long next = at + CENTRAL_SIZE + u16(jar, at + 28) + u16(jar, at + 30) + u16(jar, at + 32);
      if (next > end) {
        return Optional.empty();
      }
      headers.add(at);
      at = next;
    }
    return at == end ? Optional.of(new Directory(start, headers)) : Optional.empty();
  }

  /// Every entry of a jar whose central directory is consistent, or nothing when an entry's name,
  /// flags, method or data break a rule.
  private static Optional<List<Located>> located(byte[] jar, Directory directory) {
    var located = new ArrayList<Located>();
    for (long at : directory.headers()) {
      Optional<Located> entry = entry(jar, at, directory.start());
      if (entry.isEmpty()) {
        return Optional.empty();
      }
      located.add(entry.get());
    }
    return Optional.of(located);
  }

  /// The offset of the end of central directory record: the greatest at which the jar holds its
  /// signature and the record with its comment ends the jar.
  private static OptionalLong end(byte[] jar) {
    for (long at = (long) jar.length - END_SIZE; at >= 0; at--) {
      if (u32(jar, at) == END_SIGNATURE && at + END_SIZE + u16(jar, at + 20) == jar.length) {
        return OptionalLong.of(at);
      }
    }
    return OptionalLong.empty();
  }

  /// The entry of the central directory header at an offset, which lies wholly before the end of
  /// central directory record.
  private static Optional<Located> entry(byte[] jar, long at, long directory) {
    int flags = u16(jar, at + 8);
    int method = u16(jar, at + 10);
    long crc = u32(jar, at + 16);
    long compressed = u32(jar, at + 20);
    long size = u32(jar, at + 24);
    var central =
        new Span(
            Math.toIntExact(at + CENTRAL_SIZE),
            Math.toIntExact(at + CENTRAL_SIZE + u16(jar, at + 28)));
    long local = u32(jar, at + 42);
    Optional<String> name = utf8(jar, central);
    if (name.isEmpty()
        || (flags & ENCRYPTED) != 0
        || (method != STORED && method != DEFLATED)
        || local + LOCAL_SIZE > directory
        || u32(jar, local) != LOCAL_SIGNATURE) {
      return Optional.empty();
    }

    long localNameEnd = local + LOCAL_SIZE + u16(jar, local + 26);
    long start = localNameEnd + u16(jar, local + 28);
    if (start + compressed > directory) {
      return Optional.empty();
    }
    var localName = new Span(Math.toIntExact(local + LOCAL_SIZE), Math.toIntExact(localNameEnd));
    var stream = new Span(Math.toIntExact(start), Math.toIntExact(start + compressed));
    Optional<byte[]> data =
        method == STORED ? stored(jar, stream, size) : inflated(jar, stream, size);
    var names = new Names(central, localName);
    return data.map(bytes -> new Located(name.get(), bytes, crc, names));
  }

  /// A stored entry's data, when its length is its uncompressed size.
  private static Optional<byte[]> stored(byte[] jar, Span stream, long size) {
    if (stream.to() - stream.from() != size) {
      return Optional.empty();
    }

    return Optional.of(Arrays.copyOfRange(jar, stream.from(), stream.to()));
  }

  /// A deflated entry's data, when its bytes are one DEFLATE stream and nothing after it that
  /// inflates to its uncompressed size.
  private static Optional<byte[]> inflated(byte[] jar, Span stream, long size) {
    try (var inflater = new Inflater(true)) {
      inflater.setInput(jar, stream.from(), stream.to() - stream.from());
      var out = new ByteArrayOutputStream();
      byte[] chunk = new byte[CHUNK];
      while (!inflater.finished()) {
        int n = inflater.inflate(chunk);
        // The call that ends an empty stream gives no bytes and needs no more input, which is the
        // end of the stream and not a stream cut short.
        if (n == 0
            && !inflater.finished()
            && (inflater.needsInput() || inflater.needsDictionary())) {
          return Optional.empty();
        }
        out.write(chunk, 0, n);
        // Stopping once the data outgrows its size bounds what a short stream can make the engine
        // hold.
        if (out.size() > size) {
          return Optional.empty();
        }
      }

      if (inflater.getRemaining() != 0 || out.size() != size) {
        return Optional.empty();
      }
      return Optional.of(out.toByteArray());
    } catch (DataFormatException _) {
      return Optional.empty();
    }
  }

  /// Whether an entry's data has the CRC-32 its central directory header gives.
  private static boolean crcMatches(Located entry) {
    var crc = new CRC32();
    crc.update(entry.data());
    return crc.getValue() == entry.crc();
  }

  /// A file name, when its bytes are well-formed UTF-8.
  private static Optional<String> utf8(byte[] jar, Span name) {
    try {
      return Optional.of(Utf8.decode(jar, name.from(), name.to() - name.from()));
    } catch (CharacterCodingException _) {
      // A name that is not UTF-8 is a jar that is not a valid zip file, an answer and not a fault.
      return Optional.empty();
    }
  }

  /// The unsigned little-endian 16-bit number at an offset the caller has bounded.
  private static int u16(byte[] jar, long at) {
    int i = Math.toIntExact(at);
    return (jar[i] & 0xff) | ((jar[i + 1] & 0xff) << 8);
  }

  /// The unsigned little-endian 32-bit number at an offset the caller has bounded.
  private static long u32(byte[] jar, long at) {
    return u16(jar, at) | (((long) u16(jar, at + 2)) << 16);
  }
}
