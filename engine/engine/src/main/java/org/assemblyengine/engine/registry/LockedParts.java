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
import org.assemblyengine.engine.editor.SocketFacts;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.reader.Refusal;
import org.assemblyengine.engine.registry.isolation.ComponentClassLoader;
import org.assemblyengine.engine.solve.LockedComponent;
import org.assemblyengine.engine.solve.PartClasses;
import org.assemblyengine.engine.store.RegistryFiles;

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
    return loaded(
        inspect(locked, (id, fingerprint) -> Jar.inspect(site, id, fingerprint, locked.keySet())));
  }

  /// Read authoring parts only from the same world store as the checked component load.
  public static Outcome<List<LockedComponent>> read(
      WorldView layout, SortedMap<String, Fingerprint> locked) throws EngineIoException {
    var files = RegistryFiles.of(layout);
    return loaded(
        inspect(locked, (id, fingerprint) -> Jar.inspect(files, id, fingerprint, locked.keySet())));
  }

  /// Reads only retained jar bytes, refusing a missing capture without consulting the site.
  static Outcome<List<LockedComponent>> read(
      SortedMap<String, Fingerprint> locked, Map<Fingerprint, byte[]> jars)
      throws EngineIoException {
    return loaded(checked(locked, jars, Jar::path));
  }

  /// A standalone part load owns its own engine loaders.
  private static Outcome<List<LockedComponent>> loaded(Outcome<Parts> inspected) {
    return switch (inspected) {
      case Outcome.Refused<Parts> refused -> ComponentRegistry.refused(refused.findings());
      case Outcome.Done<Parts>(var parts) ->
          new Outcome.Done<>(
              parts.bind(
                  ComponentRegistry.classLoaders(parts.held()), SocketFacts.Batch.UNAVAILABLE));
    };
  }

  /// Checks retained jars once, leaving the choice of loaders to each registration.
  ///
  /// @param path where the store the jars were read from keeps the jar of a fingerprint, which
  ///   every finding names
  static Outcome<Parts> checked(
      SortedMap<String, Fingerprint> locked,
      Map<Fingerprint, byte[]> jars,
      Function<Fingerprint, String> path)
      throws EngineIoException {
    return inspect(
        locked,
        (id, fingerprint) -> {
          byte[] bytes = jars.get(fingerprint);
          return bytes == null
              ? new Jar.Inspection(
                  new Reading.Refused<>(new Refusal(Cause.MISSING)),
                  path.apply(fingerprint),
                  Optional.empty())
              : Jar.inspect(bytes, id, fingerprint, locked.keySet(), path.apply(fingerprint));
        });
  }

  /// Supplies a checked jar from the selected source.
  private interface Inspector {
    /// Checks a component against its locked fingerprint.
    Jar.Inspection inspect(String id, Fingerprint fingerprint) throws EngineIoException;
  }

  /// Reads the authoring entries before any part runs.
  private static Outcome<Parts> inspect(SortedMap<String, Fingerprint> locked, Inspector inspector)
      throws EngineIoException {
    var findings = new ArrayList<Finding>();
    var held = new TreeMap<String, Jar.Held>(CodePointOrder.INSTANCE);
    var parts = new TreeMap<String, LockedComponent.AuthoringPart>(CodePointOrder.INSTANCE);
    for (Map.Entry<String, Fingerprint> component : locked.entrySet()) {
      String id = component.getKey();
      var inspected = inspector.inspect(id, component.getValue());
      String path = inspected.inputPath();
      switch (inspected.result()) {
        case Reading.Refused<Jar.Captured> broken ->
            findings.add(ComponentArchives.refusal(broken.refusal(), path, id));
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
    Compatibility.check(held, findings);
    if (!findings.isEmpty()) {
      return ComponentRegistry.refused(findings);
    }

    return new Outcome.Done<>(new Parts(held, parts, locked));
  }

  /// Only the checked archives and immutable authoring bytes survive a registration.
  record Parts(
      SortedMap<String, Jar.Held> held,
      Map<String, LockedComponent.AuthoringPart> parts,
      Map<String, Fingerprint> fingerprints) {
    /// Match each part with its engine loader in the current registration.
    List<LockedComponent> bind(
        SortedMap<String, ComponentClassLoader> loaders, SocketFacts.Batch sockets) {
      var components = new ArrayList<LockedComponent>();
      held.forEach((id, jar) ->
          components.add(
              new LockedComponent(
                  id,
                  jar.path(),
                  List.copyOf(jar.packages()),
                  List.copyOf(ComponentRegistry.closure(held, id)),
                  Optional.ofNullable(parts.get(id)),
                  ComponentRegistry.known(loaders, id),
                  Optional.of(
                      new LockedComponent.Source(
                          jar.descriptor().requires(),
                          ComponentRegistry.known(fingerprints, id),
                          jar.compatibility().release())),
                  sockets.forOwner(id))));
      return List.copyOf(components);
    }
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
