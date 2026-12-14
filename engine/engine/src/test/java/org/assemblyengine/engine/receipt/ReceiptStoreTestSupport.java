package org.assemblyengine.engine.receipt;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.reader.Refusal;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Parsed;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.assemblyengine.sync.protocol.TransactionState;

/// Provides the receipt fixtures shared by receipt store test owners.
final class ReceiptStoreTestSupport {
  static final String PLAN = "p-e4747f74a8ae269a";
  static final String SERVER = "sandbox";

  private ReceiptStoreTestSupport() {}

  static TransactionRequest request(String id) {
    var cell =
        new Cell(
            new Position(0, 0, 0),
            new Content.Plain("minecraft:air", Map.of()),
            new Content.Plain("minecraft:stone", Map.of()));
    return new TransactionRequest(
        PLAN + ":" + id, "minecraft:overworld", 1728600, Map.of(), List.of(List.of(cell)));
  }

  static TransactionState done(StoredReceipt receipt) {
    long cells = receipt.request().cellCount();
    String text =
        "{\"cells\":"
            + cells
            + ",\"finished_tick\":1728003,\"id\":\""
            + transactionId(receipt.sentRequest().key())
            + "\",\"key\":\""
            + receipt.sentRequest().key()
            + "\",\"state\":\"done\",\"written\":"
            + cells
            + "}";
    return switch (TransactionState.read(text.getBytes(StandardCharsets.UTF_8))) {
      case Parsed.Accepted<TransactionState> accepted -> accepted.value();
      case Parsed.Invalid<TransactionState> invalid ->
          throw new AssertionError(invalid.refusal().message());
    };
  }

  // `tx-` and the SHA-256 digest of the key.
  static String transactionId(String key) {
    String print = Fingerprint.of(key.getBytes(StandardCharsets.UTF_8)).text();
    return "tx-" + print.substring("sha256:".length());
  }

  static Refusal refusal(ReceiptStore store) throws IOException {
    return assertInstanceOf(Reading.Refused.class, store.read()).refusal();
  }

  static List<String> listing(Path directory) throws IOException {
    try (Stream<Path> entries = Files.list(directory)) {
      return entries.map(entry -> entry.getFileName().toString()).sorted().toList();
    }
  }

  // Replaces text in the receipt's `receipt.json`, which must hold it.
  static void editReceipt(Path site, String id, String from, String to) throws IOException {
    Path file = site.resolve("receipts").resolve(id).resolve("receipt.json");
    String text = Files.readString(file, StandardCharsets.UTF_8);
    assertTrue(text.contains(from), from);
    Files.writeString(file, text.replace(from, to), StandardCharsets.UTF_8);
  }
}
