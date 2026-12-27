package org.assemblyengine.extension.api;

import java.util.Objects;
import org.assemblyengine.extension.api.rule.Rule;

/// A check on the world the plan leaves, registered with [Registry#finishedRule]. A problem blocks
/// the plan but lets a solver supply what would remove it.
///
/// @param kind the name of a kind the component already registered
/// @param name the rule's name among all rules of that kind
/// @param height how far above the cells the element sets the rule may read, 1 to 64
/// @param rule the check, with a view limited to those cells and the columns above them
public record FinishedRuleDeclaration(Name kind, Name name, int height, Rule rule) {
  /// Checks the parts.
  ///
  /// @throws NullPointerException when the kind, name or rule is null
  /// @throws IllegalArgumentException when the height is outside 1 to 64
  public FinishedRuleDeclaration {
    Objects.requireNonNull(kind, "a finished rule needs an element kind");
    Objects.requireNonNull(name, "a finished rule needs a name");
    Objects.requireNonNull(rule, "a finished rule needs its code");
    if (height < 1 || height > 64) {
      throw new IllegalArgumentException("a finished rule's height is 1 to 64, not " + height);
    }
  }
}
