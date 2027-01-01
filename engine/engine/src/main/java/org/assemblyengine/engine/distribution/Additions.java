package org.assemblyengine.engine.distribution;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.SortedMap;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.command.ComponentsAdded;
import org.assemblyengine.engine.registry.CarriedLibrary;
import org.assemblyengine.engine.registry.ComponentVersion;
import org.assemblyengine.engine.registry.JarDeclaration;

/// What a run has decided so far: the lock it will write, the jars and libraries it will store, and
/// each component it has met, in the order it met them. What the lock named at the start is kept,
/// since whether a library may change is judged against it.
final class Additions {
  private final Map<String, Fingerprint> componentsAtStart;
  private final Map<String, Fingerprint> librariesAtStart;
  private final SortedMap<String, Fingerprint> locked;
  private final SortedMap<String, Fingerprint> libraries;
  private final List<ComponentsAdded.Met> met = new ArrayList<>();
  private final Map<Fingerprint, byte[]> jars = new LinkedHashMap<>();
  private final Map<String, CarriedLibrary> carried = new LinkedHashMap<>();
  private final Map<String, ComponentVersion> releases = new TreeMap<>(CodePointOrder.INSTANCE);

  /// Starts from the components and libraries the lock already names.
  Additions(Map<String, Fingerprint> components, Map<String, Fingerprint> libraries) {
    componentsAtStart = Map.copyOf(components);
    librariesAtStart = Map.copyOf(libraries);
    locked = new TreeMap<>(CodePointOrder.INSTANCE);
    locked.putAll(components);
    this.libraries = new TreeMap<>(CodePointOrder.INSTANCE);
    this.libraries.putAll(libraries);
  }

  /// The fingerprint the lock to be writes for the component, when it names the component.
  Optional<Fingerprint> locked(String id) {
    return Optional.ofNullable(locked.get(id));
  }

  /// The fingerprint the lock to be writes for the library under an id, when it locks one.
  Optional<Fingerprint> library(String id) {
    return Optional.ofNullable(libraries.get(id));
  }

  /// The fingerprint the lock the run started from names for the component.
  Optional<Fingerprint> lockedAtStart(String id) {
    return Optional.ofNullable(componentsAtStart.get(id));
  }

  /// The fingerprint the lock the run started from names for the library under an id.
  Optional<Fingerprint> libraryAtStart(String id) {
    return Optional.ofNullable(librariesAtStart.get(id));
  }

  /// Each library of the lock the run started from that the lock to be names otherwise or not at
  /// all, in code point order of their ids.
  List<ComponentsAdded.LibraryChange> libraryChanges() {
    var before = new TreeMap<String, Fingerprint>(CodePointOrder.INSTANCE);
    before.putAll(librariesAtStart);
    return before.entrySet().stream()
        .filter(entry -> !entry.getValue().equals(libraries.get(entry.getKey())))
        .map(entry ->
            new ComponentsAdded.LibraryChange(
                entry.getKey(),
                entry.getValue().text(),
                library(entry.getKey()).map(Fingerprint::text)))
        .toList();
  }

  /// Whether the run has met the component.
  boolean met(String id) {
    return met.stream().anyMatch(component -> component.id().equals(id));
  }

  /// Locks the component with the jar and stores the jar.
  void add(String id, Fingerprint fingerprint, byte[] jar) {
    lock(id, fingerprint, jar);
    met.add(new ComponentsAdded.Met.Added(id, fingerprint.text()));
  }

  /// Locks the component with the jar in place of the one the lock names, and stores the jar.
  void replace(String id, ComponentsAdded.LockedJar from, Fingerprint fingerprint, byte[] jar) {
    lock(id, fingerprint, jar);
    var to = new ComponentsAdded.LockedJar(JarDeclaration.release(jar), fingerprint.text());
    met.add(new ComponentsAdded.Met.Replaced(id, from, to));
  }

  private void lock(String id, Fingerprint fingerprint, byte[] jar) {
    locked.put(id, fingerprint);
    jars.putIfAbsent(fingerprint, jar);
  }

  /// Meets the component as it is in the lock already, with its jar in the site.
  void keep(String id) {
    met.add(new ComponentsAdded.Met.Unchanged(id));
  }

  /// Takes the library a component met carries, to be locked under its id and stored where the site
  /// lacks it. For a component met as it is this leaves the lock as it was.
  void carry(String id, CarriedLibrary library) {
    libraries.put(id, library.fingerprint());
    carried.put(id, library);
  }

  /// Locks no library under the id, for a component whose new jar carries none.
  void drop(String id) {
    libraries.remove(id);
  }

  /// Whether the run adds any jar, so the lock changes.
  boolean changed() {
    return !jars.isEmpty();
  }

  /// The id of the component the run met first.
  String first() {
    return met.getFirst().id();
  }

  /// The components of the lock to be written, in code point order of their ids.
  SortedMap<String, Fingerprint> lock() {
    return locked;
  }

  /// The libraries of the lock to be written, in code point order of their ids.
  SortedMap<String, Fingerprint> libraries() {
    return libraries;
  }

  /// The components met, in the order they were met.
  List<ComponentsAdded.Met> met() {
    return met;
  }

  /// The labels to check against the selected jars, empty for a disk request.
  Map<String, ComponentVersion> releases() {
    return releases;
  }

  /// The bytes of each jar to store, by fingerprint, in the order they were added.
  Map<Fingerprint, byte[]> jars() {
    return jars;
  }

  /// The library of each component met that carries one, by the component's id, in the order the
  /// components were met.
  Map<String, CarriedLibrary> carried() {
    return carried;
  }
}
