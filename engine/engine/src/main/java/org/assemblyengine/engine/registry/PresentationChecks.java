package org.assemblyengine.engine.registry;

import java.math.BigInteger;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.language.Formatter;
import org.assemblyengine.engine.language.LibraryPath;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.MemberPresentation;
import org.assemblyengine.extension.api.MemberPresentation.ChoiceValue;
import org.assemblyengine.extension.api.MemberPresentation.Condition;
import org.assemblyengine.extension.api.MemberPresentation.DataFileValue;
import org.assemblyengine.extension.api.MemberPresentation.Declaration;
import org.assemblyengine.extension.api.MemberPresentation.ElementValue;
import org.assemblyengine.extension.api.MemberPresentation.Group;
import org.assemblyengine.extension.api.MemberPresentation.IntegerValue;
import org.assemblyengine.extension.api.MemberPresentation.NumberValue;
import org.assemblyengine.extension.api.MemberPresentation.Scalar;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;

/// Checks that presentation facts describe the declarations they are attached to.
public final class PresentationChecks {
  private static final int LABEL_LIMIT = 80;
  private static final int DESCRIPTION_LIMIT = 240;
  private static final int UNIT_LIMIT = 24;

  private final Function<Member, List<String>> words;

  PresentationChecks(Function<Member, List<String>> words) {
    this.words = words;
  }

  /// A refused presentation with the member, field or group name to report.
  public record Refusal(Cause cause, String subject) {}

  /// Gives the first kind presentation refusal using the component's accepted settings.
  public static Optional<Refusal> kind(
      List<Member> members, MemberPresentation.Kind facts, List<Member> settings) {
    return new PresentationChecks(Member::choices).of(members, facts, Scope.KIND, settings);
  }

  /// Checks only the presentation facts available to a settings declaration.
  static Optional<Refusal> settings(List<Member> members, MemberPresentation.Kind facts) {
    return new PresentationChecks(Member::choices).of(members, facts, Scope.SETTINGS, List.of());
  }

  Optional<Refusal> registeredKind(
      List<Member> members, MemberPresentation.Kind facts, List<Member> settings) {
    return of(members, facts, Scope.KIND, settings);
  }

  Optional<Refusal> registeredSettings(List<Member> members, MemberPresentation.Kind facts) {
    return of(members, facts, Scope.SETTINGS, List.of());
  }

  /// Where a declaration sits relative to its owner.
  private enum Scope {
    KIND,
    FIELD,
    SETTINGS
  }

  /// Validates display groups before checking the declarations.
  private Optional<Refusal> of(
      List<Member> members, MemberPresentation.Kind facts, Scope scope, List<Member> settings) {
    if (facts.groups().isEmpty() && facts.members().isEmpty()) return Optional.empty();
    var ids = new LinkedHashSet<Name>();
    for (Group group : facts.groups()) {
      if (!ids.add(group.id()) || invalidText(group.label(), LABEL_LIMIT)) {
        return invalid(group.id().text());
      }
    }
    return declarations(facts.members(), members, ids, "", scope, settings);
  }

  /// Resolves presentations against the corresponding declarations, including record fields.
  private Optional<Refusal> declarations(
      List<Declaration> declarations,
      List<Member> members,
      Set<Name> groups,
      String prefix,
      Scope scope,
      List<Member> settings) {
    var seen = new LinkedHashSet<Name>();
    for (Declaration declaration : declarations) {
      Member member = declaration.member();
      String subject = prefix + member.name().text();
      if (!seen.add(member.name())
          || !members.contains(member)
          || members.stream().filter(member::equals).noneMatch(
              declared -> declared.choiceSocket().equals(member.choiceSocket()))
          || (scope != Scope.KIND && !declaration.fields().isEmpty())) return invalid(subject);
      Optional<Cause> cause = check(member, declaration.facts(), members, groups, scope, settings);
      if (cause.isPresent()) return Optional.of(new Refusal(cause.orElseThrow(), subject));
      if (declaration.fields().isEmpty()) continue;
      Optional<Refusal> nested =
          declarations(
              declaration.fields(), member.fields(), groups, subject + ".", Scope.FIELD, settings);
      if (nested.isPresent()) return nested;
    }
    return Optional.empty();
  }

  private static Optional<Refusal> invalid(String subject) {
    return Optional.of(new Refusal(Cause.INVALID_MEMBER_PRESENTATION, subject));
  }

  /// Resolves each fact against the member's type, words and enclosing groups.
  private Optional<Cause> check(
      Member member,
      MemberPresentation facts,
      List<Member> siblings,
      Set<Name> groups,
      Scope scope,
      List<Member> settings) {
    // Default shape has its own cause. The other facts share a cause on this declaration.
    if (facts.defaultValue().filter(value -> !validDefault(member, value, scope)).isPresent()) {
      return Optional.of(Cause.INVALID_MEMBER_DEFAULT);
    }
    if (invalidText(facts)
        || invalidDisplayShape(member.type(), facts, scope)
        || invalidInheritance(member, facts, scope, settings)
        || facts.group().filter(id -> !groups.contains(id)).isPresent()
        || invalidBounds(member.type(), facts)
        || !validChoices(member, facts.choices())
        || invalidKindControls(member, facts, siblings, scope)) {
      return Optional.of(Cause.INVALID_MEMBER_PRESENTATION);
    }
    return Optional.empty();
  }

  /// Integers in a list take units and bounds per entry, but cannot be coordinate axes.
  private static boolean invalidDisplayShape(
      Member.Type type, MemberPresentation facts, Scope scope) {
    boolean measured = numeric(type) || type == Member.Type.INTEGERS;
    return (facts.unit().isPresent() && !measured)
        || (facts.coordinate().isPresent() && (!numeric(type) || scope == Scope.SETTINGS))
        || (facts.singular().isPresent() && (!list(type) || scope == Scope.SETTINGS));
  }

  /// A setting can supply a fallback only where the member could otherwise have a default.
  private static boolean invalidInheritance(
      Member member, MemberPresentation facts, Scope scope, List<Member> settings) {
    return facts.inherits().isPresent()
        && (scope == Scope.SETTINGS
            || facts.defaultValue().isPresent()
            || member.presence() != Member.Presence.OPTIONAL
            || !(numeric(member.type()) || member.type() == Member.Type.CHOICE)
            || !validInheritance(member, facts.inherits().orElseThrow(), settings));
  }

  /// Only compare endpoints after both have been checked against the same member type.
  private static boolean invalidBounds(Member.Type type, MemberPresentation facts) {
    return facts.minimum().filter(value -> !matchesNumber(type, value)).isPresent()
        || facts.maximum().filter(value -> !matchesNumber(type, value)).isPresent()
        || inverted(facts);
  }

  /// Footprints and conditions describe editing a kind, where condition targets share a scope.
  private boolean invalidKindControls(
      Member member, MemberPresentation facts, List<Member> siblings, Scope scope) {
    return (facts.footprint() && !validFootprint(member.type(), scope))
        || (facts.appliesWhen().isPresent()
            && (scope == Scope.SETTINGS
                || !validCondition(member, facts.appliesWhen().orElseThrow(), siblings)))
        || (facts.closedWhen().isPresent()
            && (scope == Scope.SETTINGS
                || member.type() != Member.Type.POSITIONS
                || !validCondition(member, facts.closedWhen().orElseThrow(), siblings)));
  }

  private static boolean validFootprint(Member.Type type, Scope scope) {
    return (type == Member.Type.BOX && scope != Scope.SETTINGS)
        || (type == Member.Type.POSITIONS && scope == Scope.KIND);
  }

  private static boolean numeric(Member.Type type) {
    return type == Member.Type.INTEGER || type == Member.Type.NUMBER;
  }

  /// Resolves a condition in the target's declaration scope and checks its words.
  private boolean validCondition(Member target, Condition condition, List<Member> siblings) {
    List<String> words = condition.words();
    if (target.name().equals(condition.member()) || words.isEmpty()) return false;
    for (Member controller : siblings) {
      if (!controller.name().equals(condition.member())) continue;
      if (controller.type() != Member.Type.CHOICE) return false;
      List<String> choices = this.words.apply(controller);
      if (words.size() > choices.size()) return false;
      if (words.size() == 1) return choices.contains(words.getFirst());

      var seen = new LinkedHashSet<String>();
      for (String word : words) {
        if (!choices.contains(word) || !seen.add(word)) return false;
      }
      return true;
    }
    return false;
  }

  /// The named setting must match the member's type and not introduce choice words.
  private static boolean validInheritance(Member member, Name target, List<Member> settings) {
    for (Member setting : settings) {
      if (setting.name().equals(target)) {
        return setting.type() == member.type()
            && member.choiceSocket().equals(setting.choiceSocket())
            && member.choices().containsAll(setting.choices());
      }
    }
    return false;
  }

  /// Whether a member of the type holds a list, whose entries a `singular` names.
  private static boolean list(Member.Type type) {
    return type == Member.Type.ELEMENTS
        || type == Member.Type.POSITIONS
        || type == Member.Type.RECORDS
        || type == Member.Type.INTEGERS;
  }

  /// Accepts a default only for an optional member of the same type. An element or a data file is a
  /// default only for a member of a kind, since a record field and a setting name nothing that a
  /// site could follow.
  private boolean validDefault(Member member, Scalar value, Scope scope) {
    if (member.presence() != Member.Presence.OPTIONAL) return false;
    return switch (value) {
      case IntegerValue _ -> member.type() == Member.Type.INTEGER;
      case NumberValue _ -> member.type() == Member.Type.NUMBER;
      case ChoiceValue(String word) ->
          member.type() == Member.Type.CHOICE && words.apply(member).contains(word);
      case ElementValue _ -> scope == Scope.KIND && member.type() == Member.Type.ELEMENT;
      case DataFileValue(String file) ->
          scope == Scope.KIND
              && member.type() == Member.Type.DATA_FILE
              && validDefaultFile(member.dataFileKind(), file);
    };
  }

  /// A default file is one of a library, since a path alone would mean another file for each owner
  /// of a design file. A solved file is found by element name, so it has no default.
  private static boolean validDefaultFile(Member.DataFileKind kind, String file) {
    return kind != Member.DataFileKind.SOLVED
        && LibraryPath.read(file).filter(named -> !named.reserved()).isPresent()
        && (kind != Member.DataFileKind.KIT || Formatter.isKit(file));
  }

  /// Distinguishes numeric bounds from choice defaults and from the other numeric type. An integer
  /// bounds each entry of a list of integers.
  private static boolean matchesNumber(Member.Type type, Scalar value) {
    return switch (value) {
      case IntegerValue _ -> type == Member.Type.INTEGER || type == Member.Type.INTEGERS;
      case NumberValue _ -> type == Member.Type.NUMBER;
      case ChoiceValue _, ElementValue _, DataFileValue _ -> false;
    };
  }

  /// Compares exact limits without overflow.
  private static boolean inverted(MemberPresentation facts) {
    if (facts.minimum().isEmpty() || facts.maximum().isEmpty()) return false;
    return switch (facts.minimum().orElseThrow()) {
      case IntegerValue(long low) -> low > ((IntegerValue) facts.maximum().orElseThrow()).value();
      case NumberValue(Rational low) ->
          greater(low, ((NumberValue) facts.maximum().orElseThrow()).value());
      case ChoiceValue _, ElementValue _, DataFileValue _ ->
          throw new IllegalStateException("only a number can be a numeric limit");
    };
  }

  /// Orders two reduced rationals without overflowing their long components.
  private static boolean greater(Rational left, Rational right) {
    var low =
        BigInteger.valueOf(left.numerator()).multiply(BigInteger.valueOf(right.denominator()));
    var high =
        BigInteger.valueOf(right.numerator()).multiply(BigInteger.valueOf(left.denominator()));
    return low.compareTo(high) > 0;
  }

  /// Refuses unadorned choice facts, repeated facts and words the member did not declare.
  private boolean validChoices(Member member, List<MemberPresentation.Choice> choices) {
    if (choices.isEmpty()) return true;
    if (member.type() != Member.Type.CHOICE) return false;
    var seen = new LinkedHashSet<String>();
    for (var choice : choices) {
      if (!seen.add(choice.word())
          || !words.apply(member).contains(choice.word())
          || (choice.label().isEmpty() && choice.description().isEmpty())
          || choice.label().filter(text -> invalidText(text, LABEL_LIMIT)).isPresent()
          || choice
              .description()
              .filter(text -> invalidText(text, DESCRIPTION_LIMIT))
              .isPresent()) {
        return false;
      }
    }
    return true;
  }

  /// Requires the optional prose to fit the limits of its field.
  private static boolean invalidText(MemberPresentation facts) {
    return facts.label().filter(text -> invalidText(text, LABEL_LIMIT)).isPresent()
        || facts.singular().filter(text -> invalidText(text, LABEL_LIMIT)).isPresent()
        || facts.description().filter(text -> invalidText(text, DESCRIPTION_LIMIT)).isPresent()
        || facts.unit().filter(text -> invalidText(text, UNIT_LIMIT)).isPresent();
  }

  /// Requires a bounded, nonblank line of Unicode scalar values without edge spaces.
  private static boolean invalidText(String text, int limit) {
    return text.isBlank()
        || text.codePointCount(0, text.length()) > limit
        || text.codePoints().anyMatch(PresentationChecks::isNotDisplayText)
        || startsOrEndsWithSpaceSeparator(text);
  }

  /// Refuses text that begins or ends with a space separator.
  private static boolean startsOrEndsWithSpaceSeparator(String text) {
    int first = text.codePointAt(0);
    int last = text.codePointBefore(text.length());
    return Character.getType(first) == Character.SPACE_SEPARATOR
        || Character.getType(last) == Character.SPACE_SEPARATOR;
  }

  /// Rejects controls, non-scalars and Unicode line or paragraph separators.
  private static boolean isNotDisplayText(int point) {
    int type = Character.getType(point);
    return type == Character.CONTROL
        || type == Character.SURROGATE
        || type == Character.LINE_SEPARATOR
        || type == Character.PARAGRAPH_SEPARATOR;
  }
}
