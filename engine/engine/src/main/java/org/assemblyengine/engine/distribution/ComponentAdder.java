package org.assemblyengine.engine.distribution;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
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
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.registry.CarriedLibrary;
import org.assemblyengine.engine.registry.ComponentRegistry;
import org.assemblyengine.engine.registry.Families;
import org.assemblyengine.engine.registry.JarDeclaration;
import org.assemblyengine.engine.registry.SiteLock;
import org.assemblyengine.engine.store.FileDurability;
import org.assemblyengine.engine.store.RegistryFiles;
import org.jspecify.annotations.Nullable;

/// Adds components to a site's lock, from the signed index a distribution file names or from jars
/// on disk, each with the library its jar carries, locked under the component's id. A run takes the
/// lock of the site's components, reads `ae.lock`, decides which components to add and fetches and
/// checks every jar, checks that the lock to be loads with no finding it does not give now, and,
/// for a component whose library the run carries, no finding of what its jar or library holds, and
/// only then stores the jars, the libraries and `ae.lock`, so that a run that refuses or fails
/// leaves the site as it was, apart from whole jars and libraries it stored under their
/// fingerprints. A library's entry and the files of its directory are the author's once they are
/// there, and no run changes either. A signature says who published a jar and not that it is safe,
/// so every jar still goes through the checks the registry makes before it loads a class. Nothing
/// here loads a class of a component.
public final class ComponentAdder {
  /// How long a read of the host waits for a byte before the run ends.
  public static final Duration READ_TIMEOUT = Duration.ofMinutes(2);

  private static final int INDEX_LIMIT = 1_048_576;
  // The causes that are of a component's id, of the lock or of another component, and not of what
  // its jar or library holds. Refusing them for a finding the site already gives would keep it from
  // getting a library it lacks. Every other cause refuses, so a new one does until it is listed
  // here.
  private static final Map<Code, Set<Cause>> OF_THE_SITE =
      Map.of(
          Code.LOCK_COMPONENT,
          EnumSet.of(
              Cause.MISSING,
              Cause.RESERVED_SEGMENT,
              Cause.SHADOWS_COMPONENT,
              Cause.SHARED_SEGMENT,
              Cause.UNKNOWN_REQUIREMENT),
          Code.BLOCK_PACK_FAMILY,
          EnumSet.of(Cause.ASYMMETRIC_TRANSITION, Cause.SHARED_FAMILY));

  private final Path site;
  private final @Nullable WorldView layout;
  private final RegistryFiles files;
  private final Duration readTimeout;
  private final FileDurability durability;

  /// An adder on the site directory whose reads of a host wait at most `readTimeout` for a byte.
  public ComponentAdder(Path site, Duration readTimeout) {
    this(site, readTimeout, FileDurability.SYSTEM);
  }

  /// An adder whose forces go through `durability`, so a test can stop a run before any of them.
  ComponentAdder(Path site, Duration readTimeout, FileDurability durability) {
    this.site = site;
    layout = null;
    files = RegistryFiles.original(site);
    this.readTimeout = readTimeout;
    this.durability = durability;
  }

  /// Resolve the local distribution and jars from the world root, and publish its lock last.
  public ComponentAdder(WorldView layout, Duration readTimeout) {
    this.site = layout.root();
    this.layout = layout;
    files = RegistryFiles.of(layout);
    this.readTimeout = readTimeout;
    durability = FileDurability.SYSTEM;
  }

  /// Adds what the source names, or refuses with the findings that say why and changes nothing.
  ///
  /// @throws EngineIoException when a file cannot be read or written or the host cannot be reached
  public Outcome<ComponentsAdded> add(ComponentSource source) throws EngineIoException {
    try (var _ = ComponentsLock.take(files)) {
      return switch (layout == null ? SiteLock.read(site) : SiteLock.read(layout)) {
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
    var additions = new Additions(present.components(), present.libraries());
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
    var held = new TreeMap<String, byte[]>(CodePointOrder.INSTANCE);
    if (locked.isPresent()) {
      // The lock is never changed for a component it names, so another jar is refused. The same
      // jar is a repair when the site lost it or its library, and otherwise there is nothing to
      // add.
      if (!locked.get().equals(chosen.fingerprint())) {
        throw new Ended(component(Cause.LOCKED, id));
      }
      Optional<byte[]> jar = SiteStore.held(files, locked.get());
      if (jar.isPresent()) {
        Optional<CarriedLibrary> library = carried(id, jar.get(), additions);
        if (library.stream().noneMatch(files -> lacks(id, files, additions))) {
          additions.keep(id);
          library.ifPresent(files -> additions.carry(id, files));
          return;
        }
        held.put(id, jar.get());
      }
    }

    walk(host, index, new Wanted(id, chosen), held, additions);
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

  /// Fetches the chosen jar, then the jars of the components each jar requires that the lock does
  /// not name, level by level, each component once. A jar is fully checked, and what it requires
  /// judged against the index, before the next one is asked for. A jar in `held`, by its
  /// component's id, is one the site has already and is not fetched.
  private void walk(
      IndexHost host,
      ComponentIndex index,
      Wanted first,
      Map<String, byte[]> held,
      Additions additions)
      throws EngineIoException {
    var queue = new ArrayList<Wanted>();
    queue.add(first);
    var seen = new TreeSet<String>(CodePointOrder.INSTANCE);
    seen.add(first.id());

    for (int next = 0; next < queue.size(); next++) {
      Wanted wanted = queue.get(next);
      byte[] stored = held.get(wanted.id());
      byte[] jar = stored == null ? fetched(host, wanted) : stored;
      JarDeclaration declared =
          JarDeclaration.read(jar)
              .orElseThrow(() -> new Ended(component(Cause.NOT_A_COMPONENT, wanted.id())));
      Optional<CarriedLibrary> library = carried(wanted.id(), jar, additions);
      additions.add(wanted.id(), wanted.listed().fingerprint(), jar);
      library.ifPresent(files -> additions.carry(wanted.id(), files));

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
  /// and the site lacks nothing of it, and refuses a component the lock to be names with another
  /// jar.
  private void meet(String id, Fingerprint fingerprint, byte[] jar, Additions additions)
      throws EngineIoException {
    var locked = additions.locked(id);
    if (locked.isPresent() && !locked.get().equals(fingerprint)) {
      throw new Ended(component(Cause.LOCKED, id));
    }

    Optional<CarriedLibrary> library = carried(id, jar, additions);
    // A jar given twice is met again before the run has stored anything of it.
    if (locked.isPresent()
        && (additions.met(id)
            || (SiteStore.held(files, fingerprint).isPresent()
                && library.stream().noneMatch(files -> lacks(id, files, additions))))) {
      additions.keep(id);
    } else {
      additions.add(id, fingerprint, jar);
    }
    library.ifPresent(files -> additions.carry(id, files));
  }

  // Carried libraries

  /// The library a component's jar carries, once the lock is known to have no other under the
  /// component's id, since a run never changes a library the lock names. A component the run would
  /// add whose jar carries none is refused too when the lock has a library under its id.
  private static Optional<CarriedLibrary> carried(String id, byte[] jar, Additions additions) {
    Optional<CarriedLibrary> library = CarriedLibrary.of(jar);
    Optional<Fingerprint> locked = additions.library(id);
    boolean refused =
        locked.isPresent()
            && library
                .map(files -> !files.fingerprint().equals(locked.get()))
                .orElseGet(() -> additions.locked(id).isEmpty());
    if (refused) {
      throw new Ended(component(Cause.LIBRARY_LOCKED, id));
    }
    return library;
  }

  /// Whether the site is missing the lock's entry or the directory of the library of a component
  /// the lock names.
  private boolean lacks(String id, CarriedLibrary library, Additions additions) {
    return additions.library(id).isEmpty() || !SiteStore.holdsLibrary(files, library.fingerprint());
  }

  // The end of a run

  /// Checks the lock to be, and writes the jars, the libraries and then the lock, or refuses.
  private Outcome<ComponentsAdded> commit(SiteLock.Present present, Additions additions)
      throws EngineIoException {
    var done = new Outcome.Done<>(new ComponentsAdded(additions.met()));
    // A library of a component met as it is may have been edited since it was stored.
    if (!additions.changed() && additions.carried().isEmpty()) {
      return done;
    }

    byte[] lock = SiteLock.text(additions.lock(), additions.libraries());
    List<Finding> refusing = refusing(lock, additions);
    if (!refusing.isEmpty()) {
      return new Outcome.Refused<>(refusing);
    }
    if (!additions.changed()) {
      return done;
    }

    store(additions);

    // Another run or a person may have written the lock while this one waited for the host. The
    // lock to be was made from the lock read at the start, so writing it would drop that change.
    if (!SiteStore.unchanged(files, present)) {
      return new Outcome.Refused<>(List.of(component(Cause.LOCK_CHANGED, additions.first())));
    }
    SiteStore.writeLock(files, lock, durability);
    return done;
  }

  /// Stores the jars and then the libraries, and makes them durable before the lock can name them.
  private void store(Additions additions) throws EngineIoException {
    for (Map.Entry<Fingerprint, byte[]> jar : additions.jars().entrySet()) {
      SiteStore.storeJar(files, jar.getKey(), jar.getValue(), durability);
    }
    SiteStore.syncJars(files, durability);

    for (CarriedLibrary library : additions.carried().values()) {
      SiteStore.storeLibrary(files, library, durability);
    }
    if (!additions.carried().isEmpty()) {
      SiteStore.syncLibraries(files, durability);
    }
  }

  /// The findings that refuse the run, of those a load of the candidate gives before it loads a
  /// class, in the order a load gives them: each that a load of the site as it is does not give,
  /// and each that [#refusesAnyway] keeps although the site gives it.
  private List<Finding> refusing(byte[] lock, Additions additions) throws EngineIoException {
    var candidate = new ComponentRegistry.Candidate(lock, additions.jars());
    Set<String> carried = additions.carried().keySet();
    var jars = new LinkedHashSet<Place>();
    for (String id : carried) {
      // The lock to be names every component whose library the run carries.
      additions.locked(id).ifPresent(jar -> jars.add(new Place.WholeFile(files.jar(jar))));
    }

    List<Finding> known =
        findings(layout == null ? ComponentRegistry.read(site) : ComponentRegistry.read(layout))
            .stream()
            .map(ComponentAdder::withoutUnmetNames)
            .toList();
    var proposed =
        layout == null
            ? ComponentRegistry.read(site, candidate)
            : ComponentRegistry.read(layout, candidate);
    return findings(proposed).stream()
        .filter(finding ->
            !known.contains(withoutUnmetNames(finding)) || refusesAnyway(finding, carried, jars))
        .toList();
  }

  /// The finding, without the names of the components it lacks if it is of an unmet requirement.
  /// Adding one of several missing components shortens that list, and the finding stays one that
  /// the site already gives.
  private static Finding withoutUnmetNames(Finding finding) {
    return finding instanceof Finding.Named named && named.cause() == Cause.UNKNOWN_REQUIREMENT
        ? new Finding.Named(named.code(), named.cause(), named.place(), named.name())
        : finding;
  }

  /// Whether a finding is of a component whose library the run carries, by its name or by its place
  /// at the component's jar, and of what that jar or library holds. The run would answer that the
  /// component is there while it cannot be used, or would store and lock what a jar the registry
  /// refuses holds.
  static boolean refusesAnyway(Finding finding, Set<String> carried, Set<Place> jars) {
    boolean ofCarried =
        jars.contains(finding.place())
            || (finding instanceof Finding.Named named && carried.contains(named.name()));
    return ofCarried
        && !OF_THE_SITE.getOrDefault(finding.code(), Set.of()).contains(finding.cause());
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
