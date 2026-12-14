package org.assemblyengine.engine.receipt;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Parsed;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.assemblyengine.sync.protocol.TransactionState;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Reads stores of large receipts in a JVM whose heap is small, so that a reader whose memory
/// follows more than the bytes of one request file fails with an out-of-memory error and one that
/// checks a request cell by cell does not. The reader of one apply stays within memory however many
/// large receipts the store holds, and within a few hundred bytes a cell of the largest request.
///
/// The reader runs in a separate JVM with a fixed heap and the serial collector, so that the
/// outcome depends on how much the reader keeps and not on the test JVM's heap or collector.
class ReceiptStoreHeapTest {
  private static final String PLAN = "p-e4747f74a8ae269a";
  // 40 applies of 12,000 cells each and a rollback of the first: 41 request files of about 2.1 MB.
  // A reader that parses every request and keeps what it parsed needs about 0.45 GB (385 to 448 MB,
  // about 2.9 KB a cell), more than four times this heap. The reader here needs under 4 MB, the
  // least the bisection tried. Both are measured with `-Xmx` bisection under the serial collector.
  private static final int APPLIES = 40;
  private static final int CELLS = 12_000;
  private static final int UNIT_CELLS = 4_000;
  private static final String HEAP = "-Xmx96m";
  // An apply of 160,000 cells and its rollback: two request files of about 28 MB (176 bytes a
  // cell). The reader needs about 49 MB, 306 bytes a cell: the bytes of the file it checks, 32
  // bytes a cell for the index of the apply, and the old generation that holds them, which is two
  // thirds of the heap. The heap here is 80 MB, 500 bytes a cell. A reader that builds a generic
  // JSON tree of each request needs about 609 MB, 3.8 KB a cell. Both are measured with `-Xmx`
  // bisection under the serial collector.
  private static final int LARGE_CELLS = 160_000;
  private static final String LARGE_HEAP = "-Xmx80m";
  private static final String AIR = "{\"block\":\"minecraft:air\",\"properties\":{}}";
  private static final String STAIRS =
      "{\"block\":\"minecraft:oak_stairs\",\"properties\":"
          + "{\"facing\":\"north\",\"half\":\"bottom\",\"shape\":\"straight\"}}";

  @TempDir Path site;
  @TempDir Path logs;

  /// What the reading JVM did.
  private record Outcome(int exit, String output, String explanation) {}

  private static String receiptId(int number) {
    return ReceiptStore.idOf(number);
  }

  private static TransactionRequest request(String id) {
    var air = new Content.Plain("minecraft:air", Map.of());
    var units = new ArrayList<List<Cell>>();
    for (int first = 0; first < CELLS; first += UNIT_CELLS) {
      var unit = new ArrayList<Cell>();
      for (int i = first; i < first + UNIT_CELLS; i++) {
        var stairs =
            new Content.Plain(
                "minecraft:oak_stairs",
                Map.of("facing", "north", "half", "bottom", "shape", "straight"));
        unit.add(new Cell(new Position(i % 100, i / 10_000, (i / 100) % 100), air, stairs));
      }
      units.add(unit);
    }
    return new TransactionRequest(PLAN + ":" + id, "minecraft:overworld", 1728600, Map.of(), units);
  }

  // The request that undoes `applied`: the units and each unit's cells reversed, each cell writing
  // what the apply found and expecting what it wrote.
  private static TransactionRequest reverse(TransactionRequest applied, String id) {
    var units = new ArrayList<List<Cell>>();
    for (List<Cell> unit : applied.units().reversed()) {
      var cells = new ArrayList<Cell>();
      for (Cell cell : unit.reversed()) {
        cells.add(new Cell(cell.at(), cell.write(), cell.expect()));
      }
      units.add(cells);
    }
    return new TransactionRequest(
        PLAN + ":" + id, applied.dimension(), applied.notAfterTick(), applied.masks(), units);
  }

  private static TransactionState done(String key, int cells) {
    String digest =
        Fingerprint.of(key.getBytes(StandardCharsets.UTF_8)).text().substring("sha256:".length());
    String text =
        "{\"cells\":"
            + cells
            + ",\"finished_tick\":1728003,\"id\":\"tx-"
            + digest
            + "\",\"key\":\""
            + key
            + "\",\"state\":\"done\",\"written\":"
            + cells
            + "}";
    return switch (TransactionState.read(text.getBytes(StandardCharsets.UTF_8))) {
      case Parsed.Accepted<TransactionState> accepted -> accepted.value();
      case Parsed.Invalid<TransactionState> invalid ->
          throw new AssertionError(invalid.refusal().message());
    };
  }

  /// The program of the reading JVM: reads the store of the site given and says what it found.
  static final class Reader {
    private Reader() {}

    /// Exits 0 for an accepted store, 2 for a refused one.
    public static void main(String[] arguments) throws IOException {
      var store = new ReceiptStore(Path.of(arguments[0]));
      Reading<List<StoredReceipt>> reading = store.read();
      if (reading instanceof Reading.Accepted<List<StoredReceipt>> accepted) {
        System.out.println("accepted " + accepted.value().size());
        if (arguments.length > 1) {
          System.out.println(
              "hit "
                  + store.hasCellIn(
                      accepted.value().getFirst(),
                      "minecraft:overworld",
                      Set.of(new Position(99, 15, 99))));
        }
      } else {
        var refused = (Reading.Refused<List<StoredReceipt>>) reading;
        System.out.println(
            "refused " + refused.refusal().cause().text() + " " + refused.refusal().reason());
        System.exit(2);
      }
    }
  }

  @Test
  void readsAStoreOfLargeReceiptsAndARollbackOfOneInASmallHeap()
      throws IOException, InterruptedException {
    var store = new ReceiptStore(site);
    TransactionRequest first = null;
    for (int i = 1; i <= APPLIES; i++) {
      StoredReceipt prepared =
          store.prepare(PLAN, "sandbox", List.of(), ReceiptStoreHeapTest::request);
      TransactionRequest sent = request(prepared.id());
      store.complete(prepared, new StoredReceipt.Status.Done(done(sent.key(), CELLS)));
      if (i == 1) {
        first = sent;
      }
    }
    writeRollbackOfFirst(first);

    Outcome outcome = readInAnotherJvm(HEAP);

    assertEquals(0, outcome.exit(), outcome.explanation());
    assertEquals("accepted " + (APPLIES + 1) + "\n", outcome.output(), outcome.explanation());
  }

  // The peak follows the cells of the largest request, and a cell costs the reader far less than a
  // kilobyte, with the rollback checked against the apply it names.
  @Test
  void readsAnApplyAndItsRollbackWithinHalfAKilobyteACell()
      throws IOException, InterruptedException {
    String apply = receiptId(1);
    String rollback = receiptId(2);
    String applyPrint = writeLargeRequest(apply, false);
    String rollbackPrint = writeLargeRequest(rollback, true);
    writeReceipt(apply, largeApplyReceipt(apply, applyPrint, ""));
    writeReceipt(rollback, rollbackReceipt(rollback, rollbackPrint));

    Outcome outcome = readInAnotherJvm(LARGE_HEAP);

    assertEquals(0, outcome.exit(), outcome.explanation());
    assertEquals("accepted 2\n", outcome.output(), outcome.explanation());
  }

  @Test
  void queriesTheLargeRequestInTheSameConstrainedHeap() throws IOException, InterruptedException {
    String apply = receiptId(1);
    String print = writeLargeRequest(apply, false);
    writeReceipt(apply, largeApplyReceipt(apply, print, ""));

    Outcome outcome = readInAnotherJvm(LARGE_HEAP, "query");

    assertEquals(0, outcome.exit(), outcome.explanation());
    assertEquals("accepted 1\nhit true\n", outcome.output(), outcome.explanation());
  }

  // An apply receipt that keeps a support for each of its cells, as blocks planted on terrain do,
  // costs the reader no more than the bytes of its file and does not grow the heap with the count
  // of supports it keeps, as a reader that holds each receipt's supports does.
  @Test
  void readsAnApplyAndItsRollbackWhenTheApplyHasASupportForEachCell()
      throws IOException, InterruptedException {
    String apply = receiptId(1);
    String rollback = receiptId(2);
    String applyPrint = writeLargeRequest(apply, false);
    String rollbackPrint = writeLargeRequest(rollback, true);
    writeReceipt(apply, largeApplyReceipt(apply, applyPrint, ",\"supports\":" + supportsText()));
    writeReceipt(rollback, rollbackReceipt(rollback, rollbackPrint));

    Outcome outcome = readInAnotherJvm(LARGE_HEAP);

    assertEquals(0, outcome.exit(), outcome.explanation());
    assertEquals("accepted 2\n", outcome.output(), outcome.explanation());
  }

  // The `receipt.json` of the large apply, a done receipt, with the members after `state` that the
  // text gives.
  private static String largeApplyReceipt(String id, String requestPrint, String last) {
    return "{\"kind\":\"apply\",\"plan_id\":\""
        + PLAN
        + "\",\"receipt_id\":\""
        + id
        + "\",\"request\":\""
        + requestPrint
        + "\",\"result\":"
        + new String(done(PLAN + ":" + id, LARGE_CELLS).toBytes(), StandardCharsets.UTF_8)
        + ",\"server\":\"sandbox\",\"state\":\"done\""
        + last
        + "}";
  }

  // A support for each cell of the large request, 16 cells below it and so outside the request:
  // the cell numbered i is at `(i % 100, i / 10_000, (i / 100) % 100)`, and the supports ascend by
  // y, then z, then x, as an apply receipt keeps them.
  private static String supportsText() {
    var text = new StringBuilder("[");
    for (int i = 0; i < LARGE_CELLS; i++) {
      text.append(i == 0 ? "" : ",")
          .append("[")
          .append(i % 100)
          .append(",")
          .append(i / 10_000 - 16)
          .append(",")
          .append((i / 100) % 100)
          .append("]");
    }
    return text.append("]").toString();
  }

  // The reading JVM's outcome. Notes the JVM prints on its own, such as the one for
  // `JDK_JAVA_OPTIONS`, go to stderr and must not change what is asserted, so stderr only explains
  // a failure.
  private Outcome readInAnotherJvm(String heap) throws IOException, InterruptedException {
    return readInAnotherJvm(heap, new String[0]);
  }

  private Outcome readInAnotherJvm(String heap, String... arguments)
      throws IOException, InterruptedException {
    Path errors = logs.resolve("reader-stderr.txt");
    var command =
        new ArrayList<>(
            List.of(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                heap,
                "-XX:+UseSerialGC",
                "-cp",
                System.getProperty("java.class.path"),
                Reader.class.getName(),
                site.toString()));
    command.addAll(List.of(arguments));

    Process process = new ProcessBuilder(command).redirectError(errors.toFile()).start();
    String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    int exit = process.waitFor();
    return new Outcome(exit, output, output + Files.readString(errors, StandardCharsets.UTF_8));
  }

  // The rollback receipt of the first apply, written by hand: its request, and its `receipt.json`
  // in the state `prepared`, as `prepareRollback` leaves it.
  private void writeRollbackOfFirst(TransactionRequest first) throws IOException {
    String id = receiptId(APPLIES + 1);
    byte[] request = reverse(first, id).toBytes();
    Path directory = Files.createDirectory(site.resolve("receipts").resolve(id));
    Files.write(directory.resolve("request.json"), request);
    writeReceipt(id, rollbackReceipt(id, Fingerprint.of(request).text()));
  }

  private static String rollbackReceipt(String id, String requestFingerprint) {
    return "{\"kind\":\"rollback\",\"plan_id\":\""
        + PLAN
        + "\",\"receipt_id\":\""
        + id
        + "\",\"request\":\""
        + requestFingerprint
        + "\",\"rolls_back\":\""
        + receiptId(1)
        + "\",\"server\":\"sandbox\",\"state\":\"prepared\"}";
  }

  private void writeReceipt(String id, String receipt) throws IOException {
    Path directory = site.resolve("receipts").resolve(id);
    Files.writeString(directory.resolve("receipt.json"), receipt, StandardCharsets.UTF_8);
  }

  // Writes the canonical bytes of an apply request of `LARGE_CELLS` cells, or of its rollback, as
  // text, because building that many cells as a model would need more heap than the test has. Each
  // cell is air to a stair, and the position of the cell numbered i is the one in `request`. The
  // rollback has the cells in the reverse order with `expect` and `write` swapped, in units of
  // `UNIT_CELLS`, which reverses the units and each unit's cells.
  // Returns the fingerprint of the file.
  private String writeLargeRequest(String id, boolean rollback) throws IOException {
    Path directory = Files.createDirectories(site.resolve("receipts").resolve(id));
    Path file = directory.resolve("request.json");
    try (BufferedWriter out = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
      out.write(
          "{\"dimension\":\"minecraft:overworld\",\"key\":\""
              + PLAN
              + ":"
              + id
              + "\",\"masks\":{},\"not_after_tick\":1728600,\"units\":[");
      for (int unit = 0; unit < LARGE_CELLS / UNIT_CELLS; unit++) {
        out.write(unit == 0 ? "[" : ",[");
        for (int c = 0; c < UNIT_CELLS; c++) {
          int number = unit * UNIT_CELLS + c;
          out.write(cellText(rollback ? LARGE_CELLS - 1 - number : number, rollback, c == 0));
        }
        out.write("]");
      }
      out.write("]}");
    }

    return Fingerprint.of(Files.readAllBytes(file)).text();
  }

  private static String cellText(int i, boolean rollback, boolean firstInUnit) {
    String at = "[" + i % 100 + "," + i / 10_000 + "," + (i / 100) % 100 + "]";
    String expect = rollback ? STAIRS : AIR;
    String write = rollback ? AIR : STAIRS;
    return (firstInUnit ? "" : ",")
        + "{\"at\":"
        + at
        + ",\"expect\":"
        + expect
        + ",\"write\":"
        + write
        + "}";
  }
}
