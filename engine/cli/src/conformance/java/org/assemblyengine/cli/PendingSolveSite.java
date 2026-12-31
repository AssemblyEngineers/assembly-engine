package org.assemblyengine.cli;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.Engine;

/// Realizes the upstream premises of each pending solve case as a saved site: a locked component
/// whose `mode` selects how its lowerer answers, saved solved files, and one stored snapshot that
/// holds stone at X 3 and air at every other cell of the `Y 64, Z 0` row.
record PendingSolveSite(Path root, String snapshot) {
  static final Path FIXTURES = Path.of(System.getProperty("assembly.fixtureRoot"));
  static final String COMPONENT = "fixture.pendingsolve";
  static final String REGISTRY = "505d56eea4246a5ab8b6fb623310d59831a0f8549a4e77ba69b3b663aab5e977";
  static final String DESIGN = "bay/routes.ae";

  /// The solved file a route has: none, one for the site's current inputs, one saved for other
  /// bounds, or bytes that are no envelope.
  enum Solved {
    NONE,
    CURRENT,
    STALE,
    INVALID
  }

  /// One `route` declaration, alone on its line, with its members as the design writes them.
  record Route(String name, String members, Solved solved) {}

  /// The routes each case declares, in line order, three lines apart from line 1.
  static final Map<String, List<Route>> CASES =
      Map.of(
          "absence",
          List.of(
              new Route("route", "mode = 1", Solved.NONE),
              new Route("optional", "mode = 0 x = 4", Solved.NONE),
              new Route("tie", "mode = 0 inputs = [route]", Solved.NONE)),
          "legacy",
          List.of(new Route("route", "mode = 3", Solved.CURRENT)),
          "mixed",
          List.of(
              new Route("route", "mode = 0", Solved.STALE),
              new Route("damaged", "mode = 0 inputs = [route]", Solved.INVALID),
              new Route("tie", "mode = 0 inputs = [damaged, route]", Solved.NONE),
              new Route("gap", "mode = 5", Solved.NONE)),
          "ready",
          List.of(
              new Route("route", "mode = 0 x = 5", Solved.NONE),
              new Route("other", "mode = 1", Solved.CURRENT),
              new Route("caught", "mode = 4", Solved.NONE)),
          "stale",
          stale(Solved.STALE, "mode = 2"));

  /// The routes of cases whose editor compiled an earlier solve first, as they were then.
  static final Map<String, List<Route>> PREVIOUS =
      Map.of("stale", stale(Solved.CURRENT, "mode = 0"));

  private static List<Route> stale(Solved route, String span) {
    return List.of(
        new Route("route", "mode = 0 x = 12", route),
        new Route("span", span, Solved.CURRENT),
        new Route("tie", "mode = 0 x = 13 inputs = [route, span]", Solved.NONE),
        new Route("cap", "mode = 0 x = 3", Solved.NONE));
  }

  /// Installs the component, the stored files and the routes in a new site directory.
  static PendingSolveSite install(Path path, List<Route> routes) throws IOException {
    Path root = Files.createDirectory(path).toRealPath();
    installWorld(root, "\"" + COMPONENT + "\"");
    installComponent(root);
    String snapshot = StaleRun.inputs(root).snapshot().orElseThrow().digits();

    var site = new PendingSolveSite(root, snapshot);
    site.design(routes);
    return site;
  }

  /// Rewrites the design and the solved files, removing those the routes no longer have.
  void design(List<Route> routes) throws IOException {
    Path solved = Files.createDirectories(root.resolve("bay/data/solved"));
    var bindings = new StaleBindings();
    var source = new StringBuilder();
    for (Route route : routes) {
      if (!source.isEmpty()) source.append("\n\n");
      source.append("route ").append(route.name()).append(" { ").append(route.members());
      source.append(" }\n");

      Path file = solved.resolve(route.name() + ".answer");
      switch (route.solved()) {
        case NONE -> Files.deleteIfExists(file);
        case CURRENT -> Files.write(file, envelope(15));
        case STALE -> Files.write(file, envelope(14));
        case INVALID -> Files.write(file, new byte[] {0});
      }
      if (route.solved() != Solved.NONE) {
        bindings.bind(route.name(), "answer", Files.readAllBytes(file));
      }
    }
    bindings.write(root);
    Files.writeString(root.resolve(DESIGN), source, StandardCharsets.UTF_8);
  }

  /// The arguments that select the stored snapshot and registry dump.
  List<String> stored() {
    return List.of("--snapshot", snapshot, "--registry", REGISTRY);
  }

  /// A real envelope whose saved context differs from the site's only by its maximum X.
  private static byte[] envelope(int maxX) {
    String context =
        "{\"bounds\":[[0,64,0],["
            + maxX
            + ",79,15]],\"groups\":[],\"member\":\"answer\",\"protections\":[]}";
    return Engine.solvedEnvelope(context.getBytes(StandardCharsets.UTF_8), new byte[] {42});
  }

  /// Stores one chunk from Y 64 whose only stone is at X 3, Z 0, and the vanilla registry dump.
  static String installStored(Path root) throws IOException {
    return installSnapshot(root.resolve(".ae"));
  }

  /// Use the same identity and bounds in the solver and the world that supplied its history.
  static Path installWorld(Path root, String uses) throws IOException {
    Files.createDirectories(root.resolve("bay"));
    Path store = Files.createDirectories(root.resolve(".ae-world"));
    Files.writeString(
        root.resolve("world.ae"), "world town { language = 1 format = 2 uses = [" + uses + "] }");
    Files.writeString(
        root.resolve("bay/assembly.ae"),
        "assembly bay { dimension = \"minecraft:overworld\""
            + " bounds = { min = [0, 64, 0] max = [15, 79, 15] } }");
    Files.writeString(
        store.resolve("format.json"), "{\"features\":[],\"format\":2,\"world\":\"town\"}");
    installSnapshot(store);
    return store;
  }

  static String installSnapshot(Path store) throws IOException {
    byte[] bytes =
        ("{\"box\":{\"count_x\":1,\"count_z\":1,\"cx\":0,\"cz\":0},\"chunks\":[{\"chunk\":[0,0],"
                + "\"palette\":[{\"block\":\"minecraft:air\",\"properties\":{}},"
                + "{\"block\":\"minecraft:stone\",\"properties\":{}}],"
                + "\"runs\":[0,3,1,1,0,4092],\"status\":\"ok\"}],"
                + "\"dimension\":\"minecraft:overworld\",\"height\":16,\"min_y\":64,\"tick\":1200}")
            .getBytes(StandardCharsets.UTF_8);
    String snapshot = Fingerprint.of(bytes).digits();
    Path snapshots = Files.createDirectories(store.resolve("snapshots"));
    Files.write(snapshots.resolve(snapshot + ".json"), bytes);

    Path registries = Files.createDirectories(store.resolve("registry"));
    Files.copy(
        FIXTURES.resolve(
            "snapshot-store/registry-vanilla-physics/.ae/registry/" + REGISTRY + ".json"),
        registries.resolve(REGISTRY + ".json"));
    return snapshot;
  }

  /// Packages the engine entry, its lowerer and the authoring entry in a locked component jar.
  private static void installComponent(Path root) throws IOException {
    String descriptor =
        "{\"id\":\"fixture.pendingsolve\",\"api\":\"0.5.15\",\"requires\":[],\"exports\":[],"
            + "\"entry\":\"fixture.pendingsolve.engine.Entry\",\"authoring\":{\"api\":\"0.2.1\","
            + "\"entry\":\"fixture.pendingsolve.authoring.Entry\",\"exports\":[]}}";
    byte[] authoring =
        FixtureZip.write(List.of(classEntry("fixture/pendingsolve/authoring/Entry.class")));
    byte[] jar =
        FixtureZip.write(
            List.of(
                classEntry("fixture/pendingsolve/engine/Entry.class"),
                classEntry("fixture/pendingsolve/engine/Entry$Modes.class"),
                new FixtureZip.Entry(
                    "META-INF/assembly/authoring.jar", new FixtureZip.Bytes(authoring)),
                new FixtureZip.Entry(
                    "component.json",
                    new FixtureZip.Bytes(descriptor.getBytes(StandardCharsets.UTF_8)))));
    Fingerprint fingerprint = Fingerprint.of(jar);

    Path components = Files.createDirectories(root.resolve(".ae-world/components"));
    Files.write(components.resolve(fingerprint.digits() + ".jar"), jar);
    Files.writeString(
        root.resolve("world.lock"),
        "{\"components\":{\"fixture.pendingsolve\":\""
            + fingerprint.text()
            + "\"},\"libraries\":{}}");
  }

  private static FixtureZip.Entry classEntry(String name) throws IOException {
    try (var input = PendingSolveSite.class.getClassLoader().getResourceAsStream(name)) {
      if (input == null) throw new IOException("missing fixture class " + name);
      return new FixtureZip.Entry(name, new FixtureZip.Bytes(input.readAllBytes()));
    }
  }
}
