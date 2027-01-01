package org.assemblyengine.engine.registry;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.FindingCells;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.schema.Tree;

/// Release evidence belongs to the outer jar, including its authoring and Studio parts.
record Compatibility(
    Map<String, ComponentVersion> minima,
    Optional<ComponentVersion> floor,
    Optional<String> release) {
  static final Compatibility LEGACY =
      new Compatibility(Map.of(), Optional.empty(), Optional.empty());

  /// A minimum is meaningful only for an edge the component itself declares.
  static Compatibility read(Tree root, List<String> requires, Jar.Archive archive) {
    var minima = new TreeMap<String, ComponentVersion>(CodePointOrder.INSTANCE);
    root.optional("minimumVersions")
        .ifPresent(member -> {
          for (var entry : member.entries().entrySet()) {
            if (!requires.contains(entry.getKey())) {
              throw entry.getValue().mismatch("must name a direct requirement");
            }
            minima.put(entry.getKey(), version(entry.getValue()));
          }
        });
    return new Compatibility(
        minima, root.optional("compatibleSince").map(Compatibility::version), archive.release());
  }

  private static ComponentVersion version(Tree value) {
    return ComponentVersion.parse(value.string())
        .orElseThrow(() -> value.mismatch("must be a release in MAJOR.MINOR.PATCH form"));
  }

  /// A signed index cannot override a release declared in the verified jar.
  static void publication(
      SortedMap<String, Jar.Held> held,
      Map<String, ComponentVersion> labels,
      List<Finding> findings) {
    for (var entry : held.entrySet()) {
      var label = labels.get(entry.getKey());
      if (label == null) continue;
      var actual = entry.getValue().compatibility().release().flatMap(ComponentVersion::parse);
      if (actual.isPresent() && !actual.get().equals(label)) {
        findings.add(
            new Finding.Named(
                Code.LOCK_COMPONENT,
                Cause.UNVERIFIABLE_RELEASE,
                new Place.WholeFile(entry.getValue().path()),
                entry.getKey(),
                FindingCells.NONE,
                "Publication error for "
                    + entry.getKey()
                    + ". The index lists "
                    + label
                    + " but the jar gives Implementation-Version "
                    + actual.get()
                    + ". Ask the publisher to correct the index or the jar."));
      }
    }
  }

  /// Check each available edge once. A broken or absent archive already has its own finding.
  static void check(SortedMap<String, Jar.Held> held, List<Finding> findings) {
    var problems = new ArrayList<Problem>();
    var releases = new TreeMap<String, ComponentVersion>(CodePointOrder.INSTANCE);
    var evidence = new TreeMap<String, Problem>(CodePointOrder.INSTANCE);
    held.forEach((id, jar) -> {
      Compatibility declaration = jar.compatibility();
      declaration.verify(id, jar.path(), evidence).ifPresent(value -> releases.put(id, value));
      if (declaration.floor().isPresent() && evidence.containsKey(id))
        problems.add(evidence.get(id));
    });
    held.forEach((consumer, jar) -> {
      var providers = new TreeSet<String>(CodePointOrder.INSTANCE);
      providers.addAll(jar.descriptor().requires());
      for (String provider : providers) {
        ComponentVersion actual = releases.get(provider);
        if (actual != null) {
          var declared = ComponentRegistry.known(held, provider).compatibility();
          edge(consumer, provider, jar, actual, declared).ifPresent(problems::add);
        } else if (evidence.containsKey(provider)) {
          var problem = evidence.get(provider);
          var minimum = jar.compatibility().minima().get(provider);
          if (minimum != null
              || ComponentRegistry.known(held, provider).compatibility().floor().isPresent()) {
            String need = minimum == null ? provider : provider + " " + minimum + " or later";
            problems.add(
                new Problem(
                    consumer,
                    provider,
                    problem.path(),
                    problem.cause(),
                    consumer + " requires " + need + ". " + problem.reason()));
          }
        }
      }
    });
    for (Problem problem : problems) findings.add(problem.finding(problems));
  }

  /// A provider's own floor must be possible even when it has no consumers.
  private Optional<ComponentVersion> verify(String id, String path, Map<String, Problem> problems) {
    var actual = release.flatMap(ComponentVersion::parse);
    if (actual.isEmpty()) {
      String evidence =
          release
              .map(value -> "has invalid Implementation-Version " + quoted(value))
              .orElse("gives no version");
      problems.put(
          id,
          new Problem(
              id,
              id,
              path,
              Cause.UNVERIFIABLE_RELEASE,
              "The locked jar for "
                  + id
                  + " "
                  + evidence
                  + ". Get a build of "
                  + id
                  + " with a valid Implementation-Version."));
      return Optional.empty();
    }
    if (floor.isPresent() && floor.get().compareTo(actual.get()) > 0) {
      problems.put(
          id,
          new Problem(
              id,
              id,
              path,
              Cause.INVALID_PROVIDER_FLOOR,
              id
                  + " declares compatibleSince "
                  + floor.get()
                  + " above its release "
                  + actual.get()
                  + ". Get a corrected build of "
                  + id
                  + "."));
      return Optional.empty();
    }
    return actual;
  }

  private static String quoted(String value) {
    return new String(CanonicalJson.write(new JsonString(value)), StandardCharsets.UTF_8);
  }

  /// The installed release must meet the minimum, and that minimum must meet the floor.
  private static Optional<Problem> edge(
      String consumer,
      String provider,
      Jar.Held jar,
      ComponentVersion actual,
      Compatibility declaredProvider) {
    var floor = declaredProvider.floor();
    var minimum = Optional.ofNullable(jar.compatibility().minima().get(provider));
    String locked = "the world locks " + provider + " " + actual;
    if (minimum.isPresent() && actual.compareTo(minimum.get()) < 0) {
      return Optional.of(
          new Problem(
              consumer,
              provider,
              jar.path(),
              Cause.PROVIDER_TOO_OLD,
              consumer
                  + " requires "
                  + provider
                  + " "
                  + minimum.get()
                  + " or later, but "
                  + locked
                  + ". Update "
                  + provider
                  + "."));
    }
    if (floor.isPresent() && (minimum.isEmpty() || minimum.get().compareTo(floor.get()) < 0)) {
      String declared =
          minimum.map(value -> "declares a minimum of " + value).orElse("declares no minimum");
      return Optional.of(
          new Problem(
              consumer,
              provider,
              jar.path(),
              Cause.CONSUMER_TOO_OLD,
              consumer
                  + " "
                  + declared
                  + " for "
                  + provider
                  + ", but "
                  + locked
                  + ", which works only with components made for "
                  + floor.get()
                  + " or later. Update "
                  + consumer
                  + "."));
    }
    return Optional.empty();
  }

  /// A shared provider can force several consumers to move in one operation.
  private record Problem(
      String consumer, String provider, String path, Cause cause, String reason) {
    /// Include all consumers that share a failing provider, in a single command.
    Finding finding(List<Problem> problems) {
      var ids = new TreeSet<String>(CodePointOrder.INSTANCE);
      ids.add(consumer);
      ids.add(provider);
      int previous;
      do {
        previous = ids.size();
        for (Problem other : problems) {
          if (ids.contains(other.consumer) || ids.contains(other.provider)) {
            ids.add(other.consumer);
            ids.add(other.provider);
          }
        }
      } while (ids.size() != previous);
      return new Finding.Named(
          Code.LOCK_COMPONENT,
          cause,
          new Place.WholeFile(path),
          consumer,
          FindingCells.NONE,
          reason + " " + commands(ids),
          Finding.Propagation.NONE,
          provider);
    }
  }

  /// Both commands replace the entire affected set together.
  static String commands(TreeSet<String> ids) {
    String index = "ae component add " + String.join(" ", ids) + " --distribution <file> --replace";
    String disk =
        "ae component add --file <" + String.join(".jar> --file <", ids) + ".jar> --replace";
    return "For compatible releases, run " + index + " or " + disk + ".";
  }
}
