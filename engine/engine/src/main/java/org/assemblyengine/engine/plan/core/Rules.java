package org.assemblyengine.engine.plan.core;

import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.stream.IntStream;
import org.assemblyengine.engine.plan.element.ElementData;
import org.assemblyengine.engine.plan.element.GroupSettings;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.MemberPresentation;
import org.assemblyengine.extension.api.read.Read;
import org.assemblyengine.extension.api.rule.Rule;

/// The rules the components of a load registered for their element kinds, and the bytes of the data
/// files the site names, which an element hands a rule as it hands them to a lowerer. The cell
/// planner runs them once every element is planned.
///
/// @param registered the rules, in code point order of the component ids, then of the kind names,
///   then of the rule names
/// @param data the bytes of each data file the site's members name, by path relative to the site
/// @param settings the settings an element hands a rule, which it reads as its lowerer does
public record Rules(List<Registered> registered, ElementData data, GroupSettings settings) {
  /// No rule.
  public static final Rules NONE = new Rules(List.of(), Map.of());

  /// Rules of components that declared no group of settings.
  public Rules(List<Registered> registered, Map<String, byte[]> data) {
    this(registered, ElementData.raw(data), GroupSettings.NONE);
  }

  /// Copies the rule registrations.
  public Rules {
    registered = List.copyOf(registered);
  }

  /// The plan manifest's `rule_margin`: the largest margin among the conditions and the rules the
  /// components declared, empty when they declared neither.
  public OptionalInt margin(Conditions conditions) {
    return IntStream.concat(
            conditions.margin().stream(),
            registered.stream().filter(rule -> !rule.finished()).mapToInt(Registered::margin))
        .max();
  }

  /// A rule of the elements of an element kind of a component.
  ///
  /// @param component the id of the component that registered it
  /// @param kind the element kind's name
  /// @param name the rule's name among the rules of the kind
  /// @param margin the face steps of an ordinary rule or the upward distance of a finished rule
  /// @param rule what checks each element of the kind
  /// @param members the members the kind declares, which an element hands the rule
  /// @param reads the reads the kind declares, of which an element answers the digest reads
  /// @param presentation the kind's registered member and field presentation
  /// @param finished whether this is a finished-plan check
  public record Registered(
      String component,
      String kind,
      String name,
      int margin,
      Rule rule,
      List<Member> members,
      List<Read> reads,
      List<MemberPresentation.Declaration> presentation,
      boolean finished) {
    /// An ordinary rule with a face-step margin.
    public Registered(
        String component,
        String kind,
        String name,
        int margin,
        Rule rule,
        List<Member> members,
        List<Read> reads,
        List<MemberPresentation.Declaration> presentation) {
      this(component, kind, name, margin, rule, members, reads, presentation, false);
    }

    /// Copies the members and the reads.
    public Registered {
      members = List.copyOf(members);
      reads = List.copyOf(reads);
    }
  }
}
