package org.assemblyengine.engine.plan;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.registry.ComponentRegistry;
import org.assemblyengine.engine.solve.LockedComponent;
import org.jspecify.annotations.Nullable;

/// Reconstructs a registration and checks the declarations retained with its binding.
public final class CapturedRegistration {
  private static final ScopedValue<Replay> REPLAY = ScopedValue.newInstance();

  private CapturedRegistration() {}

  /// Keep one checked set of archives for a guarded review. Each caller still gets a fresh loader
  /// graph and checks its own declarations.
  public static <T, X extends Throwable> T sharingReplay(ScopedValue.CallableOp<T, X> operation)
      throws X {
    return ScopedValue.where(REPLAY, new Replay()).call(operation);
  }

  /// The immutable capture and the factory that can reconstruct it.
  private record Verified(
      EditorResult.RegisteredLoad load,
      Map<String, List<String>> libraries,
      Supplier<Optional<ComponentRegistry.CapturedGeneration>> factory) {}

  /// Retain only the last successful archive check within the review.
  private static final class Replay {
    private @Nullable Verified previous;

    /// The factory closes over the checked inputs only. Declaration checks stay with the caller.
    private Optional<Supplier<Optional<ComponentRegistry.CapturedGeneration>>> checked(
        EditorResult.RegisteredLoad load, Map<String, List<String>> libraries)
        throws EngineIoException {
      var verified = previous;
      if (verified != null
          && verified.libraries().equals(libraries)
          && verified.load().sameInputs(load)) {
        return Optional.of(verified.factory());
      }
      var factory = ComponentRegistry.checkedGeneration(load, libraries);
      previous = factory.isPresent() ? new Verified(load, libraries, factory.orElseThrow()) : null;
      return factory;
    }
  }

  /// Returns authoring parts only when their engine registration agrees with the capture.
  public static Optional<List<LockedComponent>> parts(
      EditorResult.RegisteredLoad load, EditorResult.Metadata metadata) throws EngineIoException {
    return generation(load, metadata).map(ComponentRegistry.CapturedGeneration::parts);
  }

  /// Returns one isolated generation only when its declarations agree with the capture.
  public static Optional<ComponentRegistry.CapturedGeneration> generation(
      EditorResult.RegisteredLoad load, EditorResult.Metadata metadata) throws EngineIoException {
    return checked(load, metadata).flatMap(Supplier::get);
  }

  /// Every fresh registration must agree with the retained declarations.
  public static Optional<Supplier<Optional<ComponentRegistry.CapturedGeneration>>> checked(
      EditorResult.RegisteredLoad load, EditorResult.Metadata metadata) throws EngineIoException {
    var checked =
        REPLAY.isBound()
            ? REPLAY.get().checked(load, metadata.libraries())
            : ComponentRegistry.checkedGeneration(load, metadata.libraries());
    return checked.map(
        factory -> () -> factory.get().filter(generation -> agrees(generation, metadata)));
  }

  /// Check both the declarations and the member order that determines their interpretation.
  private static boolean agrees(
      ComponentRegistry.CapturedGeneration generation, EditorResult.Metadata metadata) {
    var actual =
        EditorProjection.metadata(generation.loaded(), metadata.blockIds(), metadata.blockStates());
    var retainedKinds =
        metadata.kinds().stream().filter(kind -> !kind.component().equals("kernel")).toList();
    if (!retainedKinds.equals(actual.kinds())
        || !metadata.groups().equals(actual.groups())
        || (metadata.aspects().isPresent() && !metadata.aspects().equals(actual.aspects()))
        || (metadata.sockets().openings().isPresent()
            && !metadata.sockets().equals(actual.sockets()))) {
      return false;
    }
    for (int i = 0; i < retainedKinds.size(); i++) {
      if (!List.copyOf(retainedKinds.get(i).members().keySet())
          .equals(List.copyOf(actual.kinds().get(i).members().keySet()))) return false;
    }
    for (int i = 0; i < metadata.groups().size(); i++) {
      if (!List.copyOf(metadata.groups().get(i).members().keySet())
          .equals(List.copyOf(actual.groups().get(i).members().keySet()))) return false;
    }
    return true;
  }
}
