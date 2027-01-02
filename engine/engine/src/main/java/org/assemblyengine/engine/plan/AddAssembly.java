package org.assemblyengine.engine.plan;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.command.AssemblyConfirmation;
import org.assemblyengine.engine.command.Progress;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.ScalarText;
import org.assemblyengine.engine.history.PendingOperation;
import org.assemblyengine.engine.language.AssemblyCommands;
import org.assemblyengine.engine.language.Headers;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.layout.WorldFormat;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.plan.ActivationDecision.Change;
import org.assemblyengine.engine.plan.SharedPublication.Mode;
import org.assemblyengine.engine.plan.cells.ClaimDesign.Refusal;
import org.assemblyengine.engine.schema.PositionJson;
import org.assemblyengine.engine.store.FileDurability;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;

/// A command supplies only the requested header and, for confirmation, the fingerprint it showed.
public final class AddAssembly {
  private static final String OPERATION = "add-assembly";

  /// Text and JSON describe the same locked comparison.
  public record Report(JsonObject data, String text) {}

  private final OpenedWorld world;
  private final Headers.Assembly added;
  private final String path;
  private final byte[] header;
  private final ActivationPublication publication;

  /// Reject invalid arguments before reading or locking the world.
  private AddAssembly(OpenedWorld world, Headers.Assembly added) throws IOException {
    OpenedWorld.checkAssembly(added.name(), added.dimension(), added.bounds());
    this.world = world;
    this.added = added;
    path = added.name() + "/assembly.ae";
    header = ActivationPublication.header(added);
    Headers.assembly(path, header);
    publication = new ActivationPublication(world.root(), FileDurability.SYSTEM);
  }

  /// A malformed confirmation is a refusal, never an implicit preview.
  public static Report change(
      OpenedWorld world,
      String assembly,
      String dimension,
      Box bounds,
      AssemblyConfirmation request,
      Progress progress)
      throws IOException {
    var confirmation = request.fingerprint();
    var operation = new AddAssembly(world, new Headers.Assembly(assembly, dimension, bounds));
    var fingerprint = confirmation.flatMap(Fingerprint::parse);
    var report =
        confirmation.isPresent() && fingerprint.isEmpty()
            ? operation.refused("Invalid fingerprint. Run " + operation.command() + " --preview.")
            : operation.run(fingerprint.orElse(null), Objects.requireNonNull(progress));
    return report;
  }

  static Report preview(OpenedWorld world, Headers.Assembly added) throws IOException {
    return new AddAssembly(world, added).run(null, (_, _) -> {});
  }

  static Report confirm(OpenedWorld world, Headers.Assembly added, Fingerprint fingerprint)
      throws IOException {
    return confirm(world, added, fingerprint, (_, _) -> {});
  }

  /// Only the first addition has an activation to report.
  static Report confirm(
      OpenedWorld world, Headers.Assembly added, Fingerprint fingerprint, Progress progress)
      throws IOException {
    return new AddAssembly(world, added)
        .run(Objects.requireNonNull(fingerprint), Objects.requireNonNull(progress));
  }

  /// The first addition commits a durable decision. A later addition only publishes a directory.
  private Report run(@Nullable Fingerprint confirmation, Progress progress) throws IOException {
    try {
      // Reject stale declarations before the writer locks check their own access rules.
      SharedPublication.reopen(world);
      if (world.features().contains(WorldFormat.SHARED_CLAIMS)) {
        var shared = new SharedPublication(world, FileDurability.SYSTEM);
        var mode = confirmation == null ? Mode.PREVIEW : Mode.CONFIRM;
        return shared.withCheckedLocks(
            mode, (record, views) -> additional(record, views, confirmation));
      }
      var checked =
          confirmation == null
              ? publication.preview(world, added)
              : publication.confirm(
                  world,
                  added,
                  preview -> Fingerprint.of(first(preview)).equals(confirmation),
                  progress);
      return report(first(checked), confirmation == null ? Mode.PREVIEW : Mode.CONFIRM);
    } catch (Refusal invalid) {
      return refused(Objects.requireNonNull(invalid.getMessage()));
    } catch (WorldView.Invalid invalid) {
      return refused(invalid.path() + " " + invalid.getMessage());
    } catch (PendingOperation.InvalidReceipt invalid) {
      return refused(invalid.reason());
    } catch (EngineIoException failure) {
      return declarationFailure(failure);
    }
  }

  /// The index lock wraps the access check it repeats after waiting for the previous writer.
  private Report declarationFailure(EngineIoException failure) throws EngineIoException {
    var check = failure.getCause() instanceof EngineIoException nested ? nested : failure;
    if (ActivationDecision.FORMAT.equals(check.path())
        && check.getCause() instanceof IOException access
        && (access.getCause() instanceof WorldView.Invalid
            || access.getCause() instanceof IllegalArgumentException)) {
      return refused("The world declaration changed. Run " + command() + " --preview again.");
    }
    throw failure;
  }

  /// A missing assembly can still have a published share. Never take over that identity.
  private Report additional(
      ProtectionShares record, List<OpenedWorld> views, @Nullable Fingerprint confirmation)
      throws IOException {
    if (!Files.notExists(world.root().resolve(added.name()), LinkOption.NOFOLLOW_LINKS)) {
      return refused(added.name() + " already exists or cannot be checked. Run ae world inspect.");
    }
    if (record.shares().containsKey(added.name())) {
      return refused(
          "Assembly "
              + added.name()
              + " still has published protections. Run ae world drop-protections"
              + " --assembly "
              + added.name()
              + " --preview.");
    }
    var history = SharedHistory.read(views.getFirst());
    history.verify();
    var inputs =
        new JsonObject(Map.of("files", SharedHistory.fingerprints(history.inputs(views, record))));
    var changes =
        files(Map.of(path, new Change(Optional.empty(), Optional.of(Fingerprint.of(header)))));
    var data = data(inputs, new JsonObject(changes), List.of());
    if (confirmation != null) {
      if (!Fingerprint.of(data).equals(confirmation)) {
        return refused("The preview changed. Run " + command() + " --preview again.");
      }
      publication.installAdditional(added.name(), header);
    }
    return report(data, confirmation == null ? Mode.PREVIEW : Mode.CONFIRM);
  }

  /// Bind the checked design and history even when the resulting protection boxes are identical.
  private JsonObject first(ActivationPublication.Preview preview) {
    var decision = preview.decision();
    var inputs =
        new JsonObject(
            Map.of(
                "files", SharedHistory.fingerprints(preview.headers()),
                "design", new JsonString(decision.inputs().text()),
                "retained", new JsonString(decision.retained().text())));
    var changes = files(decision.changes());
    changes.put("existing", new JsonString(decision.existing()));
    var features = new ArrayList<>(preview.features());
    features.add(WorldFormat.SHARED_CLAIMS);
    changes.put(
        "features",
        new JsonObject(Map.of("before", strings(preview.features()), "after", strings(features))));
    var protections = preview.protections();
    changes.put(
        "protections",
        new JsonObject(
            Map.of(
                "share", ProtectionShareFile.share(protections.share()),
                "added", ProtectionShareFile.boxes(protections.added()),
                "retained", ProtectionShareFile.boxes(protections.retained()))));
    return data(
        inputs,
        new JsonObject(changes),
        List.of(
            preview.deletionNotice(),
            "Apply "
                + decision.existing()
                + " again before sharing its earlier cells. "
                + AssemblyCommands.planAndApply(decision.existing()),
            "Later work will depend on shared cells. Undoing a conversion will be refused once sharing is enabled.",
            "Earlier boxes stay protected until "
                + decision.existing()
                + " publishes its next plan. The server keeps its list until the next apply."));
  }

  /// Include the exact header alongside the before and after fingerprints.
  private Map<String, JsonValue> files(Map<String, Change> changes) {
    var files = new TreeMap<String, JsonValue>();
    changes.forEach((file, change) -> files.put(file, change.json()));
    var fields = new TreeMap<String, JsonValue>();
    fields.put("header", new JsonString(new String(header, StandardCharsets.UTF_8)));
    fields.put("files", new JsonObject(files));
    return fields;
  }

  /// Identify the operation even on a refused preview.
  private Map<String, JsonValue> fields() {
    var fields = new TreeMap<String, JsonValue>();
    fields.put("operation", new JsonString(OPERATION));
    fields.put("root", new JsonString(world.root().toString()));
    fields.put("world", new JsonString(world.world()));
    fields.put("assembly", new JsonString(added.name()));
    fields.put("dimension", new JsonString(added.dimension()));
    fields.put("min", PositionJson.write(added.bounds().min()));
    fields.put("max", PositionJson.write(added.bounds().max()));
    return fields;
  }

  /// Only the checked comparison belongs inside the fingerprint.
  private JsonObject data(JsonObject inputs, JsonObject changes, List<String> warnings) {
    var fields = fields();
    fields.put("inputs", inputs);
    fields.put("changes", changes);
    fields.put("warnings", strings(warnings));
    fields.put("refusals", strings(List.of()));
    return new JsonObject(fields);
  }

  private static JsonArray strings(List<String> values) {
    return new JsonArray(values.stream().<JsonValue>map(JsonString::new).toList());
  }

  /// The exact confirmation command runs relative to the displayed root.
  private String heading() {
    return OPERATION
        + " in world "
        + world.world()
        + " at "
        + ScalarText.printable(world.root().toString())
        + " for assembly "
        + added.name();
  }

  /// A blocked operation has neither a fingerprint nor a confirmation command.
  private Report refused(String reason) {
    var fields = fields();
    fields.put("inputs", new JsonObject(Map.of()));
    fields.put("changes", new JsonObject(Map.of()));
    fields.put("warnings", strings(List.of()));
    fields.put("refusals", strings(List.of(reason)));
    return new Report(
        new JsonObject(Map.of("preview", new JsonObject(fields))),
        heading() + "\n" + ScalarText.printable(reason));
  }

  /// Preserve the requested dimension and both inclusive corners.
  private String command() {
    return command(added);
  }

  /// Reuse the same arguments when a checked preview has changed under the lock.
  static String command(Headers.Assembly added) {
    return "ae world "
        + OPERATION
        + " --assembly "
        + added.name()
        + " --dimension "
        + added.dimension()
        + " --min "
        + corner(added.bounds().min())
        + " --max "
        + corner(added.bounds().max());
  }

  private static String corner(Position position) {
    return position.x() + "," + position.y() + "," + position.z();
  }

  /// Keep the command outside the fingerprint and show only checked changes on confirmation.
  private Report report(JsonObject preview, Mode mode) {
    boolean confirmed = mode == Mode.CONFIRM;
    var fingerprint = Fingerprint.of(preview);
    var fields = new TreeMap<String, JsonValue>();
    fields.put("preview", preview);
    fields.put("fingerprint", new JsonString(fingerprint.text()));
    fields.put("confirmed", confirmed ? JsonBoolean.TRUE : JsonBoolean.FALSE);
    var lines = new ArrayList<String>();
    lines.add(heading());
    lines.add(confirmed ? "Added assembly." : "Preview");
    var inputs = (JsonObject) member(preview, "inputs");
    lines.add("Checked inputs");
    inputs.members().forEach((name, value) -> lines.add(name + " " + json(value)));
    var changes = (JsonObject) member(preview, "changes");
    lines.add(path);
    lines.add(new String(header, StandardCharsets.UTF_8).stripTrailing());
    lines.add("File changes");
    var files = (JsonObject) member(changes, "files");
    files
        .members()
        .forEach((file, change) -> lines.add(ScalarText.printable(file) + " " + json(change)));
    if (changes.members().containsKey("protections")) {
      lines.add("Features " + json(member(changes, "features")));
      var boxes = (JsonObject) member(changes, "protections");
      lines.add("Named protections and exceptions " + json(member(boxes, "share")));
      lines.add("Added unconditional boxes " + json(member(boxes, "added")));
      lines.add("Earlier boxes still protected " + json(member(boxes, "retained")));
    }
    var warnings = (JsonArray) member(preview, "warnings");
    for (var warning : warnings.elements())
      lines.add(ScalarText.printable(((JsonString) warning).value()));
    if (!confirmed) {
      var next = command() + " --confirm " + fingerprint.text();
      fields.put("next", new JsonString(next));
      lines.add(next);
    }
    return new Report(new JsonObject(fields), String.join("\n", lines));
  }

  private static JsonValue member(JsonObject object, String key) {
    return Objects.requireNonNull(object.members().get(key));
  }

  private static String json(JsonValue value) {
    return ScalarText.printable(new String(CanonicalJson.write(value), StandardCharsets.UTF_8));
  }
}
