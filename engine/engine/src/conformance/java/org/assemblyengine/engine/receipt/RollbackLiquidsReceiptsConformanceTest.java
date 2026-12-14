package org.assemblyengine.engine.receipt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.reader.Abort;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.reader.Refusal;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/// Runs the receipt cases and the reading cases under
/// `engine/conformance/fixtures/rollback-liquids` through the receipt reader. A receipt case holds
/// one receipt and the request it names, which the reader checks alone: it accepts the receipt, or
/// refuses it for its `rollback_order`. A reading case holds a rollback receipt and the apply
/// receipt it names, each with its request, which are laid out as a store of two receipts and read
/// as a store, so that the rollback receipt's units are held to the named receipt's order. The plan
/// cases run in the plan package.
class RollbackLiquidsReceiptsConformanceTest {
  private static final Path FIXTURES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "rollback-liquids");
  private static final Pattern RECEIPT_ID = Pattern.compile("\"receipt_id\":\"(r-[0-9]{12})\"");
  private static final String SCHEMA = "shape: refused by the schema";
  private static final String PERMUTATION =
      "shape: refused, rollback_order is not a permutation of the positions of the units";
  private static final String UNITS =
      "shape: refused, the units are not the named receipt's undos in its order";

  @TestFactory
  Stream<DynamicTest> everyReceiptAndReadingCase() throws IOException {
    List<Path> cases;
    try (Stream<Path> entries = Files.list(FIXTURES)) {
      cases =
          entries
              .filter(Files::isDirectory)
              .filter(entry -> Files.exists(entry.resolve("receipt.json")))
              .sorted()
              .toList();
    }

    assertFalse(cases.isEmpty(), "the rollback liquids fixtures hold no receipt case");
    return cases.stream().map(each -> dynamicTest(each.getFileName().toString(), () -> run(each)));
  }

  private static void run(Path directory) throws IOException {
    String expected = Files.readString(directory.resolve("expected.txt"), StandardCharsets.UTF_8);
    String outcome =
        Files.exists(directory.resolve("named-receipt.json"))
            ? reading(directory)
            : receipt(directory);

    assertEquals(expected, outcome + "\n");
  }

  // The outcome of reading the one receipt of the case against the request it names, if it names
  // one. A refusal is held to be for the rollback order, so that a receipt refused for another
  // reason does not pass as the case.
  private static String receipt(Path directory) throws IOException {
    byte[] receipt = Files.readAllBytes(directory.resolve("receipt.json"));
    Optional<byte[]> request =
        Files.exists(directory.resolve("request.json"))
            ? Optional.of(Files.readAllBytes(directory.resolve("request.json")))
            : Optional.empty();

    try {
      ReceiptFiles.read(
          idOf(receipt),
          receipt,
          new ReceiptFiles.RequestBytes(request),
          new ReceiptReading.Context(""));
    } catch (Abort e) {
      Refusal refusal = e.refusal();
      assertTrue(refusal.reason().contains("rollback_order"), refusal.reason());

      return refusal.cause() == Cause.INCONSISTENT ? PERMUTATION : SCHEMA;
    }

    return "shape: accepted";
  }

  // The outcome of reading a store of the named receipt and the rollback receipt of the case.
  private static String reading(Path directory) throws IOException {
    Path site = Files.createTempDirectory("rollback-liquids");
    try {
      lay(site, directory, "named-receipt.json", "named-request.json");
      lay(site, directory, "receipt.json", "request.json");

      return switch (new ReceiptStore(site).read()) {
        case Reading.Accepted<List<StoredReceipt>> _ -> "shape: accepted";
        case Reading.Refused<List<StoredReceipt>> refused -> {
          Refusal refusal = refused.refusal();
          assertEquals(Cause.INCONSISTENT, refusal.cause(), refusal.reason());
          assertTrue(refusal.reason().contains("units are not the units of"), refusal.reason());

          yield UNITS;
        }
      };
    } finally {
      delete(site);
    }
  }

  // Lays the receipt and its request out as the directory of the receipt's id in the store.
  private static void lay(Path site, Path directory, String receipt, String request)
      throws IOException {
    byte[] bytes = Files.readAllBytes(directory.resolve(receipt));
    Path laid = site.resolve(ReceiptStore.RECEIPTS).resolve(idOf(bytes));

    Files.createDirectories(laid);
    Files.write(laid.resolve("receipt.json"), bytes);
    Files.copy(directory.resolve(request), laid.resolve("request.json"));
  }

  private static String idOf(byte[] receipt) {
    Matcher id = RECEIPT_ID.matcher(new String(receipt, StandardCharsets.UTF_8));

    assertTrue(id.find(), "the receipt names its id");
    return id.group(1);
  }

  private static void delete(Path directory) throws IOException {
    try (Stream<Path> walk = Files.walk(directory)) {
      for (Path path : walk.sorted(Comparator.reverseOrder()).toList()) {
        Files.delete(path);
      }
    }
  }
}
