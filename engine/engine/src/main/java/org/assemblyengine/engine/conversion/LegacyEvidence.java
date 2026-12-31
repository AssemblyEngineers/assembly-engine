package org.assemblyengine.engine.conversion;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.conversion.evidence.ArchiveEntry;
import org.assemblyengine.engine.conversion.evidence.Projection;
import org.assemblyengine.engine.conversion.evidence.SiteInventory;
import org.assemblyengine.engine.index.IndexReader;
import org.assemblyengine.engine.index.IndexView;
import org.assemblyengine.engine.layout.ElementScope;
import org.assemblyengine.engine.plan.directory.PlanReader;
import org.assemblyengine.engine.plan.directory.PlanReading;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;

/// Bind the original receipt sequence, owner table and every historical plan independently.
final class LegacyEvidence {
  private final ElementScope scope;
  private final SiteInventory inventory;
  private final Findings findings;
  private final Map<String, JsonValue> names = new TreeMap<>(CodePointOrder.INSTANCE);
  private final Map<String, JsonValue> plans = new TreeMap<>(CodePointOrder.INSTANCE);
  private final Map<String, JsonValue> owners = new TreeMap<>(CodePointOrder.INSTANCE);
  private final JsonValue manifest;
  private long receipts;
  private long acceptances;

  /// A missing plan is historical evidence of a gap, not a new empty plan.
  LegacyEvidence(Path root, String assembly, SiteInventory inventory, Findings findings)
      throws IOException {
    scope = ElementScope.of(assembly);
    this.inventory = inventory;
    this.findings = findings;
    manifest = digest("index/manifest.json");
    plans(root);
    var history = new ReceiptStore(root).read();
    if (history instanceof Reading.Accepted<List<StoredReceipt>> read) {
      receipts(read.value());
      index(root, read.value());
    } else if (history instanceof Reading.Refused<List<StoredReceipt>> rejected) {
      findings.refuse(rejected.refusal().file().orElse("receipts"), rejected.refusal().reason());
    }
  }

  /// The original reader distinguishes a missing directory from a damaged or foreign plan.
  private void plans(Path root) throws IOException {
    String prefix = ".ae/plans/";
    for (ArchiveEntry entry : inventory.entries()) {
      if (!entry.path().startsWith(prefix)) continue;
      String id = entry.path().substring(prefix.length());
      if (id.contains("/")) continue;
      if (entry.fingerprint().isPresent() || !id.matches("p-[0-9a-f]{16}")) {
        findings.refuse(entry.path(), "Unexpected plan entry.");
        continue;
      }
      String path = entry.path() + "/manifest.json";
      plans.put(id, digest(path));
      if (plans.get(id) == JsonNull.NULL) {
        findings.warn(path, "Missing historical plan manifest.");
        continue;
      }
      var plan = PlanReader.read(root, id);
      if (plan instanceof Reading.Accepted<PlanReading.Accepted> read) {
        read.value().declared().elements().forEach(this::name);
        read.value().releases().names().forEach(this::name);
      } else if (plan instanceof Reading.Refused<PlanReading.Accepted> rejected) {
        findings.warn(rejected.refusal().file().orElse(path), rejected.refusal().reason());
      }
    }
  }

  /// An unresolved request or merge must finish under the original client before conversion.
  private void receipts(List<StoredReceipt> history) {
    for (var receipt : history) {
      receipts = receipt.number();
      String path = "receipts/" + receipt.id();
      if (receipt.status() instanceof StoredReceipt.Status.Prepared
          || (receipt.status() instanceof StoredReceipt.Status.Done
              && receipt.indexAfter().isEmpty())) {
        findings.refuse(path, "Finish the unsettled receipt with ae 0.5.2 first.");
      }
      if (!plans.containsKey(receipt.planId())) {
        findings.warn(path, "Missing historical plan " + receipt.planId() + ".");
      }
      if (inventory.fingerprint(path + "/review.json").isEmpty()) {
        findings.warn(path + "/review.json", "Missing original review.");
      }
    }
  }

  /// Use the checked table even for owners that no longer occur in the current design.
  private void index(Path root, List<StoredReceipt> history) throws IOException {
    var index = IndexReader.whole(root, history);
    if (index instanceof Reading.Accepted<IndexView> read) {
      var view = read.value();
      acceptances = view.acceptances().size();
      view.manifest()
          .elements()
          .forEach((local, id) -> {
            name(local);
            owners.put(scope.qualify(local), new JsonInteger(id));
          });
      for (var acceptance : view.acceptances()) {
        for (var record : acceptance.records()) {
          name(record.element());
          record.coOwners().forEach(this::name);
        }
      }
    } else if (index instanceof Reading.Refused<IndexView> rejected) {
      String path = rejected.refusal().file().orElse("index/manifest.json");
      if (manifest == JsonNull.NULL) findings.warn(path, rejected.refusal().reason());
      else findings.refuse(path, rejected.refusal().reason());
    }
  }

  void name(String local) {
    names.put(local, new JsonString(scope.qualify(local)));
  }

  JsonObject names() {
    return new JsonObject(names);
  }

  /// Publish only the checked original table and its manifest's exact fingerprint.
  void publish(Projection target, String world, String archive) {
    target.publishLegacy(world, archive, scope, manifest, owners, receipts, acceptances, plans);
  }

  private JsonValue digest(String path) {
    return inventory.fingerprint(path).<JsonValue>map(JsonString::new).orElse(JsonNull.NULL);
  }
}
