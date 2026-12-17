package org.assemblyengine.engine.plan.element;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.SortedMap;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CodePointOrder;

/// The elements whose lowerer, rule or report contributor read a required setting that the site
/// wrote no block for, each with the first such setting read, and the exceptions those reads threw.
///
/// A read records its refusal when it is made, before it throws, so nothing the component does with
/// the exception afterward changes it. The first refusal of an element stands whichever context
/// made it, and the plan calls the lowerers, then the rules, then the report contributors.
public final class SettingRefusals {
  // By the element's name; the value is the setting and its group as a finding names them.
  private final SortedMap<String, String> first = new TreeMap<>(CodePointOrder.INSTANCE);

  // The exceptions that reads threw since the current call began. A throwable is equal only to
  // itself, so an exception of the component's own is never taken for one a read threw.
  private final List<Throwable> thrown = new ArrayList<>();

  /// Notes that a read of the element refused it, keeping an earlier refusal of the element.
  ///
  /// @param element the element's name
  /// @param named the setting and its group, written `<setting> in settings <group>`
  /// @param threw the exception the read throws
  void refuse(String element, String named, IllegalStateException threw) {
    first.putIfAbsent(element, named);
    thrown.add(threw);
  }

  /// Starts a call of a rule or a report contributor, which forgets the exceptions of earlier
  /// calls.
  public void begin() {
    thrown.clear();
  }

  /// Whether a read since the call began threw this very exception.
  ///
  /// @param exception the exception that left the call
  public boolean threw(Throwable exception) {
    // A throwable is equal only to itself.
    return thrown.contains(exception);
  }

  /// The setting and its group that the first refused read of the element named.
  ///
  /// @param element the element's name
  public Optional<String> of(String element) {
    return Optional.ofNullable(first.get(element));
  }

  /// Every refused element and the setting and group its first refused read named, by the element's
  /// name in code point order.
  public SortedMap<String, String> all() {
    return Collections.unmodifiableSortedMap(first);
  }
}
