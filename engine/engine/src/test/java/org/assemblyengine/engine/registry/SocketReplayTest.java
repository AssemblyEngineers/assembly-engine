package org.assemblyengine.engine.registry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.registry.socket.Provider;
import org.assemblyengine.engine.store.RegistryFiles;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Offers;
import org.assemblyengine.extension.api.ReferencePlace;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.Socket;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// A fresh reference calculation must register the providers as well as its own component.
public class SocketReplayTest {
  /// The owner's exported interface.
  public interface Radius {
    Socket<Radius> SOCKET = new Socket<>("sample.shape", new Name("radius"), Radius.class);

    long distance();
  }

  /// Read the offered distance when calculating the reference place, after registration.
  public static final class Opener implements Component, ReferencePlace.Calculation {
    private Offers<Radius> radii;

    @Override
    public void register(Registry registry) {
      radii = registry.socket(Radius.SOCKET);
      var size = Member.required(new Name("size"), Member.Type.INTEGER);
      registry.elementKindWithReferencePlace(
          ElementKind.dataOnly(new Name("mark"), List.of(size)),
          new ReferencePlace(
              "sample.radius.1",
              List.of(ReferencePlace.Path.value("size", Member.Type.INTEGER)),
              this));
    }

    @Override
    public Optional<ReferencePlace.Bound> calculate(ReferencePlace.Projection design) {
      var radius = radii.find(new Name("near")).orElse(null);
      if (radius == null) return Optional.empty();
      var at = new Position(0, 0, 0);
      return Optional.of(
          new ReferencePlace.Bound(List.of(new Box(at, at)), radius.distance(), 0, 0));
    }
  }

  @Test
  void isolatedCalculationsReplayLaterProvidersWithFreshState(@TempDir Path root)
      throws IOException {
    var site = new SocketSite(RegistryFiles.original(root));
    site.add(
        "sample.shape",
        Opener.class,
        List.of(),
        List.of(Radius.class.getPackageName()),
        Radius.class);
    site.add("sample.span", Provider.class, List.of("sample.shape"), List.of());
    site.lock();
    var result = ComponentRegistry.load(root);
    var loaded = (Loaded) assertInstanceOf(Outcome.Done.class, result, result.toString()).value();
    var place = loaded.registrations().getFirst().referencePlace().orElseThrow();
    var projection =
        new ReferencePlace.Projection(
            Optional.of(new Name("point")),
            Map.of("size", new ReferencePlace.Input(ReferencePlace.Source.WRITTEN, List.of(1L))));
    assertEquals(1, place.calculation().calculate(projection).orElseThrow().horizontal());
    assertEquals(1, place.calculation().calculate(projection).orElseThrow().horizontal());
  }
}
