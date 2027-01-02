package org.assemblyengine.engine.receipt;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.layout.ElementScope;
import org.assemblyengine.engine.layout.WorldFormat;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.reader.Abort;
import org.assemblyengine.engine.reader.Refusal;
import org.assemblyengine.engine.schema.Tree;
import org.jspecify.annotations.Nullable;

/// Receipt refusal context for store checks and file-specific evidence checks.
final class ReceiptReading {
  private ReceiptReading() {}

  /// A refusal of the receipt store for the cause, placed at the store's directory.
  static Refusal refusal(Cause cause, String reason) {
    return new Refusal(cause, reason, Optional.of(ReceiptStore.RECEIPTS));
  }

  /// A refusal of a store whose receipts disagree, which starts with the receipt the disagreement
  /// is found at so that the reason stands alone in a store of many receipts. The disagreement
  /// involves other receipts, which the reason names itself.
  static Refusal disagreement(String receipt, String reason) {
    return refusal(Cause.INCONSISTENT, ReceiptStore.RECEIPTS + "/" + receipt + ": " + reason);
  }

  /// The immutable directory prefix carried to every place that can refuse receipt files.
  record Context(String prefix, @Nullable WorldView layout, String id) {
    Context(String prefix) {
      this(prefix, null, "");
    }

    /// Imported receipts are confined to the declared prefix of the sequence.
    Tree schema(JsonValue value, List<String> required, List<String> optional) {
      Tree root = tree(value);
      var world = layout;
      if (world == null || ReceiptStore.imported(world, id)) {
        return root.object(required, optional);
      }
      var fields = new ArrayList<>(required);
      fields.addAll(List.of("format", "world", "assembly"));
      var additions = new ArrayList<>(optional);
      additions.add(ReceiptFiles.VERSION);
      boolean shared = world.features().contains(WorldFormat.SHARED_CLAIMS);
      if (shared) additions.addAll(List.of("features", "claims"));
      root.object(fields, additions);
      root.optional(ReceiptFiles.VERSION).ifPresent(Tree::nonEmptyString);
      if (root.member("format").integer() != 2
          || !world.world().equals(root.member("world").string())
          || (!shared && !world.assembly().equals(root.member("assembly").string()))) {
        throw root.mismatch("must identify this world and assembly in format 2");
      }
      if (shared) {
        var assembly = root.member("assembly");
        assembly.build(() -> ElementScope.of(assembly.string()));
        if (root.has("features") != root.has("claims")
            || (root.has("features")
                && !root.member("features").array().stream()
                    .map(Tree::string)
                    .toList()
                    .equals(world.features()))) {
          throw root.mismatch("must pair the world features with a claims fingerprint");
        }
      }
      return root;
    }

    Abort abort(Cause cause, String reason) {
      return new Abort(refusal(cause, prefix + reason));
    }

    /// Keep the request's location for evidence readers. Store readers report the whole directory.
    Abort requestFailure(Cause cause, String reason) {
      if (layout == null) return abort(cause, reason);
      var path = ReceiptStore.directory(layout) + "/" + id + "/" + ReceiptFiles.REQUEST;
      return new Abort(new Refusal(cause, prefix + reason, Optional.of(path)));
    }

    /// A schema tree whose failures already carry this receipt's directory prefix.
    Tree tree(JsonValue value) {
      return Tree.of(
          value, Cause.INVALID_MEMBERS, prefix + ReceiptFiles.RECEIPT, ReceiptStore.RECEIPTS);
    }
  }
}
