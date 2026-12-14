package org.assemblyengine.extension.api;

import java.util.Objects;
import org.assemblyengine.extension.api.rule.Rule;

/// A rule as a component declares it with [Registry#rule], for the elements of an element kind it
/// registered: the plan runs it after composition for each of them that sets at least one cell. A
/// rule is code, so unlike a condition it runs only when a plan is made, and a check never runs it.
///
/// @param kind the name of an element kind the component registered with [Registry#elementKind]
///   before it declares the rule
/// @param name the rule's name among the rules of that kind
/// @param margin how many face steps from the cells an element sets the rule may read, 1 to 16
/// @param rule what checks each element of the kind
public record RuleDeclaration(Name kind, Name name, int margin, Rule rule) {
  private static final int MIN_MARGIN = 1;
  private static final int MAX_MARGIN = 16;

  /// Checks the parts.
  ///
  /// @throws NullPointerException when the kind, the name or the rule is null
  /// @throws IllegalArgumentException when the margin is below 1 or above 16
  public RuleDeclaration {
    Objects.requireNonNull(kind, "a rule needs an element kind");
    Objects.requireNonNull(name, "a rule needs a name");
    Objects.requireNonNull(rule, "a rule needs its code");
    if (margin < MIN_MARGIN || margin > MAX_MARGIN) {
      throw new IllegalArgumentException("a rule's margin is 1 to 16, not " + margin);
    }
  }
}
