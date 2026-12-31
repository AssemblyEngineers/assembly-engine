package org.assemblyengine.engine.conversion.evidence;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.DigestInputStream;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.ownership.HistoryReads;
import org.assemblyengine.engine.store.FileDurability;

/// The packed original inputs. Never trust a header until the entire archive has been checked.
public final class UndoArchive {
  public static final String ARCHIVE = ".ae-world/undo.pack";
  private static final byte[] MAGIC = "AEUNDO02".getBytes(StandardCharsets.US_ASCII);

  private UndoArchive() {}

  /// Returns the exact original site header, or empty when the archive is absent.
  public static Optional<byte[]> originalHeader(WorldView layout) throws EngineIoException {
    return checked(layout).map(Checked::header);
  }

  /// Use the same reader when checking the original inventory and the header.
  public static Optional<Checked> checked(WorldView layout) throws EngineIoException {
    try {
      Path file = layout.store().resolve("undo.pack");
      if (!Files.isDirectory(layout.store(), LinkOption.NOFOLLOW_LINKS)) {
        throw new IOException("Unsafe world store.");
      }
      BasicFileAttributes info;
      try {
        info = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
      } catch (NoSuchFileException missing) {
        return Optional.empty();
      }
      ArchiveEntry.checkFile(file, info);
      var history =
          layout
              .origin()
              .flatMap(origin -> origin.declaration().legacyHistory())
              .orElseThrow(() -> new IOException("Undeclared archive."));
      var expected = new Fingerprint(history.archive());
      return Optional.of(
          HistoryReads.archive(file, expected, () -> read(file, expected, info.size())));
    } catch (IOException failure) {
      throw new EngineIoException(ARCHIVE, "Reading the undo archive", failure);
    }
  }

  /// Evidence available only after all payloads match the declared archive.
  public static final class Checked {
    private final List<ArchiveEntry> entries;
    private final byte[] header;
    private final byte[] manifest;

    private Checked(List<ArchiveEntry> entries, byte[] header, byte[] manifest) {
      this.entries = entries;
      this.header = header;
      this.manifest = manifest;
    }

    byte[] manifest() {
      return manifest.clone();
    }

    /// The verified inventory in archive order.
    public List<ArchiveEntry> entries() {
      return entries;
    }

    /// A copy of the original header bytes.
    public byte[] header() {
      return header.clone();
    }
  }

  /// Check the enclosing digest and every file separately in one pass over the payload.
  static Checked read(Path file, Fingerprint expected, long length) throws IOException {
    return read(file, expected, length, null);
  }

  /// Restore only payloads with a sealed target slot.
  public static void restore(
      Path file, Fingerprint expected, java.util.Map<ArchiveEntry, Path> slots, FileDurability disk)
      throws IOException {
    read(file, expected, Files.size(file), new Staging(slots, disk));
  }

  /// A checked archive file must have a corresponding target slot.
  private record Staging(java.util.Map<ArchiveEntry, Path> slots, FileDurability disk) {}

  /// Both uses verify the same inventory, payloads and entire archive digest.
  private static Checked read(
      Path file,
      Fingerprint expected,
      long length,
      @org.jspecify.annotations.Nullable Staging stage)
      throws IOException {
    var digest = sha256();
    try (var in =
        new DataInputStream(
            new DigestInputStream(
                new BufferedInputStream(Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)),
                digest))) {
      var entries = inventory(in, length);
      var header = new ByteArrayOutputStream();
      var ownership = new ByteArrayOutputStream();
      for (int index = 0; index < entries.size(); index++) {
        ArchiveEntry entry = entries.get(index);
        if (entry.fingerprint().isEmpty()) continue;
        if (stage == null) {
          var output =
              switch (entry.path()) {
                case "site.ae" -> header;
                case "index/manifest.json" -> ownership;
                default -> OutputStream.nullOutputStream();
              };
          transfer(entry, in, output);
        } else {
          Path slot = stage.slots().get(entry);
          if (slot == null) throw new IOException("Missing target slot: " + entry.path());
          try (var output =
              Files.newOutputStream(slot, java.nio.file.StandardOpenOption.CREATE_NEW)) {
            transfer(entry, in, output);
          }
          stage.disk().force(slot);
        }
      }
      if (in.read() != -1 || !fingerprint(digest).equals(expected)) {
        throw new IOException("Unexpected archive bytes or fingerprint.");
      }
      return new Checked(entries, header.toByteArray(), ownership.toByteArray());
    }
  }

  /// Subtract sizes from the available bytes so even a forged length cannot wrap a sum.
  private static List<ArchiveEntry> inventory(DataInputStream in, long length) throws IOException {
    if (!Arrays.equals(in.readNBytes(MAGIC.length), MAGIC))
      throw new IOException("Invalid archive magic.");
    long size = in.readLong();
    long remaining = length - MAGIC.length - Long.BYTES;
    if (size < 0 || size > remaining || size > Integer.MAX_VALUE) {
      throw new IOException("Invalid archive inventory length.");
    }
    byte[] bytes = in.readNBytes((int) size);
    if (bytes.length != size
        || !(CanonicalJson.read(bytes) instanceof ReadResult.Accepted accepted)
        || !(accepted.value() instanceof JsonArray array)) {
      throw new IOException("Invalid archive inventory.");
    }
    remaining -= size;
    var entries = new ArrayList<ArchiveEntry>();
    for (var value : array.elements()) {
      var entry = ArchiveEntry.parse(value);
      if (entry.size() > remaining) throw new IOException("Invalid archive file length.");
      remaining -= entry.size();
      entries.add(entry);
    }
    if (remaining != 0) throw new IOException("Unexpected archive length.");
    validate(entries);
    return List.copyOf(entries);
  }

  /// Every archive represents exactly one original header.
  private static void validate(List<ArchiveEntry> entries) throws IOException {
    ArchiveEntry.validate(entries);
    AcceptJournal.checkInventory(entries);
    if (entries.stream()
        .noneMatch(e -> e.path().equals("site.ae") && e.fingerprint().isPresent())) {
      throw new IOException("Missing original site.ae.");
    }
  }

  /// The caller owns the fresh staging stream. Recheck each input as it is packed.
  public static void write(Path root, List<ArchiveEntry> entries, OutputStream output)
      throws IOException {
    byte[] bytes = manifest(entries);
    var out = new DataOutputStream(output);
    out.write(MAGIC);
    out.writeLong(bytes.length);
    out.write(bytes);
    for (ArchiveEntry entry : entries) {
      Path file = root.resolve(entry.path());
      if (!entry.equals(ArchiveEntry.inspect(root, entry.path()))) {
        throw new IOException("Changed archive input: " + entry.path());
      }
      if (entry.fingerprint().isEmpty()) continue;
      try (var in = LockedInput.open(file)) {
        transfer(entry, in, out);
        if (in.read() != -1) throw new IOException("Grew during packing: " + entry.path());
      }
    }
  }

  /// The preview needs the exact future archive fingerprint without creating a staging file.
  public static ArchiveEntry describe(Path root, List<ArchiveEntry> entries) throws IOException {
    var digest = sha256();
    write(root, entries, new DigestOutputStream(OutputStream.nullOutputStream(), digest));
    long size = (long) MAGIC.length + Long.BYTES + manifest(entries).length;
    for (var entry : entries) size = Math.addExact(size, entry.size());
    return new ArchiveEntry(ARCHIVE, size, Optional.of(fingerprint(digest)));
  }

  /// The size prefix counts the UTF-8 bytes, including all JSON punctuation.
  private static byte[] manifest(List<ArchiveEntry> entries) throws IOException {
    validate(entries);
    return CanonicalJson.write(new JsonArray(entries.stream().map(ArchiveEntry::json).toList()));
  }

  /// Consume precisely one file, leaving the next payload untouched.
  private static void transfer(ArchiveEntry entry, InputStream in, OutputStream out)
      throws IOException {
    var digest = sha256();
    byte[] buffer = new byte[8192];
    long remaining = entry.size();
    while (remaining > 0) {
      int count = in.read(buffer, 0, (int) Math.min(buffer.length, remaining));
      if (count < 0) throw new IOException("Truncated file: " + entry.path());
      digest.update(buffer, 0, count);
      out.write(buffer, 0, count);
      remaining -= count;
    }
    if (!fingerprint(digest).equals(entry.fingerprint().orElseThrow())) {
      throw new IOException("Changed file: " + entry.path());
    }
  }

  /// A fresh digest for one file or the complete archive.
  private static MessageDigest sha256() {
    try {
      return MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException failure) {
      throw new IllegalStateException(failure);
    }
  }

  private static Fingerprint fingerprint(MessageDigest digest) {
    return new Fingerprint("sha256:" + HexFormat.of().formatHex(digest.digest()));
  }
}
