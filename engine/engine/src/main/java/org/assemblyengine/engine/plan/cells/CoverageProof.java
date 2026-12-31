package org.assemblyengine.engine.plan.cells;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.layout.WorldFormat;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.plan.ClaimInputs;
import org.assemblyengine.engine.plan.cells.ClaimCoverage.Projection;
import org.assemblyengine.engine.plan.cells.ClaimDesign.Inputs;
import org.assemblyengine.engine.plan.cells.ClaimDesign.Refusal;
import org.assemblyengine.engine.plan.directory.PlanPaths;
import org.assemblyengine.engine.plan.directory.PlanReader;
import org.assemblyengine.engine.reader.Abort;
import org.assemblyengine.engine.schema.Tree;
import org.assemblyengine.engine.space.CellTree;
import org.assemblyengine.extension.api.space.Position;

/// Evidence beside a shared plan. Only the independently checked plan and the current locked
/// headers can determine which inventories a reader must check.
public final class CoverageProof {
  private CoverageProof() {}

  /// Supply the complete current inventory without loading registrations or lowering a design.
  @FunctionalInterface
  interface InventoryReader {
    /// Return every observation for this assembly or refuse the check.
    Inputs read(OpenedWorld candidate, Identity plan, List<String> absentData) throws IOException;
  }

  /// Bind the completed comparison to the actual checked manifest, including its snapshot.
  public static byte[] build(byte[] manifest, Projection comparison) throws Refusal {
    var plan = identity(comparison.acting(), manifest, comparison.footprint());
    var candidates = new TreeMap<String, JsonValue>(CodePointOrder.INSTANCE);
    for (var entry : comparison.candidates().entrySet()) {
      candidates.put(
          entry.getKey(), ClaimInventory.evidence(plan, entry.getKey(), entry.getValue()));
    }
    return CanonicalJson.write(document(plan, candidates));
  }

  /// The caller holds the world lock. Use all headers from this check and all positions in the
  /// checked claims file, including reads with no contributors. Never select from proof data.
  public static void verify(
      OpenedWorld acting, byte[] manifest, Set<Position> checkedPositions, List<OpenedWorld> views)
      throws IOException {
    verify(
        acting,
        manifest,
        checkedPositions,
        views,
        (view, plan, missing) -> ClaimInputs.read(view, plan.snapshot(), plan.registry(), missing));
  }

  /// Keep synthetic inventories available to the codec fixture without exposing them to callers.
  static void verify(
      OpenedWorld acting,
      byte[] manifest,
      Set<Position> checkedPositions,
      List<OpenedWorld> views,
      InventoryReader reader)
      throws IOException {
    var footprint = checkedPositions.stream().sorted().toList();
    var plan = identity(acting, manifest, footprint);
    var candidates = select(plan, acting, views, footprint);
    var recorded = read(acting, plan);
    for (var name : recorded.keySet()) {
      if (!candidates.containsKey(name)) throw plan.changed(name, "is no longer a candidate");
    }
    for (var name : candidates.keySet()) {
      if (!recorded.containsKey(name)) throw plan.changed(name, "is a new candidate");
    }
    for (var entry : candidates.entrySet()) {
      var name = entry.getKey();
      var expected = Objects.requireNonNull(recorded.get(name), "checked candidate set");
      var missing =
          RecipeJson.readList(
              Tree.of(expected, Cause.INVALID_RECORD, plan.path()).member("absent_data"));
      var inputs = reader.read(entry.getValue(), plan, missing);
      var current = ClaimInventory.evidence(plan, name, inputs);
      if (!current.equals(expected)) throw plan.changed(name, "has changed inputs");
    }
  }

  /// Select against the whole closed footprint, including support positions outside the bounds.
  private static Map<String, OpenedWorld> select(
      Identity plan, OpenedWorld acting, List<OpenedWorld> views, List<Position> footprint)
      throws Refusal {
    var selected = new TreeMap<String, OpenedWorld>(CodePointOrder.INSTANCE);
    var names = new TreeSet<String>(CodePointOrder.INSTANCE);
    var local = ClaimCoverage.header(acting);
    var cells = new CellTree(footprint);
    for (var view : views) {
      if (!view.root().equals(acting.root())
          || !view.world().equals(acting.world())
          || !view.features().equals(acting.features())
          || !names.add(view.assembly())) {
        throw plan.invalid("Inconsistent header for " + view.assembly());
      }
      if (view == acting || ClaimCandidates.includes(local, ClaimCoverage.header(view), cells)) {
        selected.put(view.assembly(), view);
      }
    }
    if (!selected.containsKey(acting.assembly())) throw plan.invalid("Missing acting header");
    return selected;
  }

  /// The full manifest fingerprint covers the information excluded from the short plan ID.
  record Identity(String path, Fingerprint snapshot, Fingerprint registry, JsonObject fields) {
    Refusal invalid(String reason) {
      return new Refusal("AE4407 " + path + " " + reason + ".");
    }

    Refusal changed(String assembly, String reason) {
      return invalid(assembly + " " + reason + ". Plan again");
    }
  }

  /// Derive all fixed payload fields from independent evidence before opening the sidecar.
  private static Identity identity(OpenedWorld acting, byte[] bytes, List<Position> footprint)
      throws Refusal {
    if (!(CanonicalJson.read(bytes) instanceof ReadResult.Accepted accepted)
        || !(accepted.value() instanceof JsonObject manifest)) {
      throw new Refusal("AE4407 manifest.json Expected a canonical plan manifest.");
    }
    var root = Tree.of(manifest, Cause.INVALID_MANIFEST, PlanPaths.MANIFEST);
    try {
      var id = root.member("plan_id").string();
      var hashed = new LinkedHashMap<>(manifest.members());
      hashed.remove("plan_id");
      hashed.remove("info");
      if (!PlanReader.idOf(hashed).equals(id) || PlanPaths.imported(acting, id)) {
        throw root.mismatch("must identify a new plan");
      }
      if (!acting.features().contains(WorldFormat.SHARED_CLAIMS)
          || !acting.features().equals(RecipeJson.readList(root.member("features")))
          || root.member("format").integer() != 2
          || !acting.world().equals(root.member("world").string())
          || !acting.assembly().equals(root.member("assembly").string())
          || !acting.dimension().equals(root.member("dimension").string())) {
        throw root.mismatch("must identify the checked shared assembly");
      }
      var files = root.member("files");
      digest(files.member("claims.json"));
      var registry = digest(files.member(PlanPaths.REGISTRY));
      var snapshot = new Fingerprint(PlanReader.snapshotOf(root));
      var fields = new LinkedHashMap<String, JsonValue>();
      for (var name : List.of("format", "world", "assembly", "dimension", "features", "plan_id")) {
        fields.put(name, root.member(name).value());
      }
      fields.put("manifest", RecipeJson.string(Fingerprint.of(bytes).text()));
      fields.put("snapshot", RecipeJson.string(snapshot.text()));
      fields.put("registry", RecipeJson.string(registry.text()));
      fields.put("footprint", RecipeJson.array(footprint, RecipeJson::position));
      return new Identity(
          PlanPaths.directory(acting, id) + ".coverage.json",
          snapshot,
          registry,
          new JsonObject(fields));
    } catch (Abort invalid) {
      throw new Refusal("AE4407 " + invalid.refusal().reason());
    }
  }

  private static Fingerprint digest(Tree node) {
    return Fingerprint.parse(node.string())
        .orElseThrow(() -> node.mismatch("must be a fingerprint"));
  }

  /// Cover the plan ID, identity, footprint and every candidate with one checksum.
  private static JsonObject document(Identity plan, Map<String, JsonValue> candidates) {
    var fields = new LinkedHashMap<>(plan.fields().members());
    fields.put("candidates", new JsonObject(candidates));
    var payload = new JsonObject(fields);
    return new JsonObject(
        Map.of(
            "payload", payload, "fingerprint", RecipeJson.string(Fingerprint.of(payload).text())));
  }

  /// Regeneration checks every field, including ordering and duplicates in the footprint. The
  /// candidate values are checked independently against the locked inventories by verify.
  private static Map<String, JsonValue> read(OpenedWorld acting, Identity plan) throws Refusal {
    var path = acting.root().resolve(plan.path());
    byte[] bytes;
    try {
      WorldView.checkManagedParent(acting.root(), path);
      if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
        throw plan.invalid("Expected a regular coverage file");
      }
      try (var input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
        bytes = input.readAllBytes();
      }
    } catch (Refusal refusal) {
      throw refusal;
    } catch (IOException failure) {
      throw plan.invalid("Cannot read coverage evidence");
    }
    if (!(CanonicalJson.read(bytes) instanceof ReadResult.Accepted accepted)) {
      throw plan.invalid("Expected canonical JSON");
    }
    var root = Tree.of(accepted.value(), Cause.INVALID_RECORD, plan.path());
    try {
      var payload = root.member("payload");
      if (!digest(root.member("fingerprint")).equals(Fingerprint.of(payload.value()))) {
        throw plan.invalid("Coverage fingerprint differs");
      }
      var recorded = new TreeMap<String, JsonValue>(CodePointOrder.INSTANCE);
      payload
          .member("candidates")
          .nameEntries()
          .forEach((name, value) -> {
            value.object(List.of("fingerprint", "absent_data"), List.of());
            digest(value.member("fingerprint"));
            var order = new Tree.Ascending();
            for (var missing : value.member("absent_data").array()) {
              order.accept(missing, missing.nonEmptyString(), "must follow the preceding absence");
            }
            recorded.put(name, value.value());
          });
      if (!document(plan, recorded).equals(accepted.value())) {
        throw plan.invalid("Coverage identity, footprint or members differ");
      }
      return recorded;
    } catch (Abort invalid) {
      throw new Refusal("AE4407 " + invalid.refusal().reason());
    }
  }
}
