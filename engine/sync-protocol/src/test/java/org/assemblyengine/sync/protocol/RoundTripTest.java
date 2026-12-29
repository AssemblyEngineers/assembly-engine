package org.assemblyengine.sync.protocol;

import static org.assemblyengine.sync.protocol.Bodies.accepted;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.SplittableRandom;
import java.util.function.Function;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

/// Pins that a body the models read is written back as the same canonical bytes, that the order a
/// model was built in does not change its bytes, and that reading never repairs or drops anything:
/// over many random bodies and many random edits of valid ones, every byte string a reader accepts
/// is the canonical bytes of the model it returns. The values come from seeded generators rather
/// than a property-testing library, so a failing case is reproduced from the case number in its
/// message.
class RoundTripTest {
  private static final int CASES = 1500;
  private static final long SEED = 7000;
  private static final String JSON_ALPHABET = "[]{}\":,0123456789-+. abcdefghijklmnopqrstuvwxyz_/";

  /// A body kind: a valid body of it, and a function that reads bytes and writes the model back, or
  /// answers empty when the reader refuses them.
  private record Kind(String name, String body, Function<byte[], Optional<byte[]>> rewrite) {}

  private static List<Kind> kinds() {
    return List.of(
        new Kind(
            "request",
            Bodies.REQUEST,
            rewrite(TransactionRequest::read, TransactionRequest::toBytes)),
        new Kind(
            "fidelity request",
            Bodies.FIDELITY_REQUEST,
            rewrite(TransactionRequest::read, TransactionRequest::toBytes)),
        new Kind(
            "queued", Bodies.QUEUED, rewrite(TransactionState::read, TransactionState::toBytes)),
        new Kind(
            "running", Bodies.RUNNING, rewrite(TransactionState::read, TransactionState::toBytes)),
        new Kind(
            "restoring",
            Bodies.RESTORING,
            rewrite(TransactionState::read, TransactionState::toBytes)),
        new Kind("done", Bodies.DONE, rewrite(TransactionState::read, TransactionState::toBytes)),
        new Kind(
            "cleaned", Bodies.CLEANED, rewrite(TransactionState::read, TransactionState::toBytes)),
        new Kind(
            "failed", Bodies.FAILED, rewrite(TransactionState::read, TransactionState::toBytes)),
        new Kind("snapshot", Bodies.SNAPSHOT, rewrite(Snapshot::read, Snapshot::toBytes)),
        new Kind("info", Bodies.INFO, rewrite(Info::read, Info::toBytes)),
        new Kind("registry", Bodies.REGISTRY, rewrite(Registry::read, Registry::toBytes)));
  }

  private static <T> Function<byte[], Optional<byte[]>> rewrite(
      Function<byte[], Parsed<T>> reader, Function<T, byte[]> writer) {
    return bytes -> {
      if (reader.apply(bytes) instanceof Parsed.Accepted<T> accepted) {
        return Optional.of(writer.apply(accepted.value()));
      }
      return Optional.empty();
    };
  }

  @TestFactory
  Stream<DynamicTest> validBodiesAreWrittenBackAsTheSameBytes() {
    return kinds().stream()
        .map(kind ->
            dynamicTest(
                kind.name(),
                () -> {
                  byte[] body = Bodies.bytes(kind.body());

                  Optional<byte[]> written = kind.rewrite().apply(body);

                  assertArrayEquals(body, written.orElseThrow());
                }));
  }

  @Test
  void modelsConvertToTheValueTheyWereReadFrom() {
    var request = accepted(TransactionRequest.fromJson(Bodies.json(Bodies.REQUEST)));
    var info = accepted(Info.fromJson(Bodies.json(Bodies.INFO)));
    var registry = accepted(Registry.fromJson(Bodies.json(Bodies.REGISTRY)));
    var snapshot = accepted(Snapshot.fromJson(Bodies.json(Bodies.SNAPSHOT)));
    var failed = accepted(TransactionState.fromJson(Bodies.json(Bodies.FAILED)));

    assertEquals(Bodies.json(Bodies.REQUEST), request.toJson());
    assertEquals(Bodies.json(Bodies.INFO), info.toJson());
    assertEquals(Bodies.json(Bodies.REGISTRY), registry.toJson());
    assertEquals(Bodies.json(Bodies.SNAPSHOT), snapshot.toJson());
    assertEquals(Bodies.json(Bodies.FAILED), failed.toJson());
  }

  // A mask that predicts a property and the info of the earlier version are written back as they
  // were read.
  @Test
  void aPredictingMaskAndTheEarlierInfoAreWrittenBackAsTheyWereRead() {
    String predicting =
        Bodies.REQUEST.replace(
            "\"fields\":[[\"Items\"]],", "\"fields\":[[\"Items\"]],\"predicted\":[\"shape\"],");
    String later = Bodies.INFO.replace("\"protocol\":\"0.2.0\"", "\"protocol\":\"0.3.0\"");

    TransactionRequest request = accepted(TransactionRequest.read(Bodies.bytes(predicting)));
    Info earlier = accepted(Info.read(Bodies.bytes(Bodies.INFO)));
    Info info = accepted(Info.read(Bodies.bytes(later)));

    assertEquals(List.of("shape"), request.masks().get("minecraft:grass_block").predicted());
    assertArrayEquals(Bodies.bytes(predicting), request.toBytes());
    assertFalse(earlier.takesPredicted());
    assertArrayEquals(Bodies.bytes(Bodies.INFO), earlier.toBytes());
    assertTrue(info.takesPredicted());
    assertArrayEquals(Bodies.bytes(later), info.toBytes());
    assertFalse(info.takesRunningWater());
    Info current = accepted(Info.read(Bodies.bytes(later.replace("0.3.0", "0.4.0"))));
    assertTrue(current.takesPredicted());
    assertTrue(current.takesRunningWater());
  }

  // Members are written in code point order of their keys, whatever order a model's
  // maps were built in.
  @Test
  void theOrderMapsWereBuiltInDoesNotChangeTheBytes() {
    TransactionRequest request = accepted(TransactionRequest.read(Bodies.bytes(Bodies.REQUEST)));
    Info info = accepted(Info.read(Bodies.bytes(Bodies.INFO)));
    Registry registry = accepted(Registry.read(Bodies.bytes(Bodies.REGISTRY)));
    Info.Settings settings = info.settings();

    var reversedRequest =
        new TransactionRequest(
            request.key(),
            request.dimension(),
            request.notAfterTick(),
            reversed(request.masks()),
            request.units());
    var reversedSettings =
        new Info.Settings(
            settings.randomTickSpeed(),
            settings.backupSchedule(),
            reversed(settings.forceloaded()),
            settings.tileDrops(),
            settings.transactionItemDrops(),
            settings.saving());
    var reversedInfo =
        new Info(
            info.mod(),
            info.game(),
            info.tick(),
            info.dimensions(),
            info.protectionVersion(),
            info.scratchBox(),
            reversedSettings,
            info.protocol());
    var reversedRegistry =
        new Registry(registry.game(), reversed(registry.mods()), reversed(registry.blocks()));

    assertArrayEquals(request.toBytes(), reversedRequest.toBytes());
    assertArrayEquals(info.toBytes(), reversedInfo.toBytes());
    assertArrayEquals(registry.toBytes(), reversedRegistry.toBytes());
  }

  // Random valid requests and snapshots are written, read back as an equal
  // model and written again as the same bytes.
  @Test
  void randomModelsRoundTrip() {
    for (int i = 0; i < CASES; i++) {
      var generator = new ModelGenerator(SEED + i);
      TransactionRequest request = generator.request();
      Snapshot snapshot = generator.snapshot();

      byte[] requestBytes = request.toBytes();
      byte[] snapshotBytes = snapshot.toBytes();

      assertEquals(request, accepted(TransactionRequest.read(requestBytes)), "request, case " + i);
      assertEquals(snapshot, accepted(Snapshot.read(snapshotBytes)), "snapshot, case " + i);
      assertArrayEquals(
          requestBytes, accepted(TransactionRequest.read(requestBytes)).toBytes(), "case " + i);
    }
  }

  // After a random edit of a valid body, a reader refuses it or accepts it as
  // the canonical bytes of a model, so nothing is repaired, dropped or reordered.
  @Test
  void editedBodiesAreRefusedOrAreTheCanonicalBytesOfTheirModel() {
    int refused = 0;
    int accepted = 0;
    for (int i = 0; i < CASES; i++) {
      for (Kind kind : kinds()) {
        byte[] edited = edit(Bodies.bytes(kind.body()), new SplittableRandom(SEED + i));

        Optional<byte[]> written = kind.rewrite().apply(edited);

        if (written.isPresent()) {
          accepted++;
          assertArrayEquals(edited, written.get(), kind.name() + ", case " + i);
        } else {
          refused++;
        }
      }
    }

    assertTrue(refused > accepted, "most edits should be refused, " + refused + " were");
    assertTrue(accepted > 0, "some edits should still be valid bodies");
  }

  private static <V> Map<String, V> reversed(Map<String, V> map) {
    var entries = new ArrayList<>(map.entrySet());
    Collections.reverse(entries);
    var back = new LinkedHashMap<String, V>();
    for (Map.Entry<String, V> entry : entries) {
      back.put(entry.getKey(), entry.getValue());
    }
    return back;
  }

  // One edit: replace a byte, delete one, insert one, or swap two neighbors.
  private static byte[] edit(byte[] bytes, SplittableRandom random) {
    var edited = new ArrayList<Byte>();
    for (byte b : bytes) {
      edited.add(b);
    }

    int at = random.nextInt(edited.size());
    byte letter = (byte) JSON_ALPHABET.charAt(random.nextInt(JSON_ALPHABET.length()));
    switch (random.nextInt(4)) {
      case 0 -> edited.set(at, letter);
      case 1 -> edited.remove(at);
      case 2 -> edited.add(at, letter);
      default -> Collections.swap(edited, at, Math.min(at + 1, edited.size() - 1));
    }

    byte[] result = new byte[edited.size()];
    for (int i = 0; i < result.length; i++) {
      result[i] = edited.get(i);
    }

    return result;
  }
}
