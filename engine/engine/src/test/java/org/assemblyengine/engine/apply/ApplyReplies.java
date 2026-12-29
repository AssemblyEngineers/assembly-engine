package org.assemblyengine.engine.apply;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.apply.ScriptedMod.Reply;
import org.assemblyengine.engine.command.ApplyOutcome;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.sync.protocol.Info;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.Refusal;
import org.assemblyengine.sync.protocol.RefusalCode;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.sync.protocol.ScratchBox;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.TransactionState;

/// Protocol replies and transaction identities for apply tests.
final class ApplyReplies {
  static final Info.Settings SETTINGS =
      new Info.Settings(3, "daily at 04:00", Map.of(), true, false, true);
  // The version of the protection list each scripted sandbox reports holding.
  static final long PROTECTION_VERSION = 2;

  private ApplyReplies() {}

  static Reply answer(Registry dump) {
    return new Reply(200, new String(dump.toBytes(), StandardCharsets.UTF_8));
  }

  static Reply answer(Snapshot snapshot) {
    return new Reply(200, new String(snapshot.toBytes(), StandardCharsets.UTF_8));
  }

  static String id(int number) {
    return String.format(Locale.ROOT, "r-%012d", number);
  }

  static Reply state(String key, long cells, int status, long written, Progress progress) {
    var request = new TransactionState.Request.Recorded(ScriptedMod.LAST_POSTED);
    var state = new TransactionState(key, request, cells, written, progress);
    return new Reply(status, new String(state.toBytes(), StandardCharsets.UTF_8));
  }

  // A state for the key that names the request it answers as given.
  static Reply stateOfABody(
      String key, int status, TransactionState.Request request, Progress progress) {
    var state = new TransactionState(key, request, 2, 2, progress);
    return new Reply(status, new String(state.toBytes(), StandardCharsets.UTF_8));
  }

  static Reply refusal(int status, RefusalCode code, String message) {
    var refusal = new Refusal(code, message, List.of(), 0);
    return new Reply(status, new String(refusal.toBytes(), StandardCharsets.UTF_8));
  }

  static String lookupRoute(String key) {
    String print = Fingerprint.of(key.getBytes(StandardCharsets.UTF_8)).text();
    return "GET /v1/transactions/tx-" + print.substring("sha256:".length());
  }

  static List<String> described(List<Finding> findings) {
    return findings.stream()
        .map(finding -> finding.code().text() + " " + finding.cause().text())
        .toList();
  }

  static List<String> refusal(ApplyOutcome outcome) {
    return described(assertInstanceOf(ApplyOutcome.Refused.class, outcome).findings());
  }

  // The warnings a sandbox apply handed over, as codes with their causes. It hands them over once.
  static List<String> warned(ApplyRequests.Applied applied) {
    return described(oneBatch(applied));
  }

  // The messages of those warnings.
  static List<String> warnedMessages(ApplyRequests.Applied applied) {
    return oneBatch(applied).stream().map(Finding::message).toList();
  }

  private static List<Finding> oneBatch(ApplyRequests.Applied applied) {
    assertEquals(1, applied.batches().size(), "batches of warnings");
    return applied.batches().getFirst();
  }

  static List<String> placed(ApplyOutcome outcome) {
    return assertInstanceOf(ApplyOutcome.Refused.class, outcome).findings().stream()
        .map(finding -> ((org.assemblyengine.engine.core.Place.WholeFile) finding.place()).path())
        .toList();
  }

  /// The same info with an unsupported or malformed protocol, keyed by the expected finding.
  static Map<String, Reply> rejectedProtocols() {
    String body = info(1, SETTINGS).body();
    return Map.of(
        "AE6018 too_old", new Reply(200, body.replace("0.2.0", "0.1.0")),
        "AE6018 too_new", new Reply(200, body.replace("0.2.0", "0.10.0")),
        "AE6005 invalid_members", new Reply(200, body.replace("0.2.0", "0.2")));
  }

  static Reply info(long tick, Info.Settings settings) {
    var dimension = new Info.Dimension("minecraft:overworld", -64, 384);
    var info =
        new Info(
            "0.1.0",
            "1.20.1",
            tick,
            List.of(dimension),
            PROTECTION_VERSION,
            ScratchBox.Absent.NONE,
            settings,
            Info.PROTOCOL_WITHOUT_PREDICTED);
    return new Reply(200, new String(info.toBytes(), StandardCharsets.UTF_8));
  }
}
