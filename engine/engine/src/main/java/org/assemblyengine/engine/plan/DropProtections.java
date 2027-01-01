package org.assemblyengine.engine.plan;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.conversion.evidence.HistoryReads;
import org.assemblyengine.engine.history.PendingOperation;
import org.assemblyengine.engine.index.IndexReader;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.plan.SharedPublication.RemovalMode;
import org.assemblyengine.engine.plan.cells.ClaimDesign.Refusal;
import org.assemblyengine.engine.plan.cells.ClaimHistory;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.store.FileDurability;
import org.assemblyengine.sync.protocol.Box;
import org.jspecify.annotations.Nullable;

/// A command can pass only the absent assembly and the fingerprint it showed the person. Neither a
/// caller's count nor a supplied list of boxes can authorize a change.
final class DropProtections {
  private static final String OPERATION = "drop-protections";
  private static final String SERVER = ".ae-world/protections.json";
  private static final String APPLY = "ae apply <plan> --servers <file> --server <name>";
  private static final String SERVER_WARNING =
      "The server keeps its previous protections until the next apply. Use a current plan of a"
          + " remaining assembly.";

  /// The text and JSON forms describe the same checked operation.
  record Report(JsonObject data, String text) {}

  /// The checked inputs and changes are identical for preview and confirmation.
  private record Preview(
      ProtectionShares.Removal removal,
      Map<String, Fingerprint> inputs,
      Map<String, Fingerprint> changes,
      long built,
      List<String> warnings) {}

  private final OpenedWorld world;
  private final String assembly;
  private final SharedPublication publication;

  private DropProtections(OpenedWorld world, String assembly) {
    this.world = world;
    this.assembly = assembly;
    publication = new SharedPublication(world, FileDurability.SYSTEM);
  }

  static Report preview(OpenedWorld world, String assembly) throws IOException {
    return new DropProtections(world, assembly).run(null);
  }

  static Report confirm(OpenedWorld world, String assembly, Fingerprint fingerprint)
      throws IOException {
    return new DropProtections(world, assembly).run(Objects.requireNonNull(fingerprint));
  }

  /// Keep all checks inside the same lock interval as the decision. Even a changed receipt with the
  /// same number of built blocks requires a new preview.
  private Report run(@Nullable Fingerprint confirmation) throws IOException {
    try {
      OpenedWorld.checkAssemblyName(assembly);
    } catch (IllegalArgumentException invalid) {
      return refused("Choose a valid assembly name. Run ae world inspect.");
    }
    try {
      var mode = confirmation == null ? RemovalMode.PREVIEW : RemovalMode.CONFIRM;
      return publication.withRemovalLocks(
          mode, (record, views) -> check(record, views, confirmation));
    } catch (Refusal invalid) {
      return refused(Objects.requireNonNull(invalid.getMessage()));
    } catch (WorldView.Invalid invalid) {
      return refused(invalid.path() + " " + invalid.getMessage());
    } catch (PendingOperation.InvalidReceipt invalid) {
      return refused(invalid.path() + " " + invalid.reason());
    }
  }

  /// Reject a missing share or a changed preview before reaching the publication decision.
  private Report check(
      ProtectionShares record, List<OpenedWorld> views, @Nullable Fingerprint confirmation)
      throws IOException {
    var present = SharedPublication.names(views);
    var removal = record.previewRemoval(assembly, present);
    if (removal instanceof Reading.Refused<ProtectionShares.Removal> invalid) {
      return refused(invalid.refusal().reason() + " Run ae world inspect.");
    }
    var checked = ((Reading.Accepted<ProtectionShares.Removal>) removal).value();
    var preview = describe(views, record, checked);
    var data = data(preview);
    var fingerprint = Fingerprint.of(data);
    if (confirmation != null) {
      if (!confirmation.equals(fingerprint)) {
        return refused("The preview changed. Run " + command() + " --preview again.");
      }
      var result = publication.confirmRemoval(record, present, checked, assembly);
      if (result instanceof Reading.Refused<ProtectionShares> invalid) {
        return refused(invalid.refusal().reason());
      }
    }
    return report(
        preview,
        data,
        fingerprint,
        confirmation == null ? RemovalMode.PREVIEW : RemovalMode.CONFIRM);
  }

  /// The same published boxes can cover different cells after an overlapping share changes. Bind
  /// both the checked files and the exact replacement pair.
  private Preview describe(
      List<OpenedWorld> views, ProtectionShares record, ProtectionShares.Removal removal)
      throws IOException {
    var current = views.getFirst();
    var history = HistoryReads.checked(current, () -> countBuilt(current));
    var inputs = new TreeMap<>(history.inputs());
    for (var view : views) inputs.putAll(view.headerInputs());
    inputs.put(ProtectionShareFile.PATH, removal.record());
    inputs.put(SERVER, Fingerprint.of(ProtectionShareFile.serverBytes(record)));
    var after = record.without(assembly);
    var changes =
        Map.of(
            ProtectionShareFile.PATH,
            Fingerprint.of(ProtectionShareFile.write(after)),
            SERVER,
            Fingerprint.of(ProtectionShareFile.serverBytes(after)));
    var warnings = new ArrayList<String>();
    warnings.add(SERVER_WARNING);
    if (history.value() > 0) {
      warnings.add(
          "The blocks stay in the world and their records stay in history. To remove"
              + " them, restore the "
              + assembly
              + " folder, empty its design, plan and apply the"
              + " removal, then delete the folder. Other assemblies keep their blocks.");
    }
    return new Preview(removal, inputs, changes, history.value(), List.copyOf(warnings));
  }

  /// Replay gives one result per position in each dimension. Only the built result owns the block,
  /// and several elements of the same assembly can own it together.
  private long countBuilt(OpenedWorld current) throws IOException {
    var receipts = accepted(new ReceiptStore(current).read());
    var index = accepted(IndexReader.whole(current, receipts));
    return ClaimHistory.ownedBlocks(current, index, receipts, assembly);
  }

  /// Keep the failing evidence path visible in the refusal.
  private <T> T accepted(Reading<T> reading) throws Refusal {
    if (reading instanceof Reading.Refused<T> invalid) {
      var problem = invalid.refusal();
      throw new Refusal(problem.file().orElse(IndexReader.directory(world)), problem.reason());
    }
    return ((Reading.Accepted<T>) reading).value();
  }

  private String command() {
    return "ae world " + OPERATION + " --assembly " + assembly;
  }

  /// Identify the same world and assembly even when a check prevents confirmation.
  private Map<String, JsonValue> fields() {
    var fields = new TreeMap<String, JsonValue>();
    fields.put("operation", new JsonString(OPERATION));
    fields.put("root", new JsonString(world.root().toString()));
    fields.put("world", new JsonString(world.world()));
    fields.put("assembly", new JsonString(assembly));
    return fields;
  }

  /// Hash only the preview so the confirmation command can contain its fingerprint.
  private JsonObject data(Preview preview) {
    var fields = fields();
    fields.put("inputs", fingerprints(preview.inputs()));
    fields.put(
        "changes",
        new JsonObject(
            Map.of(
                "files", fingerprints(preview.changes()),
                "built_blocks", JsonInteger.of(preview.built()),
                "planning", ProtectionShareFile.boxes(preview.removal().lostPlanning()),
                "server", ProtectionShareFile.boxes(preview.removal().lostServer()))));
    fields.put(
        "warnings",
        new JsonArray(preview.warnings().stream().<JsonValue>map(JsonString::new).toList()));
    fields.put("refusals", new JsonArray(List.of()));
    return new JsonObject(fields);
  }

  private static JsonObject fingerprints(Map<String, Fingerprint> files) {
    var entries = new TreeMap<String, JsonValue>();
    files.forEach((path, print) -> entries.put(path, new JsonString(print.text())));
    return new JsonObject(entries);
  }

  /// The command is relative to the displayed root.
  private String heading() {
    return OPERATION
        + " in world "
        + world.world()
        + " at "
        + world.root()
        + " for assembly "
        + assembly;
  }

  /// A refusal never offers a confirmation command.
  private Report refused(String reason) {
    var fields = fields();
    fields.put("inputs", new JsonObject(Map.of()));
    fields.put("changes", new JsonObject(Map.of()));
    fields.put("warnings", new JsonArray(List.of()));
    fields.put("refusals", new JsonArray(List.of(new JsonString(reason))));
    return new Report(
        new JsonObject(Map.of("preview", new JsonObject(fields))), heading() + "\n" + reason);
  }

  /// Use the same checked preview for both forms, with the next action outside its fingerprint.
  private Report report(
      Preview preview, JsonObject data, Fingerprint fingerprint, RemovalMode mode) {
    boolean confirmed = mode == RemovalMode.CONFIRM;
    var next = confirmed ? APPLY : command() + " --confirm " + fingerprint.text();
    var lines = new ArrayList<String>();
    lines.add(heading());
    lines.add(confirmed ? "Removed protections." : "Preview");
    lines.add("Checked files");
    preview.inputs().forEach((path, print) -> lines.add(path + " " + print.text()));
    lines.add("Resulting files");
    new TreeMap<>(preview.changes()).forEach((path, print) -> lines.add(path + " " + print.text()));
    boxes(lines, "Planning", preview.removal().lostPlanning());
    boxes(lines, "Server", preview.removal().lostServer());
    lines.add("Built blocks owned by " + assembly + " including shared blocks " + preview.built());
    lines.addAll(preview.warnings());
    if (!confirmed) lines.add(APPLY);
    lines.add(next);
    return new Report(
        new JsonObject(
            Map.of(
                "preview",
                data,
                "fingerprint",
                new JsonString(fingerprint.text()),
                "confirmed",
                confirmed ? JsonBoolean.TRUE : JsonBoolean.FALSE,
                "next",
                new JsonString(next))),
        String.join("\n", lines));
  }

  /// Include a zero count when other assemblies still protect the entire area.
  private static void boxes(List<String> lines, String label, List<Box> boxes) {
    lines.add(label + " loses protection for " + boxes.size() + " boxes");
    for (var box : boxes) {
      lines.add(box.dimension() + " " + box.min() + " to " + box.max());
    }
  }
}
