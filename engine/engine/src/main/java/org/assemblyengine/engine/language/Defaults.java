package org.assemblyengine.engine.language;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.language.syntax.SourceText;
import org.assemblyengine.engine.language.syntax.Syntax.Member;

/// Finds in the site the element or file of each member a block leaves out whose kind declares one.
/// It runs once every file is bound, since a default element can be in any of them.
final class Defaults {
  private final Set<String> elements;
  private final Kinds kinds;
  private final Predicate<String> dataFile;
  private final List<Finding> findings;
  private final FieldNames names;
  private final Predicate<String> failedTarget;

  /// Takes what binding knows of the site once every file is bound.
  ///
  /// @param elements the names of the elements of the design files
  /// @param dataFile says whether a path relative to the site is a regular file of the site
  /// @param findings takes a finding for each default the site does not have
  /// @param names the resolved element kinds, including ambiguous names
  /// @param failedTarget says whether an instance failed to produce the named element
  Defaults(
      Set<String> elements,
      Kinds kinds,
      Predicate<String> dataFile,
      List<Finding> findings,
      FieldNames names,
      Predicate<String> failedTarget) {
    this.elements = elements;
    this.kinds = kinds;
    this.dataFile = dataFile;
    this.findings = findings;
    this.names = names;
    this.failedTarget = failedTarget;
  }

  /// The defaults of the extension elements, by element name and then by member.
  Map<String, Map<String, Site.Default>> of(List<BoundFile> files) {
    var defaults = new LinkedHashMap<String, Map<String, Site.Default>>();
    for (BoundFile file : files) {
      SourceText source = file.parsed().source();
      for (BoundFile.Classified block : file.blocks()) {
        if (block instanceof BoundFile.Classified.Extension extension) {
          defaults.put(extension.block().name().text(), of(source, extension));
        }
      }
    }
    return defaults;
  }

  /// The defaults one element uses. Members that share a missing default share its finding, since
  /// one change to the site gives all of them what they need.
  private Map<String, Site.Default> of(SourceText source, BoundFile.Classified.Extension block) {
    Set<String> written =
        Shapes.members(block.block().body()).stream()
            .map(Member::name)
            .map(name -> name.text())
            .collect(Collectors.toCollection(LinkedHashSet::new));
    Place place = Positions.at(source, block.block().name().offset());
    var found = new LinkedHashMap<String, Site.Default>();
    var missing = new LinkedHashSet<Finding>();
    kinds
        .members(block.component(), block.kind())
        .orElseThrow()
        .forEach((member, declared) -> {
          if (written.contains(member) || declared.byDefault().isEmpty()) return;
          String named = declared.byDefault().orElseThrow();
          if (declared.type() == Kinds.Type.ELEMENT && failedTarget.test(named)) return;
          switch (find(declared.type(), named, place)) {
            case Outcome.Done<Site.MemberValue>(var value) -> {
              found.put(member, new Site.Default(named, value));
              if (!names.ambiguous(block.block().name().text())) {
                names
                    .refusal(declared.rule(), named)
                    .ifPresent(cause ->
                        findings.add(Finding.Named.defaultReference(place, named, member)));
              }
            }
            case Outcome.Refused<Site.MemberValue>(var refusals) ->
                missing.add(finding(refusals.getFirst().cause(), place, named));
          }
        });
    findings.addAll(missing);
    return found;
  }

  /// The element or file a default names, or why the site does not have it. A file is found as one
  /// a design names, so the two are refused for the same causes.
  private Outcome<Site.MemberValue> find(Kinds.Type type, String named, Place place) {
    if (type == Kinds.Type.ELEMENT) {
      return elements.contains(named)
          ? new Outcome.Done<>(new Site.MemberValue.ElementValue(named))
          : new Outcome.Refused<>(List.of(finding(Cause.UNKNOWN_ELEMENT, place, named)));
    }
    return MemberChecks.libraryFile(named, place, kinds, dataFile);
  }

  private static Finding finding(Cause cause, Place place, String named) {
    return new Finding.Named(Code.MEMBER_DEFAULT, cause, place, named);
  }
}
