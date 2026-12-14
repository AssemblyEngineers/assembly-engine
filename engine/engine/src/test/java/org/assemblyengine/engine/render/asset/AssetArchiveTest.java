package org.assemblyengine.engine.render.asset;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins what opening an asset archive reads into memory: the blockstate, model and texture entries
/// and nothing else, each at most 64 MiB and all of them at most 512 MiB once inflated, and that an
/// entry that cannot be read makes the file unreadable as a zip file.
class AssetArchiveTest {
  private static final int MOST_BYTES = 67_108_864;
  private static final String TEXTURE = "assets/minecraft/textures/block/zeros.png";
  // Half the bound on an entry, so that 16 such entries inflate to 536,870,912 bytes together, the
  // bound on the total, each well within its own.
  private static final int HALF_BOUND = MOST_BYTES / 2;
  private static final int AT_THE_TOTAL = 16;
  private static final String HEAP = "-Xmx1g";

  @TempDir Path directory;

  private Outcome<AssetArchive> open(byte[] zip) throws IOException {
    Path file = directory.resolve("assets.zip");
    Files.write(file, zip);

    return AssetArchive.open("assets.zip", file);
  }

  private static AssetArchive done(Outcome<AssetArchive> outcome) {
    Object value = assertInstanceOf(Outcome.Done.class, outcome);

    return assertInstanceOf(AssetArchive.class, ((Outcome.Done<?>) value).value());
  }

  private static Outcome.Refused<?> refused(Outcome<AssetArchive> outcome) {
    Object value = assertInstanceOf(Outcome.Refused.class, outcome);

    return (Outcome.Refused<?>) value;
  }

  private static byte[] zip(String... names) throws IOException {
    var bytes = new ByteArrayOutputStream();
    try (var zip = new ZipOutputStream(bytes)) {
      for (String name : names) {
        zip.putNextEntry(new ZipEntry(name));
        if (!name.endsWith("/")) {
          zip.write(name.getBytes(StandardCharsets.UTF_8));
        }

        zip.closeEntry();
      }
    }

    return bytes.toByteArray();
  }

  /// Changes one ignored entry into a duplicate before damaging a later selected entry.
  private static byte[] duplicateIgnoredBeforeDamagedSelected() throws IOException {
    String firstIgnored = "assets/a/lang/a.json";
    String duplicateIgnored = "assets/a/lang/b.json";
    String selected = "assets/a/models/c.json";
    byte[] file = zip(firstIgnored, duplicateIgnored, selected);
    byte[] bytes =
        new String(file, StandardCharsets.ISO_8859_1)
            .replace(duplicateIgnored, firstIgnored)
            .getBytes(StandardCharsets.ISO_8859_1);

    for (int offset = 0; offset < bytes.length - 30; offset++) {
      if (bytes[offset] != 0x50
          || bytes[offset + 1] != 0x4b
          || bytes[offset + 2] != 0x03
          || bytes[offset + 3] != 0x04) {
        continue;
      }

      int nameLength =
          Byte.toUnsignedInt(bytes[offset + 26]) | Byte.toUnsignedInt(bytes[offset + 27]) << 8;
      int extraLength =
          Byte.toUnsignedInt(bytes[offset + 28]) | Byte.toUnsignedInt(bytes[offset + 29]) << 8;
      String name = new String(bytes, offset + 30, nameLength, StandardCharsets.UTF_8);

      if (name.equals(selected)) {
        bytes[offset + 30 + nameLength + extraLength] = (byte) 0xFF;

        return bytes;
      }
    }

    throw new AssertionError("selected entry was not found");
  }

  /// A zip file of one entry of `size` zero bytes, which deflate to a few kilobytes. The writer
  /// records the entry's sizes in a data descriptor after its data and in the central directory.
  private static byte[] zeros(String name, int size) throws IOException {
    var bytes = new ByteArrayOutputStream();
    try (var zip = new ZipOutputStream(bytes)) {
      zip.putNextEntry(new ZipEntry(name));
      byte[] block = new byte[1 << 16];
      for (int left = size; left > 0; left -= block.length) {
        zip.write(block, 0, Math.min(left, block.length));
      }

      zip.closeEntry();
    }

    return bytes.toByteArray();
  }

  /// An entry of zero bytes: its name and how many.
  private record Zeros(String name, int size) {}

  /// Writes `assets.zip` with the entries in order, streaming the zeros so that the test holds no
  /// entry. Zeros deflate about a thousand to one, so 512 MiB of them take about 520 KB.
  private Path zerosFile(List<Zeros> entries) throws IOException {
    Path file = directory.resolve("assets.zip");
    byte[] block = new byte[1 << 20];

    try (var zip = new ZipOutputStream(Files.newOutputStream(file))) {
      for (Zeros entry : entries) {
        zip.putNextEntry(new ZipEntry(entry.name()));
        for (int left = entry.size(); left > 0; left -= block.length) {
          zip.write(block, 0, Math.min(left, block.length));
        }

        zip.closeEntry();
      }
    }

    return file;
  }

  /// The 16 textures of half the bound on an entry that inflate to the bound on the total, in a
  /// list a test may add to.
  private static List<Zeros> texturesAtTheTotal() {
    var textures = new ArrayList<Zeros>();
    for (int i = 0; i < AT_THE_TOTAL; i++) {
      textures.add(new Zeros("assets/a/textures/" + i + ".png", HALF_BOUND));
    }

    return textures;
  }

  /// Makes every entry of a file a [ZipOutputStream] wrote record `size` as its size, in the
  /// central directory and in its data descriptor, leaving its data as it was.
  private static byte[] recording(byte[] file, int size) {
    var buffer = ByteBuffer.wrap(file).order(ByteOrder.LITTLE_ENDIAN);
    int end = file.length - 22;
    int count = Short.toUnsignedInt(buffer.getShort(end + 10));
    int central = buffer.getInt(end + 16);

    for (int i = 0; i < count; i++) {
      int compressed = buffer.getInt(central + 20);
      int local = buffer.getInt(central + 42);
      int descriptor = local + 30 + buffer.getShort(local + 26) + buffer.getShort(local + 28);
      descriptor += compressed;

      assertEquals(0x08074b50, buffer.getInt(descriptor));

      buffer.putInt(central + 24, size);
      buffer.putInt(descriptor + 12, size);

      int variable = buffer.getShort(central + 28) + buffer.getShort(central + 30);
      central += 46 + variable + buffer.getShort(central + 32);
    }

    return file;
  }

  /// What the opening JVM printed and how it exited, with its stderr to explain a failure.
  private record Opening(int exit, String output, String explanation) {}

  /// The program of the opening JVM: opens the archive at the path given and says what it read.
  static final class Opener {
    private Opener() {}

    /// Prints `usable`, the count of entries read and their bytes, or `unusable` and the cause.
    public static void main(String[] arguments) throws IOException {
      String line =
          switch (AssetArchive.open("assets.zip", Path.of(arguments[0]))) {
            case Outcome.Done<AssetArchive> done ->
                "usable "
                    + done.value().entries().size()
                    + " "
                    + done.value().entries().values().stream()
                        .mapToLong(bytes -> bytes.length)
                        .sum();
            case Outcome.Refused<AssetArchive> refused ->
                "unusable " + refused.findings().getFirst().cause().text();
          };

      System.out.print(line + "\n");
    }
  }

  // Opens an archive in a JVM of its own with a fixed heap and the serial collector, so that the
  // outcome depends on what opening holds and not on the test JVM's heap. Entries that keep the
  // bound on their total hold up to 512 MiB, and the heap leaves room for that and for the copy
  // `readNBytes` makes of one entry.
  private Opening openInAnotherJvm(Path file) throws IOException, InterruptedException {
    Path errors = directory.resolve("opener-stderr.txt");
    Process process =
        new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                HEAP,
                "-XX:+UseSerialGC",
                "-cp",
                System.getProperty("java.class.path"),
                Opener.class.getName(),
                file.toString())
            .redirectError(errors.toFile())
            .start();

    String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    int exit = process.waitFor();

    return new Opening(exit, output, output + Files.readString(errors, StandardCharsets.UTF_8));
  }

  @Test
  void theBlockstateModelAndTextureEntriesAreReadWithTheirBytesAndNoOtherEntryIs()
      throws IOException {
    byte[] file =
        zip(
            "pack.mcmeta",
            "pack.png",
            "assets/",
            "assets/minecraft/",
            "assets/minecraft/blockstates/stone.json",
            "assets/minecraft/models/block/stone.json",
            "assets/mod/textures/a.png",
            "assets/a/b/models/c.json",
            "assets//textures/.png",
            "assets/a:b/textures/c.png",
            "assets/minecraft/lang/en_us.json",
            "assets/minecraft/textures/block/stone.png.mcmeta",
            "assets/minecraft/models/block/stone.png",
            "assets/minecraft/textures/block/stone.json",
            "assets/models/stone.json",
            "data/minecraft/loot_tables/stone.json",
            "net/Thing.class");

    var usable = done(open(file));

    assertEquals(Fingerprint.of(file).text(), usable.fingerprint());
    assertEquals(
        List.of(
            "assets//textures/.png",
            "assets/a/b/models/c.json",
            "assets/a:b/textures/c.png",
            "assets/minecraft/blockstates/stone.json",
            "assets/minecraft/models/block/stone.json",
            "assets/mod/textures/a.png"),
        usable.entries().keySet().stream().sorted().toList());
    assertArrayEquals(
        "assets/mod/textures/a.png".getBytes(StandardCharsets.UTF_8),
        usable.entries().get("assets/mod/textures/a.png"));
  }

  @Test
  void anEntryWhoseDataIsDamagedMakesTheFileUnreadableAsAZipFile() throws IOException {
    String name = "assets/a/models/b.json";
    byte[] file = zip(name);
    // The entry's data starts after its 30-byte local header and its name. A first byte of all ones
    // opens a deflate block of the type the format leaves unused.
    file[30 + name.length()] = (byte) 0xFF;

    var unusable = refused(open(file));

    assertEquals(Cause.NOT_A_ZIP, unusable.findings().getFirst().cause());
  }

  @Test
  void anEntryTheRunDoesNotReadIsNotInflatedSoItsDamageGoesUnseen() throws IOException {
    String name = "assets/a/lang/b.json";
    byte[] file = zip(name);
    file[30 + name.length()] = (byte) 0xFF;

    var usable = done(open(file));

    assertEquals(List.of(), List.copyOf(usable.entries().keySet()));
  }

  @Test
  void duplicateIgnoredEntryPrecedesDamageInLaterSelectedEntry() throws IOException {
    var unusable = refused(open(duplicateIgnoredBeforeDamagedSelected()));

    assertEquals(Cause.DUPLICATE_ENTRY, unusable.findings().getFirst().cause());
  }

  @Test
  void anEntryAByteUnderTheBoundIsRead() throws IOException {
    var usable = done(open(zeros(TEXTURE, MOST_BYTES - 1)));

    assertEquals(MOST_BYTES - 1, usable.entries().get(TEXTURE).length);
  }

  @Test
  void anEntryAtTheBoundIsRead() throws IOException {
    var usable = done(open(zeros(TEXTURE, MOST_BYTES)));

    assertEquals(MOST_BYTES, usable.entries().get(TEXTURE).length);
  }

  @Test
  void anEntryAByteOverTheBoundRefusesTheRun() throws IOException {
    var unusable = refused(open(zeros(TEXTURE, MOST_BYTES + 1)));

    assertEquals(
        new Finding.Named(Code.RENDER_ASSETS, Cause.ENTRY_TOO_LARGE, Place.NONE, "assets.zip"),
        unusable.findings().getFirst());
  }

  // No heap holds an entry past the largest array, so this fails unless the read stops at the
  // bound. The zeros are streamed to the file, which deflates them to about 2 MB.
  @Test
  void anEntryPastTheLargestArrayRefusesTheRunWithoutBeingHeld() throws IOException {
    long size = Integer.MAX_VALUE + 1L;
    Path file = directory.resolve("assets.zip");

    try (var zip = new ZipOutputStream(Files.newOutputStream(file))) {
      zip.putNextEntry(new ZipEntry(TEXTURE));
      byte[] block = new byte[1 << 20];
      for (long left = size; left > 0; left -= block.length) {
        zip.write(block, 0, (int) Math.min(left, block.length));
      }

      zip.closeEntry();
    }

    var unusable = refused(AssetArchive.open("assets.zip", file));

    assertEquals(Cause.ENTRY_TOO_LARGE, unusable.findings().getFirst().cause());
  }

  @Test
  void anEntryWhoseRecordedSizeUnderstatesItsDataIsCountedOnItsData() throws IOException {
    var unusable = refused(open(recording(zeros(TEXTURE, MOST_BYTES + 1), 1)));

    assertEquals(Cause.ENTRY_TOO_LARGE, unusable.findings().getFirst().cause());
  }

  @Test
  void anEntryWhoseRecordedSizeOverstatesItsDataIsCountedOnItsData() throws IOException {
    var usable = done(open(recording(zeros(TEXTURE, 16), MOST_BYTES + 1)));

    assertEquals(16, usable.entries().get(TEXTURE).length);
  }

  @Test
  void anEntryTheRunDoesNotReadMayInflatePastTheBound() throws IOException {
    var usable = done(open(zeros("assets/minecraft/lang/en_us.json", MOST_BYTES + 1)));

    assertFalse(usable.entries().containsKey("assets/minecraft/lang/en_us.json"));
  }

  @Test
  void entriesThatTogetherInflateToTheTotalBoundAreRead() throws IOException, InterruptedException {
    Path file = zerosFile(texturesAtTheTotal());

    Opening opening = openInAnotherJvm(file);

    assertEquals(0, opening.exit(), opening.explanation());
    assertEquals("usable 16 536870912\n", opening.output(), opening.explanation());
  }

  @Test
  void entriesEachWithinTheirBoundThatTogetherInflateAByteMoreRefuseTheRun()
      throws IOException, InterruptedException {
    List<Zeros> entries = texturesAtTheTotal();
    entries.add(new Zeros("assets/a/models/one.json", 1));

    Path file = zerosFile(entries);

    Opening opening = openInAnotherJvm(file);

    assertEquals(0, opening.exit(), opening.explanation());
    assertEquals("unusable entries_too_large\n", opening.output(), opening.explanation());
  }

  @Test
  void anEntryTheRunDoesNotReadCountsTowardNoTotal() throws IOException, InterruptedException {
    // First, so that the textures after it would pass the total if it counted.
    List<Zeros> entries = texturesAtTheTotal();
    entries.addFirst(new Zeros("assets/a/lang/en_us.json", HALF_BOUND));

    Path file = zerosFile(entries);

    Opening opening = openInAnotherJvm(file);

    assertEquals(0, opening.exit(), opening.explanation());
    assertEquals("usable 16 536870912\n", opening.output(), opening.explanation());
  }

  @Test
  void entriesWhoseRecordedSizesUnderstateTheirDataAreCountedOnTheirData()
      throws IOException, InterruptedException {
    List<Zeros> entries = texturesAtTheTotal();
    entries.add(new Zeros("assets/a/models/one.json", 1));

    Path file = zerosFile(entries);
    Files.write(file, recording(Files.readAllBytes(file), 1));

    Opening opening = openInAnotherJvm(file);

    assertEquals(0, opening.exit(), opening.explanation());
    assertEquals("unusable entries_too_large\n", opening.output(), opening.explanation());
  }
}
