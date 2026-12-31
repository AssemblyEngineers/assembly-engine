package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.registry.ComponentRegistry;
import org.assemblyengine.engine.registry.Loaded;
import org.junit.jupiter.api.Test;

/// Compares retained declarations with those registered by the retained component bytes.
class CapturedRegistrationTest {
  private static final int FIRST_KIND_INDEX = 0;

  @Test
  void refusesAChangedSolvedDeclaration() throws Exception {
    Path site =
        Path.of(System.getProperty("assembly.fixtureRoot"), "components", "shapes-optional-choice");
    try (var inspection = ComponentRegistry.inspect(site)) {
      Loaded loaded = ((Outcome.Done<Loaded>) inspection.outcome()).value();
      var fingerprints = new TreeMap<String, String>();
      loaded
          .fingerprints()
          .orElseThrow()
          .forEach((id, value) -> fingerprints.put(id, value.text()));
      var jars = new TreeMap<String, EditorResult.Source>();
      inspection
          .jarBytes()
          .forEach((path, bytes) -> jars.put(path, new EditorResult.Source(bytes)));
      var capture =
          new EditorResult.RegisteredLoad(
              fingerprints,
              List.of(),
              inspection.lockBytes(),
              Optional.of(jars),
              Optional.of(Map.of()));
      var metadata = EditorProjection.metadata(loaded, List.of());
      assertTrue(CapturedRegistration.parts(capture, metadata).isPresent());

      var kinds = new ArrayList<>(metadata.kinds());
      var original = kinds.getFirst();
      kinds.set(
          FIRST_KIND_INDEX,
          new EditorResult.Kind(
              original.component(),
              original.name(),
              original.members(),
              original.features(),
              original.reads(),
              original.docs(),
              original.optional(),
              original.choices(),
              original.fields(),
              Optional.of(Set.of("solved"))));
      var changed = new EditorResult.Metadata(kinds, Map.of(), List.of(), metadata.groups());
      Engine.sharingPhysicalReplay(() -> {
        assertTrue(CapturedRegistration.parts(capture, metadata).isPresent());
        assertTrue(CapturedRegistration.parts(capture, changed).isEmpty());
        var replaced = new LinkedHashMap<>(jars);
        replaced.replaceAll((path, source) -> {
          byte[] bytes = source.bytes();
          bytes[0] ^= 1;
          return new EditorResult.Source(bytes);
        });
        var corrupt =
            new EditorResult.RegisteredLoad(
                fingerprints,
                List.of(),
                capture.lockBytes(),
                Optional.of(replaced),
                capture.libraries());
        assertTrue(CapturedRegistration.parts(corrupt, metadata).isEmpty());
        return null;
      });
    }
  }
}
