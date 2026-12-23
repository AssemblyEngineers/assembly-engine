package org.assemblyengine.engine.apply;

import static org.assemblyengine.engine.apply.RollbackReceipts.PLAN;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.apply.ScriptedMod.Reply;
import org.assemblyengine.engine.command.RollbackOutcome;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.sync.protocol.Info;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.Refusal;
import org.assemblyengine.sync.protocol.RefusalCode;
import org.assemblyengine.sync.protocol.ScratchBox;
import org.assemblyengine.sync.protocol.TransactionState;

/// Supplies protocol replies and their expected routes for scripted rollback transactions.
final class RollbackReplies {
  private static final Info.Settings SETTINGS =
      new Info.Settings(3, "daily at 04:00", Map.of(), true, false, true);

  private RollbackReplies() {}

  // The state a mod answers for a key, naming the body last posted to it; the apply's three cells
  // are all that is written.
  static TransactionState state(String key, Progress progress, long written) {
    var request = new TransactionState.Request.Recorded(ScriptedMod.LAST_POSTED);

    return new TransactionState(key, request, 3, written, progress);
  }

  static Reply reply(int status, TransactionState state) {
    return new Reply(status, new String(state.toBytes(), StandardCharsets.UTF_8));
  }

  // The info of a mod that takes no `predicted`, which the masks of most cases are written for.
  static Reply info(long tick) {
    return info(tick, Info.PROTOCOL_WITHOUT_PREDICTED);
  }

  static Reply info(long tick, String protocol) {
    var dimension = new Info.Dimension("minecraft:overworld", -64, 384);
    var info =
        new Info(
            "0.1.0",
            "1.20.1",
            tick,
            List.of(dimension),
            0,
            ScratchBox.Absent.NONE,
            SETTINGS,
            protocol);

    return new Reply(200, new String(info.toBytes(), StandardCharsets.UTF_8));
  }

  static Reply refusal(int status, RefusalCode code, String message) {
    var refusal = new Refusal(code, message, List.of(), 0);

    return new Reply(status, new String(refusal.toBytes(), StandardCharsets.UTF_8));
  }

  // The lookup of a transaction: its id is `tx-` and the SHA-256 digest of the key.
  static String lookupRoute(String key) {
    String print = Fingerprint.of(key.getBytes(StandardCharsets.UTF_8)).text();

    return "GET /v1/transactions/tx-" + print.substring("sha256:".length());
  }

  static String keyOf(String id) {
    return PLAN + ":" + id;
  }

  // The `GET /v1/info` and the lookup of the receipt that a reconciliation of it sends, which a
  // sandbox answers as the test scripts.
  static List<String> reconciling(String id) {
    return List.of(
        "GET /v1/info Bearer sandbox-key", lookupRoute(keyOf(id)) + " Bearer sandbox-key");
  }

  static List<String> described(List<Finding> findings) {
    return findings.stream()
        .map(finding -> finding.code().text() + " " + finding.cause().text())
        .toList();
  }

  static List<String> refusal(RollbackOutcome outcome) {
    return described(assertInstanceOf(RollbackOutcome.Refused.class, outcome).findings());
  }
}
