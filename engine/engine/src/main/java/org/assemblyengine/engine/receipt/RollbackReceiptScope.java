package org.assemblyengine.engine.receipt;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.CanonicalStream;
import org.assemblyengine.canonical.json.CanonicalStream.Token;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.RestorationComparison.Receipt;
import org.assemblyengine.engine.reader.Abort;
import org.assemblyengine.engine.schema.Tree;

/// The receipt identities that can affect a comparison. There is no index of the receipts that name
/// an apply, so every receipt must disclose a readable identity before a selected pair can be
/// trusted. Only the selected receipts need their own files and the reversal checked in full.
final class RollbackReceiptScope {
  private static final String KIND = "kind";
  private static final String ID = "receipt_id";
  private static final String INDEX = "index";
  private static final String REQUEST = "request";
  private static final String RESULT = "result";
  private static final String ROLLS_BACK = "rolls_back";
  private static final String STATE = "state";

  private final Map<String, String> reversals = new LinkedHashMap<>();
  private final Set<String> selected = new LinkedHashSet<>();
  private final Map<String, Fingerprint> fingerprints = new LinkedHashMap<>();

  /// Query validation ensures that each selected id belongs to exactly one claim.
  RollbackReceiptScope(List<Receipt> claims) {
    for (Receipt claim : claims) {
      reversals.put(claim.rollsBack(), claim.id());
      selected.add(claim.rollsBack());
      selected.add(claim.id());
    }
  }

  /// Checks the identity that can hide a competing reversal, even when its request is unreadable.
  void scan(String id, byte[] bytes) {
    var context = new ReceiptReading.Context(ReceiptStore.RECEIPTS + "/" + id + ": ");
    Tree identity = context.tree(identity(bytes, context));
    if (!identity.member(ID).string(ReceiptFiles.ID, "must be a receipt id").equals(id)) {
      throw context.abort(Cause.MISNAMED, "receipt_id is not the name of the directory");
    }

    Tree state = identity.member(STATE);
    String declared = state.string();
    switch (declared) {
      case "prepared", "done", "rolled_back", "failed" -> {}
      default -> throw state.mismatch("must be prepared, done, failed or rolled_back");
    }
    namedApply(identity).ifPresent(original -> checkCompetitor(id, original, identity, declared));

    if (selected.contains(id)) {
      fingerprints.put(id, Fingerprint.of(bytes));
    }
  }

  /// An unselected rollback of a selected apply may be ignored only if it records failure.
  private void checkCompetitor(String id, String original, Tree identity, String declared) {
    String expected = reversals.get(original);
    if (expected == null || expected.equals(id)) {
      return;
    }
    if (!declared.equals("failed")) {
      throw new Abort(ReceiptReading.disagreement(id, expected + " also rolls back " + original));
    }
    if (identity.has(INDEX)
        || Fingerprint.parse(identity.member(REQUEST).string()).isEmpty()
        || identity
            .optional(RESULT)
            .filter(result -> !result.string().equals("failed"))
            .isPresent()) {
      throw identity.mismatch("does not consistently record a failed rollback");
    }
  }

  /// Both kind and target must be clear before a receipt can be excluded as a competitor.
  private static Optional<String> namedApply(Tree identity) {
    Tree kind = identity.member(KIND);
    return switch (kind.string()) {
      case "apply" -> {
        if (identity.has(ROLLS_BACK)) {
          throw identity.mismatch("has rolls_back exactly when it rolls back");
        }
        yield Optional.empty();
      }
      case "rollback" ->
          Optional.of(identity.member(ROLLS_BACK).string(ReceiptFiles.ID, "must be a receipt id"));
      default -> throw kind.mismatch("must be apply or rollback");
    };
  }

  /// A missing pair cannot be resolved from this scan.
  void requireComplete() {
    if (!fingerprints.keySet().equals(selected)) {
      throw new Abort(ReceiptReading.refusal(Cause.MISSING, "a selected receipt is missing"));
    }
  }

  /// Only the same receipt bytes can supply the fields and order used in a checked pair.
  void verify(String id, byte[] bytes) {
    if (!Fingerprint.of(bytes).equals(fingerprints.get(id))) {
      throw new Abort(ReceiptReading.disagreement(id, "receipt.json changed during comparison"));
    }
  }

  /// Check canonical form throughout without building unrelated lists of cells or positions.
  private static JsonObject identity(byte[] bytes, ReceiptReading.Context context) {
    try {
      CanonicalStream stream = CanonicalJson.stream(bytes);
      if (stream.next() != Token.START_OBJECT) {
        throw context.abort(Cause.INVALID_MEMBERS, "receipt.json must be an object");
      }
      var members = new LinkedHashMap<String, JsonValue>();
      for (Token token = stream.next(); token != Token.END_OBJECT; token = stream.next()) {
        String member = stream.string();
        Token value = stream.next();
        switch (member) {
          case KIND, ID, ROLLS_BACK, STATE, REQUEST -> members.put(member, text(stream, value));
          case RESULT -> members.put(member, resultState(stream, value));
          case INDEX -> {
            members.put(member, JsonNull.NULL);
            skip(stream, value);
          }
          default -> skip(stream, value);
        }
      }
      stream.next();
      return new JsonObject(members);
    } catch (CanonicalStream.NotCanonical _) {
      throw context.abort(Cause.NOT_CANONICAL, "receipt.json is not canonical JSON");
    }
  }

  /// The result's state can contradict a failure declaration. Keep just that field, since a result
  /// can contain lists of positions and the comparison only needs the failure signal.
  private static JsonValue resultState(CanonicalStream stream, Token start)
      throws CanonicalStream.NotCanonical {
    if (start != Token.START_OBJECT) {
      skip(stream, start);
      return JsonNull.NULL;
    }
    JsonValue state = JsonNull.NULL;
    for (Token token = stream.next(); token != Token.END_OBJECT; token = stream.next()) {
      String member = stream.string();
      Token value = stream.next();
      if (member.equals(STATE)) {
        state = text(stream, value);
      } else {
        skip(stream, value);
      }
    }
    return state;
  }

  /// Records a wrong type without allocating an unrelated value that may be a large container.
  private static JsonValue text(CanonicalStream stream, Token value)
      throws CanonicalStream.NotCanonical {
    if (value == Token.STRING) {
      return stream.value();
    }
    skip(stream, value);
    return JsonNull.NULL;
  }

  /// Pass over a value without decoding its contents, still checking each token's canonical form.
  private static void skip(CanonicalStream stream, Token start)
      throws CanonicalStream.NotCanonical {
    int open = start == Token.START_ARRAY || start == Token.START_OBJECT ? 1 : 0;
    while (open > 0) {
      switch (stream.next()) {
        case START_ARRAY, START_OBJECT -> open++;
        case END_ARRAY, END_OBJECT -> open--;
        case KEY, STRING, INTEGER, TRUE, FALSE, NULL, END -> {}
      }
    }
  }
}
