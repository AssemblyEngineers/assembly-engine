package org.assemblyengine.engine.registry;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.function.Function;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.reader.Refusal;
import org.assemblyengine.engine.registry.isolation.ComponentClassLoader;
import org.assemblyengine.engine.solve.LockedComponent;
import org.assemblyengine.engine.solve.PartClasses;

/// The components of a load as the worker reads them. Each jar is read again by the fingerprint the
/// load locked it by, so the worker reads the bytes the registry checked, and each engine part gets
/// a class loader as a load gives it. No entry is constructed and no `register` is called, so no
/// component's code runs here.
public final class LockedParts {
  private LockedParts() {}

  /// Reads the jars of a load's components and the authoring part of each that declares one.
  ///
  /// A jar that no longer keeps the rules of a jar or of its parts, its bytes no longer those of
  /// its fingerprint among them, gives the finding a load would, and then no component is given.
  ///
  /// @param locked the fingerprint of each component of the load, by id
  /// @return each component in code point order of id, or the findings of the jars that break a
  ///   rule, ordered as a load's are
  /// @throws EngineIoException when reading a jar fails other than by its bytes
  public static Outcome<List<LockedComponent>> read(
      Path site, SortedMap<String, Fingerprint> locked) throws EngineIoException {
    return read(locked, (id, fingerprint) -> Jar.inspect(site, id, fingerprint, locked.keySet()));
  }

  /// Reads only retained jar bytes, refusing a missing capture without consulting the site.
  static Outcome<List<LockedComponent>> read(
      SortedMap<String, Fingerprint> locked, Map<Fingerprint, byte[]> jars)
      throws EngineIoException {
    return read(locked, jars, ComponentRegistry::classLoaders);
  }

  /// Builds authoring entries with the loaders already used by a registered generation.
  static Outcome<List<LockedComponent>> read(
      SortedMap<String, Fingerprint> locked,
      Map<Fingerprint, byte[]> jars,
      SortedMap<String, ComponentClassLoader> loaders)
      throws EngineIoException {
    return read(locked, jars, _ -> loaders);
  }

  /// Checks the retained jars before creating their authoring entries.
  private static Outcome<List<LockedComponent>> read(
      SortedMap<String, Fingerprint> locked,
      Map<Fingerprint, byte[]> jars,
      Function<SortedMap<String, Jar.Held>, SortedMap<String, ComponentClassLoader>> loaders)
      throws EngineIoException {
    return read(
        locked,
        (id, fingerprint) -> {
          byte[] bytes = jars.get(fingerprint);
          return bytes == null
              ? new Jar.Inspection(
                  new Reading.Refused<>(new Refusal(Cause.MISSING)),
                  Jar.path(fingerprint),
                  Optional.empty())
              : Jar.inspect(bytes, id, fingerprint, locked.keySet());
        },
        loaders);
  }

  /// Supplies a checked jar from the selected source.
  private interface Inspector {
    /// Checks a component against its locked fingerprint.
    Jar.Inspection inspect(String id, Fingerprint fingerprint) throws EngineIoException;
  }

  /// Builds the parts and their loaders after every selected jar passes its checks.
  private static Outcome<List<LockedComponent>> read(
      SortedMap<String, Fingerprint> locked, Inspector inspector) throws EngineIoException {
    return read(locked, inspector, ComponentRegistry::classLoaders);
  }

  /// Uses an existing generation's loaders or creates loaders for a standalone part load.
  private static Outcome<List<LockedComponent>> read(
      SortedMap<String, Fingerprint> locked,
      Inspector inspector,
      Function<SortedMap<String, Jar.Held>, SortedMap<String, ComponentClassLoader>> loaderFactory)
      throws EngineIoException {
    var findings = new ArrayList<Finding>();
    var held = new TreeMap<String, Jar.Held>(CodePointOrder.INSTANCE);
    var parts = new TreeMap<String, LockedComponent.AuthoringPart>(CodePointOrder.INSTANCE);
    for (Map.Entry<String, Fingerprint> component : locked.entrySet()) {
      String id = component.getKey();
      String path = Jar.path(component.getValue());
      switch (inspector.inspect(id, component.getValue()).result()) {
        case Reading.Refused<Jar.Captured> broken ->
            findings.add(ComponentRegistry.refusal(broken.refusal().cause(), path, id));
        case Reading.Accepted<Jar.Captured> accepted -> {
          Jar.Held jar = accepted.value().held();
          Optional<Finding> part =
              Jar.partRefusal(jar).map(cause -> ComponentRegistry.partRefusal(cause, path, id));
          if (part.isPresent()) {
            findings.add(part.get());
          } else {
            held.put(id, jar);
            jar.descriptor()
                .authoring()
                .ifPresent(member -> parts.put(id, part(member, accepted.value())));
          }
        }
      }
    }
    if (!findings.isEmpty()) {
      return ComponentRegistry.refused(findings);
    }

    SortedMap<String, ComponentClassLoader> loaders = loaderFactory.apply(held);
    var components = new ArrayList<LockedComponent>();
    held.forEach((id, jar) ->
        components.add(
            new LockedComponent(
                id,
                jar.path(),
                List.copyOf(jar.packages()),
                List.copyOf(
                    Closure.of(
                        id,
                        member -> ComponentRegistry.known(held, member).descriptor().requires())),
                Optional.ofNullable(parts.get(id)),
                ComponentRegistry.known(loaders, id))));
    return new Outcome.Done<>(List.copyOf(components));
  }

  /// The `authoring` member of a jar and its part's data read as a jar. A declared part is always
  /// there, since the part rules held.
  private static LockedComponent.AuthoringPart part(Jar.Authoring member, Jar.Captured jar) {
    byte[] data =
        Jar.authoringData(jar)
            .orElseThrow(() -> new IllegalStateException("a declared authoring part is missing"));
    PartClasses classes =
        switch (Jar.part(data)) {
          case Reading.Accepted<SortedMap<String, byte[]>> read ->
              new PartClasses.Read(read.value());
          case Reading.Refused<SortedMap<String, byte[]>> refused ->
              new PartClasses.Refused(refused.refusal().cause());
        };
    return new LockedComponent.AuthoringPart(
        member.api(), member.entry(), member.exports(), classes);
  }
}
