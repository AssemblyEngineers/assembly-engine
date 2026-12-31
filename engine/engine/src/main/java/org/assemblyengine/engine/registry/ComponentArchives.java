package org.assemblyengine.engine.registry;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.FindingCells;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.reader.Refusal;
import org.assemblyengine.engine.registry.isolation.Api;
import org.assemblyengine.engine.registry.isolation.Reach;
import org.assemblyengine.engine.store.RegistryFiles;

/// Captures component archives and checks the rules that must hold before any class is loaded.
final class ComponentArchives {
  // The owner of a kernel finding and the segment of the kernel's role `core:base`.
  private static final Set<String> RESERVED = Set.of("kernel", "core");

  /// Whether to retain refused and absent archives for editor checkpoints.
  enum CaptureMode {
    PLAN,
    EDITOR
  }

  /// The jars that kept the checks and the bytes those checks read.
  record Checked(SortedMap<String, Jar.Held> held, Map<String, byte[]> bytes, Set<String> absent) {}

  private final RegistryFiles files;
  private final Map<Fingerprint, byte[]> staged;
  private final Set<String> locked;
  private final CaptureMode mode;
  private final Map<Fingerprint, Jar.Inspection> captured = new LinkedHashMap<>();

  /// The cache belongs to one capture and must not supply archives to a later one.
  private ComponentArchives(
      RegistryFiles files, Map<Fingerprint, byte[]> staged, Set<String> locked, CaptureMode mode) {
    this.files = files;
    this.staged = staged;
    this.locked = locked;
    this.mode = mode;
  }

  /// Admit archives in lock order before judging the package claims of the whole candidate set.
  static Checked check(
      RegistryFiles files,
      Lock lock,
      Map<Fingerprint, byte[]> staged,
      List<Finding> findings,
      CaptureMode mode)
      throws EngineIoException {
    var sources = new ComponentArchives(files, staged, lock.components().keySet(), mode);
    var segments = new TreeMap<String, Integer>(CodePointOrder.INSTANCE);
    lock.components().keySet().forEach(id -> segments.merge(segment(id), 1, Integer::sum));

    var candidates = new TreeMap<String, Jar.Held>(CodePointOrder.INSTANCE);
    var inputs = new CapturedInputs();
    for (var component : lock.components().entrySet()) {
      String id = component.getKey();
      Archive archive = sources.materialize(id, component.getValue(), segments);
      if (mode == CaptureMode.EDITOR) inputs.retain(archive.inspection().orElseThrow());
      admitted(archive, inputs, findings).ifPresent(jar -> candidates.put(id, jar));
    }
    return new Checked(checkIsolation(candidates, findings), inputs.bytes, inputs.absent);
  }

  /// The id rule is known before reading a jar. Editor capture keeps even jars skipped by a plan.
  private record Archive(
      String id, String path, Optional<Cause> idRefusal, Optional<Jar.Inspection> inspection) {}

  /// A plan can skip a refused id entirely, including resolution of its archive path.
  private Archive materialize(String id, Fingerprint fingerprint, Map<String, Integer> segments)
      throws EngineIoException {
    Optional<Cause> idRefusal = segmentRefusal(id, segments);
    Optional<Jar.Inspection> inspection =
        mode == CaptureMode.PLAN && idRefusal.isPresent()
            ? Optional.empty()
            : Optional.of(inspect(id, fingerprint));
    return new Archive(id, files.jar(fingerprint), idRefusal, inspection);
  }

  /// One editor capture reads a fingerprint once, but checks the descriptor against each id.
  private Jar.Inspection inspect(String id, Fingerprint fingerprint) throws EngineIoException {
    Jar.Inspection previous = captured.get(fingerprint);
    if (previous != null)
      return Jar.recheck(previous, id, fingerprint, locked, files.jar(fingerprint));

    byte[] bytes = staged.get(fingerprint);
    Jar.Inspection inspection =
        bytes == null
            ? Jar.inspect(files, id, fingerprint, locked)
            : Jar.inspect(bytes, id, fingerprint, locked, files.jar(fingerprint));
    if (mode == CaptureMode.EDITOR) captured.put(fingerprint, inspection);
    return inspection;
  }

  /// A reserved id is refused for its segment even when another id shares it.
  private static Optional<Cause> segmentRefusal(String id, Map<String, Integer> segments) {
    String segment = segment(id);
    if (RESERVED.contains(segment)) return Optional.of(Cause.RESERVED_SEGMENT);
    return ComponentRegistry.known(segments, segment) > 1
        ? Optional.of(Cause.SHARED_SEGMENT)
        : Optional.empty();
  }

  /// Only id, jar and API package rules decide which jars participate in package ownership.
  private static Optional<Jar.Held> admitted(
      Archive archive, CapturedInputs inputs, List<Finding> findings) {
    if (archive.idRefusal().isPresent()) {
      findings.add(
          ComponentRegistry.refusal(
              archive.idRefusal().orElseThrow(), archive.path(), archive.id()));
      return Optional.empty();
    }
    return switch (archive.inspection().orElseThrow().result()) {
      case Reading.Refused<Jar.Captured> broken -> {
        Refusal refusal = broken.refusal();
        findings.add(
            refusal.cause() == Cause.UNKNOWN_REQUIREMENT
                ? Finding.Named.unmetRequirement(
                    new Place.WholeFile(archive.path()), archive.id(), refusal.reason())
                : ComponentRegistry.refusal(refusal.cause(), archive.path(), archive.id()));
        yield Optional.empty();
      }
      case Reading.Accepted<Jar.Captured> accepted -> {
        Jar.Captured source = accepted.value();
        inputs.bytes.put(source.inputPath(), source.bytes());
        Jar.Held jar = source.held();
        if (jar.packages().stream().anyMatch(Api.PACKAGES::contains)) {
          findings.add(ComponentRegistry.refusal(Cause.SHADOWS_API, archive.path(), archive.id()));
          yield Optional.empty();
        }
        yield Optional.of(jar);
      }
    };
  }

  /// Paths include resolved external targets, while findings name the locked archive path.
  private static final class CapturedInputs {
    private final Map<String, byte[]> bytes = new TreeMap<>(CodePointOrder.INSTANCE);
    private final Set<String> absent = new TreeSet<>(CodePointOrder.INSTANCE);

    /// A missing archive is an input to the generation alongside captured bytes.
    private void retain(Jar.Inspection source) {
      source
          .bytes()
          .ifPresentOrElse(
              value -> bytes.put(source.inputPath(), value), () -> absent.add(source.inputPath()));
    }
  }

  /// Check every candidate against the same package claims, even if it would fail a later rule.
  private static SortedMap<String, Jar.Held> checkIsolation(
      SortedMap<String, Jar.Held> candidates, List<Finding> findings) {
    Set<String> shared = sharedPackages(candidates);
    var kept = new TreeMap<String, Jar.Held>(CodePointOrder.INSTANCE);
    candidates.forEach((id, jar) ->
        isolationRefusal(id, jar, shared).ifPresentOrElse(findings::add, () -> kept.put(id, jar)));
    return kept;
  }

  /// A jar contributes at most one claim per package, including the unnamed package.
  private static Set<String> sharedPackages(SortedMap<String, Jar.Held> candidates) {
    var owned = new TreeSet<String>(CodePointOrder.INSTANCE);
    var shared = new TreeSet<String>(CodePointOrder.INSTANCE);
    for (Jar.Held jar : candidates.values()) {
      for (String pkg : jar.packages()) {
        if (!owned.add(pkg)) shared.add(pkg);
      }
    }
    return shared;
  }

  /// A part refusal must not hide a class refusal, and neither can hide a package collision.
  private static Optional<Finding> isolationRefusal(String id, Jar.Held jar, Set<String> shared) {
    if (jar.packages().stream().anyMatch(shared::contains)) {
      return Optional.of(ComponentRegistry.refusal(Cause.SHADOWS_COMPONENT, jar.path(), id));
    }
    return Reach.check(jar.classes())
        .<Finding>map(scan ->
            new Finding.Named(
                Code.LOCK_COMPONENT,
                scan.cause(),
                new Place.WholeFile(jar.path()),
                id,
                FindingCells.NONE,
                scan.examples()))
        .or(() ->
            Jar.partRefusal(jar)
                .map(cause -> ComponentRegistry.partRefusal(cause, jar.path(), id)));
  }

  /// The last segment of a component id: the `Name` after its last `.`.
  static String segment(String id) {
    return id.substring(id.lastIndexOf('.') + 1);
  }
}
