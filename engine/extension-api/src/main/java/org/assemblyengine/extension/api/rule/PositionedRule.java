package org.assemblyengine.extension.api.rule;

import java.util.List;
import java.util.Objects;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.space.Position;

/// A [Rule] whose problems can name cells. The plan calls [#problems] in place of [Rule#check], at
/// the same times and with the same arguments, and shows each problem's cells with its finding. It
/// is a separate interface because a new abstract method on [Rule] would break every rule built
/// against it, and the lambdas that a rule may be.
public interface PositionedRule extends Rule {
  /// One problem a rule found.
  ///
  /// @param text the problem as [Rule#check] would return it, at most 200 code points with no line
  ///   break
  /// @param positions the cells the problem is about, which the plan lists in ascending order of y,
  ///   then z, then x, without a repeat and at most 16, and which the rule's margin does not bound
  record Problem(String text, List<Position> positions) {
    /// Checks the parts and keeps the positions in the order given.
    ///
    /// @throws NullPointerException when the text, the positions or a position is null
    public Problem {
      Objects.requireNonNull(text, "a problem needs its text");
      positions = List.copyOf(positions);
    }
  }

  /// Checks an element.
  ///
  /// @param element the element, which gives its members as a lowerer reads them
  /// @param view the world the plan leaves, within the declared margin or, for a finished rule,
  ///   within the declared height straight above the cells the element sets, including those cells
  /// @return one problem for each it finds, or an empty list when the element passes
  List<Problem> problems(Element element, WorldView view);

  /// The text of each problem, in order.
  @Override
  default List<String> check(Element element, WorldView view) {
    return problems(element, view).stream().map(Problem::text).toList();
  }
}
