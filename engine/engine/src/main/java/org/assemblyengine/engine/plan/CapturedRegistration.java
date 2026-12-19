package org.assemblyengine.engine.plan;

import java.util.List;
import java.util.Optional;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.registry.ComponentRegistry;
import org.assemblyengine.engine.solve.LockedComponent;

/// Reconstructs a registration and checks the declarations retained with its binding.
public final class CapturedRegistration {
  private CapturedRegistration() {}

  /// Returns authoring parts only when their engine registration agrees with the capture.
  public static Optional<List<LockedComponent>> parts(
      EditorResult.RegisteredLoad load, EditorResult.Metadata metadata) throws EngineIoException {
    return generation(load, metadata).map(ComponentRegistry.CapturedGeneration::parts);
  }

  /// Returns one isolated generation only when its declarations agree with the capture.
  public static Optional<ComponentRegistry.CapturedGeneration> generation(
      EditorResult.RegisteredLoad load, EditorResult.Metadata metadata) throws EngineIoException {
    var generation = ComponentRegistry.capturedGeneration(load, metadata.libraries());
    if (generation.isEmpty()) return Optional.empty();
    var actual =
        EditorProjection.metadata(
            generation.orElseThrow().loaded(), metadata.blockIds(), metadata.blockStates());
    var retainedKinds =
        metadata.kinds().stream().filter(kind -> !kind.component().equals("kernel")).toList();
    if (!retainedKinds.equals(actual.kinds()) || !metadata.groups().equals(actual.groups())) {
      return Optional.empty();
    }
    for (int i = 0; i < retainedKinds.size(); i++) {
      if (!List.copyOf(retainedKinds.get(i).members().keySet())
          .equals(List.copyOf(actual.kinds().get(i).members().keySet()))) return Optional.empty();
    }
    for (int i = 0; i < metadata.groups().size(); i++) {
      if (!List.copyOf(metadata.groups().get(i).members().keySet())
          .equals(List.copyOf(actual.groups().get(i).members().keySet()))) return Optional.empty();
    }
    return generation;
  }
}
