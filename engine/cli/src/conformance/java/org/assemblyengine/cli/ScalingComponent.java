package org.assemblyengine.cli;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.assemblyengine.canonical.json.Fingerprint;

/// The locked component of the synthetic worlds, compiled from the sources under
/// `fixture-scaling/`.
final class ScalingComponent {
  static final String ID = "test.lattice";

  private static final String DESCRIPTOR =
      "{\"id\":\"test.lattice\",\"api\":\"0.5.15\",\"requires\":[],\"exports\":[],"
          + "\"entry\":\"test.lattice.engine.Entry\",\"authoring\":{\"api\":\"0.2.3\","
          + "\"entry\":\"test.lattice.authoring.Entry\",\"exports\":[]}}";

  private ScalingComponent() {}

  /// Writes the jar into the store and locks it.
  static void install(Path root, Path store) throws IOException {
    byte[] jar = jar();
    Fingerprint fingerprint = Fingerprint.of(jar);
    Path components = Files.createDirectories(store.resolve("components"));
    Files.write(components.resolve(fingerprint.digits() + ".jar"), jar);
    Files.writeString(
        root.resolve("world.lock"),
        "{\"components\":{\"" + ID + "\":\"" + fingerprint.text() + "\"},\"libraries\":{}}");
  }

  private static byte[] jar() throws IOException {
    Path engine =
        StaleComponents.compile(Map.of("test/lattice/engine/Entry.java", source("Engine")));
    Path authoring =
        StaleComponents.compile(Map.of("test/lattice/authoring/Entry.java", source("Authoring")));
    try {
      var entries = StaleComponents.classes(engine);
      entries.add(
          new FixtureZip.Entry(
              "META-INF/assembly/authoring.jar",
              new FixtureZip.Bytes(FixtureZip.write(StaleComponents.classes(authoring)))));
      entries.add(
          new FixtureZip.Entry(
              "component.json", new FixtureZip.Bytes(DESCRIPTOR.getBytes(StandardCharsets.UTF_8))));
      return FixtureZip.write(entries);
    } finally {
      CaseFiles.delete(engine);
      CaseFiles.delete(authoring);
    }
  }

  private static String source(String name) throws IOException {
    try (var input =
        ScalingComponent.class
            .getClassLoader()
            .getResourceAsStream("fixture-scaling/" + name + ".java.txt")) {
      if (input == null) throw new IOException("missing the source of the component");
      return new String(input.readAllBytes(), StandardCharsets.UTF_8);
    }
  }
}
