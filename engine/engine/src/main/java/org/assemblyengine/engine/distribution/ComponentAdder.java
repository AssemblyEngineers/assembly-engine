package org.assemblyengine.engine.distribution;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Optional;
import java.util.TreeSet;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.command.ComponentSource;
import org.assemblyengine.engine.command.ComponentsAdded;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.registry.ComponentRegistry;
import org.assemblyengine.engine.registry.Families;
import org.assemblyengine.engine.registry.JarDeclaration;
import org.assemblyengine.engine.registry.SiteLock;

/// Adds components to a site's lock, from the signed index a distribution file names or from jars
/// on disk. A run takes the lock of the site's components, reads `ae.lock`, decides which
/// components to add and fetches and checks every jar, checks that the lock to be loads with no
/// finding it does not give now, and only then stores the jars and writes `ae.lock`, so that a run
/// that refuses or fails leaves the site as it was. A signature says who published a jar and not
/// that it is safe, so every jar still goes through the checks the registry makes before it loads a
/// class. Nothing here loads a class of a component.
public final class ComponentAdder {
  /// How long a read of the host waits for a byte before the run ends.
  public static final Duration READ_TIMEOUT = Duration.ofMinutes(2);

  private static final int INDEX_LIMIT = 1_048_576;

  private final Path site;
  private final Duration readTimeout;

  /// An adder on the site directory whose reads of a host wait at most `readTimeout` for a byte.
  public ComponentAdder(Path site, Duration readTimeout) {
    this.site = site;
    this.readTimeout = readTimeout;
  }

  /// Adds what the source names, or refuses with the findings that say why and changes nothing.
  ///
  /// @throws EngineIoException when a file cannot be read or written or the host cannot be reached
  public Outcome<ComponentsAdded> add(ComponentSource source) throws EngineIoException {
    try (var _ = ComponentsLock.take(site)) {
      return switch (SiteLock.read(site)) {
        case Outcome.Refused<SiteLock.Present> refused -> refused.refusedAs();
        case Outcome.Done<SiteLock.Present> present -> run(source, present.value());
      };
    }
  }

  /// Ends a run at the first step that refuses, carrying its finding to the end of the run.
  private static final class Ended extends RuntimeException {
    private static final long serialVersionUID = 1L;

    private final transient Finding finding;

    Ended(Finding finding) {
      super(finding.message());
      this.finding = finding;
    }

    Finding finding() {
      return finding;
    }
  }

  /// A component to fetch and the jar the index lists for the version chosen.
  private record Wanted(String id, ComponentIndex.Listed listed) {}

  /// Decides what the source adds to the lock that was read, and commits it, or ends with the
  /// finding of the first step that refuses.
  private Outcome<ComponentsAdded> run(ComponentSource source, SiteLock.Present present)
      throws EngineIoException {
    var additions = new Additions(present.components());
    try {
      switch (source) {
        case ComponentSource.Index index -> fromIndex(index, additions);
        case ComponentSource.Files files -> fromFiles(files, additions);
      }
      return commit(present, additions);
    } catch (Ended ended) {
      return new Outcome.Refused<>(List.of(ended.finding()));
    }
  }

  // The central form

  /// Reads the distribution file and the signed index it names, chooses the version of the
  /// component and walks the components it requires.
  private void fromIndex(ComponentSource.Index request, Additions additions)
      throws EngineIoException {
    DistributionFile distribution = distribution(request.distribution());
    var host = new IndexHost(distribution.index(), readTimeout);
    ComponentIndex index = signedIndex(host, distribution);

    String id = request.id();
    ComponentIndex.Listed chosen = chosen(request, index);
    Optional<Fingerprint> locked = additions.locked(id);
    if (locked.isPresent()) {
      // The lock is never changed for a component it names, so another jar is refused. The same
      // jar is a repair when the site lost it, and otherwise there is nothing to add.
      if (!locked.get().equals(chosen.fingerprint())) {
        throw new Ended(component(Cause.LOCKED, id));
      }
      if (SiteStore.holds(site, locked.get())) {
        additions.keep(id);
        return;
      }
    }

    walk(host, index, new Wanted(id, chosen), additions);
  }

  /// The jar of the version the command line names, or of the highest version the index lists for
  /// the component, compared as three numbers.
  private static ComponentIndex.Listed chosen(ComponentSource.Index request, ComponentIndex index) {
    NavigableMap<ComponentVersion, ComponentIndex.Listed> versions =
        index
            .versions(request.id())
            .orElseThrow(() -> new Ended(component(Cause.UNKNOWN_COMPONENT, request.id())));
    if (request.version().isEmpty()) {
      return versions.lastEntry().getValue();
    }

    return ComponentVersion.parse(request.version().get())
        .flatMap(version -> Optional.ofNullable(versions.get(version)))
        .orElseThrow(() -> new Ended(component(Cause.UNKNOWN_VERSION, request.id())));
  }

  /// Fetches the chosen jar, then the jars of the components each fetched jar requires that the
  /// lock does not name, level by level, each component once. A jar is fully checked, and what it
  /// requires judged against the index, before the next one is asked for.
  private void walk(IndexHost host, ComponentIndex index, Wanted first, Additions additions)
      throws EngineIoException {
    var queue = new ArrayList<Wanted>();
    queue.add(first);
    var seen = new TreeSet<String>(CodePointOrder.INSTANCE);
    seen.add(first.id());

    for (int next = 0; next < queue.size(); next++) {
      Wanted wanted = queue.get(next);
      byte[] jar = fetched(host, wanted);
      JarDeclaration declared =
          JarDeclaration.read(jar)
              .orElseThrow(() -> new Ended(component(Cause.NOT_A_COMPONENT, wanted.id())));
      additions.add(wanted.id(), wanted.listed().fingerprint(), jar);

      // A component the lock names is the author's to keep, and one met earlier in the walk is
      // in `seen`, so each component is fetched once and a cycle ends.
      for (String required : declared.requires()) {
        if (additions.locked(required).isEmpty() && seen.add(required)) {
          queue.add(new Wanted(required, highest(index, required)));
        }
      }
    }
  }

  /// The highest version the index lists of a component that a jar requires.
  private static ComponentIndex.Listed highest(ComponentIndex index, String id) {
    return index
        .versions(id)
        .orElseThrow(() -> new Ended(component(Cause.UNKNOWN_COMPONENT, id)))
        .lastEntry()
        .getValue();
  }

  /// The bytes of one jar of the index, once they are as long as the index says and have the
  /// fingerprint it gives.
  private static byte[] fetched(IndexHost host, Wanted wanted) throws EngineIoException {
    ComponentIndex.Listed listed = wanted.listed();
    // One byte more than the index says, so a jar that is longer shows it and a host that never
    // stops sending is cut off.
    IndexHost.Answer answer =
        host.get("components/" + listed.fingerprint().digits() + ".jar", listed.size() + 1);
    if (!answer.ok()) {
      throw new Ended(component(Cause.UNAVAILABLE, wanted.id()));
    }

    byte[] jar = answer.body();
    if (jar.length != listed.size()) {
      throw new Ended(component(Cause.WRONG_SIZE, wanted.id()));
    }
    if (!Fingerprint.of(jar).equals(listed.fingerprint())) {
      throw new Ended(component(Cause.FINGERPRINT_MISMATCH, wanted.id()));
    }
    return jar;
  }

  /// The distribution file the command line names.
  private DistributionFile distribution(String path) throws EngineIoException {
    byte[] bytes;
    try {
      bytes = Files.readAllBytes(site.resolve(path));
    } catch (IOException e) {
      throw new EngineIoException(path, "reading the file", e);
    }

    return switch (DistributionFile.read(bytes, path)) {
      case Reading.Refused<DistributionFile> refused ->
          throw new Ended(index(refused.refusal().cause(), new Place.WholeFile(path), path));
      case Reading.Accepted<DistributionFile> accepted -> accepted.value();
    };
  }

  /// The index the host serves, once a key of the distribution file has signed the bytes served.
  private static ComponentIndex signedIndex(IndexHost host, DistributionFile distribution)
      throws EngineIoException {
    String address = host.address();
    // One byte more than the limit, so an index that is longer shows it.
    IndexHost.Answer served = host.get("index.json", INDEX_LIMIT + 1);
    if (!served.ok()) {
      throw new Ended(index(Cause.UNAVAILABLE, Place.NONE, address));
    }
    if (served.body().length > INDEX_LIMIT) {
      throw new Ended(index(Cause.TOO_LARGE, Place.NONE, address));
    }

    IndexHost.Answer signature = host.get("index.json.sig", IndexSignature.READ_LIMIT);
    if (!signature.ok()) {
      throw new Ended(index(Cause.UNSIGNED, Place.NONE, address));
    }
    boolean signed =
        IndexSignature.read(signature.body())
            .filter(raw -> IndexSignature.verifies(served.body(), raw, distribution.keys()))
            .isPresent();
    if (!signed) {
      throw new Ended(index(Cause.BAD_SIGNATURE, Place.NONE, address));
    }

    // Only a signed index is read, so one that no listed key signed is refused as such whatever
    // else is wrong with it.
    return switch (ComponentIndex.read(served.body())) {
      case Reading.Refused<ComponentIndex> refused ->
          throw new Ended(index(refused.refusal().cause(), Place.NONE, address));
      case Reading.Accepted<ComponentIndex> accepted -> accepted.value();
    };
  }

  // The form with files

  /// Reads each jar the command line names, in the order given, and meets its component.
  private void fromFiles(ComponentSource.Files files, Additions additions)
      throws EngineIoException {
    for (String path : files.paths()) {
      byte[] jar;
      try {
        jar = Files.readAllBytes(site.resolve(path));
      } catch (IOException e) {
        throw new EngineIoException(path, "reading the file", e);
      }

      JarDeclaration declared =
          JarDeclaration.read(jar)
              .orElseThrow(() -> new Ended(component(Cause.NOT_A_COMPONENT, path)));
      meet(declared.id(), Fingerprint.of(jar), jar, additions);
    }
  }

  /// Adds the component of a jar from disk, unless the lock to be names it with this jar already
  /// and the site holds the jar, and refuses a component the lock to be names with another jar.
  private void meet(String id, Fingerprint fingerprint, byte[] jar, Additions additions)
      throws EngineIoException {
    var locked = additions.locked(id);
    if (locked.isPresent()) {
      if (!locked.get().equals(fingerprint)) {
        throw new Ended(component(Cause.LOCKED, id));
      }
      if (additions.met(id) || SiteStore.holds(site, fingerprint)) {
        additions.keep(id);
        return;
      }
    }

    additions.add(id, fingerprint, jar);
  }

  // The end of a run

  /// Checks the lock to be, and writes the jars and then the lock, or refuses.
  private Outcome<ComponentsAdded> commit(SiteLock.Present present, Additions additions)
      throws EngineIoException {
    var done = new Outcome.Done<>(new ComponentsAdded(additions.met()));
    if (!additions.changed()) {
      return done;
    }

    byte[] lock = SiteLock.text(additions.lock(), present.libraries());
    List<Finding> fresh = fresh(new ComponentRegistry.Candidate(lock, additions.jars()));
    if (!fresh.isEmpty()) {
      return new Outcome.Refused<>(fresh);
    }

    for (Map.Entry<Fingerprint, byte[]> jar : additions.jars().entrySet()) {
      SiteStore.storeJar(site, jar.getKey(), jar.getValue());
    }
    SiteStore.syncJars(site);

    // Another run or a person may have written the lock while this one waited for the host. The
    // lock to be was made from the lock read at the start, so writing it would drop that change.
    if (!SiteStore.unchanged(site, present)) {
      return new Outcome.Refused<>(List.of(component(Cause.LOCK_CHANGED, additions.first())));
    }
    SiteStore.writeLock(site, lock);
    return done;
  }

  /// The findings a load of the candidate gives before it loads a class that a load of the site as
  /// it is does not give, in the order a load gives them.
  private List<Finding> fresh(ComponentRegistry.Candidate candidate) throws EngineIoException {
    List<Finding> known = findings(ComponentRegistry.read(site));
    return findings(ComponentRegistry.read(site, candidate)).stream()
        .filter(finding -> !known.contains(finding))
        .toList();
  }

  private static List<Finding> findings(Outcome<Families> read) {
    return read instanceof Outcome.Refused<Families> refused ? refused.findings() : List.of();
  }

  private static Finding index(Cause cause, Place place, String name) {
    return new Finding.Named(Code.DISTRIBUTION_INDEX, cause, place, name);
  }

  private static Finding component(Cause cause, String name) {
    return new Finding.Named(Code.DISTRIBUTION_COMPONENT, cause, Place.NONE, name);
  }
}
