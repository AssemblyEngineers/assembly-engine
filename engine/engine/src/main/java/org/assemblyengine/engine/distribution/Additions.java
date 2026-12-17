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

/// What a run has decided so far: the lock it will write, the jars it will store, and each
/// component it has met, in the order it met them.
final class Additions {
  private final SortedMap<String, Fingerprint> locked;
  private final List<ComponentsAdded.Met> met = new ArrayList<>();
  private final Map<Fingerprint, byte[]> jars = new LinkedHashMap<>();

  /// Starts from the components the lock already names.
  Additions(Map<String, Fingerprint> lock) {
    locked = new TreeMap<>(CodePointOrder.INSTANCE);
    locked.putAll(lock);
  }

  /// The fingerprint the lock to be writes for the component, when it names the component.
  Optional<Fingerprint> locked(String id) {
    return Optional.ofNullable(locked.get(id));
  }

  /// Whether the run has met the component.
  boolean met(String id) {
    return met.stream().anyMatch(component -> component.id().equals(id));
  }

  /// Locks the component with the jar and stores the jar.
  void add(String id, Fingerprint fingerprint, byte[] jar) {
    locked.put(id, fingerprint);
    jars.putIfAbsent(fingerprint, jar);
    met.add(new ComponentsAdded.Met.Added(id, fingerprint.text()));
  }

  /// Meets the component as it is in the lock already, with its jar in the site.
  void keep(String id) {
    met.add(new ComponentsAdded.Met.Unchanged(id));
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

  /// The components met, in the order they were met.
  List<ComponentsAdded.Met> met() {
    return met;
  }

  /// The bytes of each jar to store, by fingerprint, in the order they were added.
  Map<Fingerprint, byte[]> jars() {
    return jars;
  }
}
