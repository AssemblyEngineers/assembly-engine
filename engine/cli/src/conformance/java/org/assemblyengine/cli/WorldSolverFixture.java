package org.assemblyengine.cli;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.assemblyengine.engine.WorldLayout;
import tools.jackson.databind.JsonNode;

/// An offer identifies its local element through the first solved destination. The review checks
/// that every member belongs to that element and that the complete table is staged identically.
final class WorldSolverFixture {
  private WorldSolverFixture() {}

  static StaleAcceptance.Offer offer(JsonNode result) {
    var solved = result.at("/edit/documentChanges/0");
    var file = Path.of(URI.create(solved.required("newUri").asString())).getFileName().toString();
    return new StaleAcceptance.Offer(file.substring(0, file.indexOf('.')), result);
  }

  static void accept(Path site, JsonNode result) throws IOException {
    StaleAcceptance.WorldReview.read(site, List.of(offer(result))).commit();
  }

  /// A fixture that changes only a saved observation must still bind the exact changed bytes.
  static void bind(Path site, String element, String member) throws IOException {
    var bindings = StaleBindings.current(site.resolve(StaleBindings.TABLE));
    var file = site.resolve("bay/data/solved/" + element + "." + member);
    bindings.bind(element, member, Files.readAllBytes(file));
    bindings.write(site);
  }

  static JobPaths jobs(Path site) throws IOException {
    return JobPaths.world(WorldLayout.open(site));
  }
}
