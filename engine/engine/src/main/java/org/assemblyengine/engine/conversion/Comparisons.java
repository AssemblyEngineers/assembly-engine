package org.assemblyengine.engine.conversion;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.index.IndexReader;
import org.assemblyengine.engine.index.IndexView;
import org.assemblyengine.engine.layout.ElementScope;
import org.assemblyengine.engine.plan.ConversionPlan;
import org.assemblyengine.engine.plan.EngineBuild;
import org.assemblyengine.engine.plan.Planner;
import org.assemblyengine.engine.plan.directory.PlanPaths;
import org.assemblyengine.engine.plan.directory.PlanReader;
import org.assemblyengine.engine.plan.directory.PlanReading;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.engine.registry.ComponentRegistry;
import org.assemblyengine.engine.store.SnapshotCache;

/// The private projection must answer the original readers and the planner before publication.
final class Comparisons {
  private Comparisons() {}

  /// Compare immutable historical evidence independently of the availability of a new plan.
  static void check(Conversion.Proposal proposal, WorldLayout layout) throws IOException {
    history(proposal.root(), layout);
    SourceEvidence.compare(proposal.source().orElseThrow(), layout, proposal.target());
    if (proposal.plan().selected().isPresent()) {
      plan(proposal.plan().selected().orElseThrow(), layout);
    }
  }

  /// A gap in a plan is not permission to change a receipt or its ownership evidence.
  private static void history(Path root, WorldLayout layout) throws IOException {
    var old = new ReceiptStore(root).read();
    var current = new ReceiptStore(layout).read();
    if (!(old instanceof Reading.Accepted<List<StoredReceipt>> original)
        || !(current instanceof Reading.Accepted<List<StoredReceipt>> converted)
        || !original.value().equals(converted.value())) {
      throw new IOException("Changed receipt history.");
    }
    ownership(root, layout, original.value());
    historicalPlans(root, layout);
  }

  /// Match the complete original owner table after applying the one declared qualification.
  private static void ownership(Path root, WorldLayout layout, List<StoredReceipt> receipts)
      throws IOException {
    var before = IndexReader.whole(root, receipts);
    var after = IndexReader.whole(layout, receipts);
    if (before instanceof Reading.Accepted<IndexView> left) {
      if (!(after instanceof Reading.Accepted<IndexView> right)
          || !left.value().chunks().equals(right.value().chunks())
          || !left.value().manifest().roles().equals(right.value().manifest().roles())
          || !left.value().manifest().files().equals(right.value().manifest().files())
          || left.value().acceptances().size() != right.value().acceptances().size()) {
        throw new IOException("Changed ownership evidence.");
      }
      var owners = new TreeMap<String, Integer>(CodePointOrder.INSTANCE);
      left.value()
          .manifest()
          .elements()
          .forEach((name, id) -> owners.put(layout.scope().qualify(name), id));
      if (!owners.equals(right.value().manifest().elements()))
        throw new IOException("Changed owners.");
    } else if (after instanceof Reading.Accepted<IndexView>) {
      throw new IOException("Previously unavailable ownership evidence became usable.");
    }
  }

  /// Compare imported plans on the same evidence, preserving unavailable directories.
  private static void historicalPlans(Path root, WorldLayout layout) throws IOException {
    for (String id : layout.legacyHistory().orElseThrow().plans().keySet()) {
      var originalPlan = PlanReader.read(root, id);
      var imported = PlanReader.read(layout, id);
      if (originalPlan instanceof Reading.Accepted<PlanReading.Accepted> left) {
        if (!(imported instanceof Reading.Accepted<PlanReading.Accepted> right)
            || !left.value().origin().equals(right.value().origin())
            || !left.value().cells().units().equals(right.value().cells().units())
            || !left.value().supports().equals(right.value().supports())) {
          throw new IOException("Changed historical plan: " + id);
        }
      } else if (imported instanceof Reading.Accepted<PlanReading.Accepted>) {
        throw new IOException("Previously unavailable historical plan became usable: " + id);
      }
    }
  }

  /// Compare the selected original capture to the same bytes read through the new format.
  private static void plan(PlanCheck.Selected selected, WorldLayout layout) throws IOException {
    var planner =
        new Planner(
            layout, EngineBuild.current(), new ComponentRegistry.Session(), new SnapshotCache());
    var result = ConversionPlan.compile(planner, selected.snapshot(), selected.registry());
    if (selected.outcome() instanceof Outcome.Refused<ConversionPlan> refused) {
      if (!(result instanceof Outcome.Refused<ConversionPlan> other)
          || !reasons(refused).equals(reasons(other))) {
        throw new IOException("Changed planning refusal for the original capture.");
      }
      return;
    }
    if (!(result instanceof Outcome.Done<ConversionPlan> done)) {
      throw new IOException("The converted plan refused the original capture.");
    }
    var before = ((Outcome.Done<ConversionPlan>) selected.outcome()).value();
    var after = done.value();
    if (!evidence(layout.scope(), before.evidence(), before.downgrades()).equals(after.evidence())
        || !names(layout.scope(), before.releases()).equals(after.releases())
        || !cells(layout.scope(), before.cells()).equals(after.cells())
        || before.blocking() != after.blocking()
        || before.disowned() != after.disowned()
        || !findings(before).equals(findings(after))) {
      throw new IOException("The converted plan differs from the original capture.");
    }
  }

  /// Retain exact file fingerprints except for the original plan's typed downgrade references.
  static Map<String, Fingerprint> evidence(
      ElementScope scope, Map<String, Fingerprint> original, JsonObject downgrades) {
    if (!original.containsKey(PlanPaths.DOWNGRADES)) return original;
    var files = new TreeMap<String, Fingerprint>(CodePointOrder.INSTANCE);
    files.putAll(original);
    files.put(PlanPaths.DOWNGRADES, Fingerprint.of(downgrades(scope, downgrades)));
    return files;
  }

  /// Preserve entry order and every other field, including reasons that mention an element.
  private static JsonObject downgrades(ElementScope scope, JsonObject file) {
    var fields = new TreeMap<String, JsonValue>(CodePointOrder.INSTANCE);
    fields.putAll(file.members());
    var entries = (JsonArray) Objects.requireNonNull(fields.get(PlanPaths.DOWNGRADE_ENTRIES));
    var projected = new ArrayList<JsonValue>();
    for (var entry : entries.elements()) {
      var members = new TreeMap<String, JsonValue>(CodePointOrder.INSTANCE);
      members.putAll(((JsonObject) entry).members());
      var element = (JsonString) Objects.requireNonNull(members.get("element"));
      members.put("element", new JsonString(scope.qualify(element.value())));
      projected.add(new JsonObject(members));
    }
    fields.put(PlanPaths.DOWNGRADE_ENTRIES, new JsonArray(projected));
    return new JsonObject(fields);
  }

  /// A planning refusal must retain its original reasons even when the source paths change.
  private static List<String> reasons(Outcome.Refused<ConversionPlan> result) {
    return result.findings().stream()
        .map(finding -> finding.code().text() + " " + finding.cause())
        .toList();
  }

  /// Keep code, cause, severity and order. A path may have moved into the assembly.
  private static List<String> findings(ConversionPlan plan) {
    return plan.findings().stream()
        .map(finding ->
            finding.code().text()
                + " "
                + finding.cause()
                + " "
                + plan.downgraded().contains(finding))
        .toList();
  }

  /// Project only typed name fields, never the contents of a block or an extension's strings.
  private static JsonObject cells(ElementScope scope, JsonObject chunks) {
    var projected = new TreeMap<String, JsonValue>(CodePointOrder.INSTANCE);
    chunks
        .members()
        .forEach((path, value) -> {
          var cells = (JsonArray) value;
          projected.put(
              path,
              new JsonArray(
                  cells.elements().stream()
                      .map(cell -> project(scope, (JsonObject) cell))
                      .toList()));
        });
    return new JsonObject(projected);
  }

  /// Preserve all positions and contents while qualifying the declared owners and contenders.
  private static JsonValue project(ElementScope scope, JsonObject cell) {
    var fields = new TreeMap<String, JsonValue>(CodePointOrder.INSTANCE);
    fields.putAll(cell.members());
    if (fields.get("owner") instanceof JsonObject owner
        && owner.members().get("element") instanceof JsonString element) {
      fields.put(
          "owner",
          new JsonObject(
              Map.of(
                  "element",
                  new JsonString(scope.qualify(element.value())),
                  "role",
                  java.util.Objects.requireNonNull(owner.members().get("role")))));
    }
    for (String key : List.of("co_owners", "elements")) {
      if (fields.get(key) instanceof JsonArray values) fields.put(key, names(scope, values));
    }
    return new JsonObject(fields);
  }

  /// Names are in the same order under a single assembly prefix.
  private static JsonArray names(ElementScope scope, JsonArray names) {
    return new JsonArray(
        names.elements().stream()
            .<JsonValue>map(value -> new JsonString(scope.qualify(((JsonString) value).value())))
            .toList());
  }
}
