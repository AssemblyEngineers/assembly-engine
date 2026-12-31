package org.assemblyengine.engine.plan;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.language.SiteCheck;
import org.assemblyengine.engine.language.SiteDirectory;
import org.assemblyengine.engine.plan.compose.Composition;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.engine.plan.compose.PartPayloads;
import org.assemblyengine.engine.plan.compose.PlanCell;
import org.assemblyengine.engine.plan.lower.Lowering;
import org.assemblyengine.engine.registry.ComponentRegistry;
import org.assemblyengine.engine.registry.Loaded;
import org.assemblyengine.engine.store.SnapshotStore;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.world.snapshot.SnapshotView;

/// Exposes bound elements and their lowering inputs to the fixture checker in a separate process.
public final class LspOracle {
  private LspOracle() {}

  /// Loads the site and stored inputs named by the fixture gate, then emits its lowering.
  public static void main(String[] args) throws Exception {
    Path root = Path.of(args[0]);
    if (args.length == 1) {
      missingOriginal(root);
      return;
    }
    var layout = WorldLayout.open(root);
    var stored =
        StoredInputs.load(
            new SnapshotStore(layout), new DigestPrefix(args[1]), new DigestPrefix(args[2]));
    var components = ComponentRegistry.load(layout);
    if (!(stored instanceof Outcome.Done<StoredInputs.Loaded> loaded)
        || !(components instanceof Outcome.Done<Loaded> registered)) {
      System.out.println("U");
      return;
    }

    var kinds = registered.value().kinds();
    var libraries = List.copyOf(kinds.libraries().keySet());
    var files = new LinkedHashMap<String, byte[]>();
    for (String path : SiteDirectory.list(layout, libraries)) {
      files.put(path, SiteDirectory.read(root, path));
    }
    var captured = SiteDirectory.captureData(layout, libraries);
    var inspection =
        SiteCheck.inspect(layout, files, kinds, captured.bytes()::containsKey, captured.solved());
    if (!(inspection.outcome() instanceof Outcome.Done<Site> done)) {
      System.out.println("U");
      return;
    }

    Site site = done.value();
    var data = new LinkedHashMap<String, byte[]>();
    for (String path : site.dataFiles()) {
      data.put(path, captured.bytes().get(path));
    }
    var payloads = new LinkedHashMap<String, String>();
    var merges = new LinkedHashMap<String, List<String>>();
    for (var family : registered.value().families()) {
      family.defaultPayload().ifPresent(payload -> payloads.put(family.block(), payload));
      if (!family.merge().isEmpty()) {
        merges.put(family.block(), family.merge());
      }
    }
    var inputs =
        new Lowering.Inputs(
            site, loaded.value().snapshot(), loaded.value().registry(), data, payloads, merges);
    var lowered = Lowering.lower(registered.value().registrations(), inputs);
    System.out.println("B");
    var composition =
        Composition.of(
            loaded.value().registry(),
            payloads,
            merges,
            List.of(),
            List.of(),
            new PartPayloads(loaded.value().registry(), payloads, Map.of()));
    emit(site, lowered, composition, new SnapshotView(loaded.value().snapshot()));
  }

  private static void missingOriginal(Path root) throws Exception {
    var registered = (Outcome.Done<Loaded>) ComponentRegistry.load(root);
    var files = new LinkedHashMap<String, byte[]>();
    for (String path : SiteDirectory.list(root)) files.put(path, SiteDirectory.read(root, path));
    var inspection = SiteCheck.inspect(files, registered.value().kinds(), path -> false);
    var findings = ((Outcome.Refused<Site>) inspection.outcome()).findings();
    if (findings.size() != 1
        || !findings.getFirst().place().equals(new Place.WholeFile("site.ae"))) {
      throw new IllegalStateException("Expected one whole-file finding at site.ae: " + findings);
    }
    var finding = findings.getFirst();
    System.out.write(
        CanonicalJson.write(
            new JsonObject(
                Map.of(
                    "code", new JsonString(finding.code().text()),
                    "cause", new JsonString(finding.cause().text()),
                    "path", new JsonString("site.ae"),
                    "message", new JsonString(finding.message())))));
  }

  private static void emit(
      Site site, List<Lowered> lowered, Composition composition, SnapshotView snapshot) {
    for (Site.Element element : site.elements()) {
      var box = element.box();
      System.out.println("E\t" + element.name() + "\ttrue");
      if (!site.owns(element.name(), PlanCell.Role.BASE.name())) {
        continue;
      }

      for (long y = box.min().y(); y <= box.max().y(); y++) {
        var content = composition.block(element).at(box.min().y(), y);
        for (long z = box.min().z(); z <= box.max().z(); z++) {
          for (long x = box.min().x(); x <= box.max().x(); x++) {
            var point = new Position(x, y, z);
            boolean adopted =
                element.adopts() && snapshot.read(point).filter(content::equals).isPresent();
            String role =
                adopted ? "adopt" : element.block().equals("minecraft:air") ? "clear" : "write";
            cell(element.name(), point, role, adopted ? "" : element.block());
          }
        }
      }
    }
    for (Lowered element : lowered) {
      System.out.println(
          "E\t" + element.element().name() + "\t" + (element instanceof Lowered.Composed));
      if (element instanceof Lowered.Composed composed) {
        for (Map.Entry<Position, Lowered.SetCell> entry : composed.cells().entrySet()) {
          var point = entry.getKey();
          String block = entry.getValue().block();
          cell(
              element.element().name(),
              point,
              block.equals("minecraft:air") ? "clear" : "write",
              block);
        }
      }
    }
  }

  private static void cell(String name, Position point, String role, String block) {
    System.out.println(
        "C\t" + name + "\t" + point.x() + "\t" + point.y() + "\t" + point.z() + "\t" + role + "\t"
            + block);
  }
}
