package org.assemblyengine.engine.registry;

import org.assemblyengine.engine.solve.Guarded;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.lowering.PartLowerer;
import org.assemblyengine.extension.api.report.ReportContributor;
import org.assemblyengine.extension.api.rule.Rule;

/// Puts a test's lowerer, rule or report contributor behind the proxy that stands between the
/// engine and a loaded component's, so that a test reads the elements and records a component
/// receives and not the engine's own objects.
public final class TestGuards {
  private TestGuards() {}

  /// The lowerer as a loaded component's is registered: behind a guarded proxy.
  ///
  /// @param lowerer what a test's component would lower with
  /// @return the proxy, whose calls reach the lowerer with the engine's objects proxied
  public static Lowerer lowerer(Lowerer lowerer) {
    return Guarded.over(Lowerer.class, lowerer, "lowerer");
  }

  /// The part lowerer as a loaded component's is registered: behind a guarded proxy.
  ///
  /// @param lowerer what a test's component would lower the elements of a part kind with
  /// @return the proxy, whose calls reach the part lowerer with the engine's objects proxied
  public static PartLowerer partLowerer(PartLowerer lowerer) {
    return Guarded.over(PartLowerer.class, lowerer, "part lowerer");
  }

  /// The rule as a loaded component's is registered: behind a guarded proxy.
  ///
  /// @param rule what a test's component would check its elements with
  /// @return the proxy, whose calls reach the rule with the engine's objects proxied
  public static Rule rule(Rule rule) {
    return Guarded.over(Rule.class, rule, "rule");
  }

  /// The report contributor as a loaded component's is registered: behind a guarded proxy.
  ///
  /// @param contributor what a test's component would report on its elements with
  /// @return the proxy, whose calls reach the contributor with the engine's objects proxied
  public static ReportContributor contributor(ReportContributor contributor) {
    return Guarded.over(ReportContributor.class, contributor, "contributor");
  }
}
