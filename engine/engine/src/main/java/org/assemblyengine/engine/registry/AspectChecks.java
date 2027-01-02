package org.assemblyengine.engine.registry;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.FindingCells;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorResult.Aspects;
import org.assemblyengine.extension.api.Aspect;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.SettingsDeclaration;

/// Resolve claims against the owner's declarations only after all entries have registered.
final class AspectChecks {
  private static final Comparator<Aspect.Id> IDS =
      Comparator.comparing(Aspect.Id::component, CodePointOrder.INSTANCE)
          .thenComparing(id -> id.name().text(), CodePointOrder.INSTANCE);
  private static final Comparator<Problem> ORDER =
      Comparator.comparing(Problem::component, CodePointOrder.INSTANCE)
          .thenComparing(Problem::kind, CodePointOrder.INSTANCE)
          .thenComparing(Problem::id, IDS)
          .thenComparing(Problem::member, CodePointOrder.INSTANCE)
          .thenComparing(problem -> problem.cause().text(), CodePointOrder.INSTANCE);

  /// Keep the sort keys separate from the explanation, so even changes of wording preserve order.
  private record Problem(
      String component, String kind, Aspect.Id id, String member, Cause cause, String detail) {
    /// Place the finding at the jar that made the declaration or the claim.
    Finding finding(Jar.Held jar) {
      return new Finding.Named(
          Code.REGISTRATION,
          cause,
          new Place.WholeFile(jar.path()),
          kind.isEmpty() ? Aspects.label(id) : kind,
          FindingCells.NONE,
          detail);
    }
  }

  private final Map<Aspect.Id, List<Aspect>> definitions = new TreeMap<>(IDS);
  private final Map<String, Jar.Held> jars;
  private final TreeSet<Aspect.Id> invalid = new TreeSet<>(IDS);
  private final TreeSet<Problem> problems = new TreeSet<>(ORDER);

  private AspectChecks(Map<String, Jar.Held> jars) {
    this.jars = jars;
  }

  /// A failed definition is reported at its owner, never once per claimant.
  static List<Finding> check(
      Map<String, Jar.Held> jars,
      Map<String, List<Aspect>> declarations,
      List<Registration> kinds,
      Map<String, SettingsDeclaration> groups) {
    var checks = new AspectChecks(jars);
    declarations.forEach(checks::collect);
    checks.definitions.forEach(checks::definition);
    for (var kind : kinds) {
      if (!kind.aspects().isEmpty()) checks.claims(kind);
      checks.fields(kind.component(), kind.name(), "", kind.members());
    }
    groups.forEach(
        (component, group) -> checks.fields(component, group.group().text(), "", group.members()));
    return checks.problems.stream()
        .map(problem -> problem.finding(ComponentRegistry.known(jars, problem.component())))
        .toList();
  }

  /// A component cannot register a definition in another component's namespace.
  private void collect(String component, List<Aspect> declared) {
    for (var aspect : declared) {
      var id = aspect.id();
      if (!component.equals(id.component())) {
        problems.add(
            new Problem(
                component,
                "",
                id,
                "",
                Cause.ASPECT_OWNER,
                "Only "
                    + id.component()
                    + " can define this aspect, but "
                    + component
                    + " registered it."));
      } else {
        definitions.computeIfAbsent(id, ignored -> new ArrayList<>()).add(aspect);
      }
    }
  }

  /// A repeated definition has no authoritative set of needs to check.
  private void definition(Aspect.Id id, List<Aspect> declarations) {
    if (declarations.size() > 1) {
      invalid.add(id);
      problems.add(
          new Problem(
              id.component(),
              "",
              id,
              "",
              Cause.DUPLICATE_ASPECT,
              "The component defines this aspect more than once."));
      return;
    }
    var needs = declarations.getFirst().needs();
    if (needs.isEmpty()) {
      invalid.add(id);
      problems.add(
          new Problem(
              id.component(),
              "",
              id,
              "",
              Cause.EMPTY_ASPECT,
              "An aspect must name at least one member."));
    }
    var names = new TreeSet<String>(CodePointOrder.INSTANCE);
    for (var need : needs) {
      var name = need.member().text();
      if (!names.add(name)) {
        invalid.add(id);
        problems.add(
            new Problem(
                id.component(),
                "",
                id,
                name,
                Cause.DUPLICATE_ASPECT_MEMBER,
                "The aspect needs " + name + " more than once."));
      }
    }
  }

  /// Index only writable members. A feature or a nested field cannot satisfy a claim.
  private void claims(Registration kind) {
    var members = new LinkedHashMap<Name, Member.Type>();
    for (var member : kind.members()) {
      members.put(member.name(), member.type());
    }
    var seen = new TreeSet<Aspect.Id>(IDS);
    for (var id : kind.aspects()) {
      if (!seen.add(id)) {
        problems.add(
            new Problem(
                kind.component(),
                kind.name(),
                id,
                "",
                Cause.DUPLICATE_ASPECT_CLAIM,
                "The kind claims " + Aspects.label(id) + " more than once."));
      } else {
        claim(kind, id, members);
      }
    }
  }

  /// Every alternative needs a definition, including those on fields of a records member.
  private void fields(String component, String kind, String prefix, List<Member> members) {
    for (var member : members) {
      String path = prefix + member.name().text();
      for (var id : member.requiredAspects()) {
        defined(component, kind, path, id);
      }
      if (!member.fields().isEmpty()) fields(component, kind, path + ".", member.fields());
    }
  }

  /// A transitive export is visible to the class loader but is not a direct requirement.
  private boolean defined(String component, String kind, String field, Aspect.Id id) {
    var requires = ComponentRegistry.known(jars, component).descriptor().requires();
    String subject =
        field.isEmpty() ? "" : "The field " + field + " needs " + Aspects.label(id) + ". ";
    if (!component.equals(id.component()) && !requires.contains(id.component())) {
      String action =
          field.isEmpty() ? "To claim " + Aspects.label(id) + ", add " : subject + "Add ";
      problems.add(
          new Problem(
              component,
              kind,
              id,
              field,
              Cause.MISSING_ASPECT_REQUIREMENT,
              action + id.component() + " to requires in component.json."));
      return false;
    }
    if (!definitions.containsKey(id)) {
      problems.add(
          new Problem(component, kind, id, field, Cause.UNKNOWN_ASPECT, subject + unknown(id)));
      return false;
    }
    return !invalid.contains(id);
  }

  /// Compare the kind's declarations with each requirement of the checked definition.
  private void claim(Registration kind, Aspect.Id id, Map<Name, Member.Type> members) {
    if (!defined(kind.component(), kind.name(), "", id)) return;
    var definition = Objects.requireNonNull(definitions.get(id)).getFirst();
    for (var need : definition.needs()) {
      var actual = members.get(need.member());
      String name = need.member().text();
      if (actual == null) {
        problems.add(
            new Problem(
                kind.component(),
                kind.name(),
                id,
                name,
                Cause.MISSING_ASPECT_MEMBER,
                Aspects.label(id)
                    + " needs a member named "
                    + name
                    + " of type "
                    + need.type()
                    + "."));
      } else if (actual != need.type()) {
        problems.add(
            new Problem(
                kind.component(),
                kind.name(),
                id,
                name,
                Cause.ASPECT_MEMBER_TYPE,
                Aspects.label(id)
                    + " needs "
                    + name
                    + " of type "
                    + need.type()
                    + ", but the member has type "
                    + actual
                    + "."));
      }
    }
  }

  /// The version and available names come from this load, even when the jar lacks a release.
  private String unknown(Aspect.Id id) {
    var owner = ComponentRegistry.known(jars, id.component());
    String release =
        owner
            .compatibility()
            .release()
            .flatMap(ComponentVersion::parse)
            .map(ComponentVersion::toString)
            .orElse("(release unavailable)");
    var names =
        definitions.keySet().stream()
            .filter(other -> other.component().equals(id.component()))
            .map(Aspects::label)
            .toList();
    return id.component()
        + " "
        + release
        + " does not define "
        + Aspects.label(id)
        + ". It defines "
        + (names.isEmpty() ? "no aspects" : String.join(", ", names))
        + ".";
  }
}
