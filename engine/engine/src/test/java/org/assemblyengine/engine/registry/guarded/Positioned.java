package org.assemblyengine.engine.registry.guarded;

import java.util.List;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.rule.PositionedRule;
import org.assemblyengine.extension.api.rule.WorldView;

/// The rule of `Entry` that names cells, a second class of the same jar. It answers as the rule of
/// `Entry` does, with one problem for the element and one for the view, and throws when the
/// element's integer `mode` is 1.
public final class Positioned implements PositionedRule {
  @Override
  public List<Problem> problems(Element element, WorldView view) {
    Entry.throwIfAsked(element, "positioned rule");
    return List.of(
        new Problem(Entry.seen(element), List.of()), new Problem(Entry.seen(view), List.of()));
  }
}
