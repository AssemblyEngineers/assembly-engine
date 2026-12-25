package org.assemblyengine.engine.plan.directory;

/// Names shared by a published plan's reader and writer.
public final class PlanPaths {
  public static final String PLANS = ".ae/plans";
  public static final String MANIFEST = "manifest.json";
  public static final String REGISTRY = "registry.json";
  public static final String ORDER = "order.json";
  public static final String VIEWS = "views.json";
  public static final String DOWNGRADES = "downgrades.json";
  public static final String FLOATING = "floating.json";
  public static final String VIEW_ENTRIES = "views";
  public static final String DOWNGRADE_ENTRIES = "downgrades";
  public static final String FLOATING_ENTRIES = "components";

  private PlanPaths() {}

  /// The path of the directory of the plan with the id, relative to the site.
  public static String directory(String planId) {
    return PLANS + "/" + planId;
  }
}
