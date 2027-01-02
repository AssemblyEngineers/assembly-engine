package org.assemblyengine.engine.plan;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.assemblyengine.engine.command.Guide;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.language.explain.GuideText;
import org.assemblyengine.engine.language.explain.GuideText.Component;
import org.assemblyengine.engine.language.explain.GuideText.Installation;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.registry.ComponentRegistry;
import org.assemblyengine.engine.registry.JarDeclaration;
import org.assemblyengine.engine.registry.Loaded;
import org.jspecify.annotations.Nullable;

/// Reads the declarations that the guide describes. It opens no design file, since a broken one is
/// when a reader needs the guide most.
public final class GuideReader {
  private GuideReader() {}

  /// Describes the kinds of the world, or only those that every world has when none is open.
  public static Outcome<Guide> read(@Nullable WorldView layout, Guide.Query query)
      throws EngineIoException {
    if (layout == null) return GuideText.withoutWorld(query);
    return switch (ComponentRegistry.load(layout)) {
      case Outcome.Refused<Loaded> refused -> refused.refusedAs();
      case Outcome.Done<Loaded>(var loaded) ->
          GuideText.of(
              new GuideText.World(
                  layout.assembly(),
                  components(layout.uses(), loaded),
                  EditorProjection.metadata(loaded, List.of())),
              query);
    };
  }

  /// The lock can hold extensions that the world no longer names, so the world's list decides.
  private static List<Component> components(List<String> uses, Loaded loaded) {
    Map<String, String> releases = new TreeMap<>();
    for (byte[] jar : loaded.jarBytes().values()) {
      JarDeclaration.read(jar)
          .ifPresent(declaration ->
              JarDeclaration.release(jar)
                  .ifPresent(release -> releases.put(declaration.id(), release)));
    }
    return uses.stream()
        .map(id ->
            new Component(
                id,
                Optional.ofNullable(releases.get(id)),
                loaded.components().contains(id) ? Installation.INSTALLED : Installation.MISSING))
        .toList();
  }
}
