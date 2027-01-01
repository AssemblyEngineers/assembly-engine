package org.assemblyengine.engine.plan.directory;

import org.assemblyengine.engine.layout.WorldView;

/// Names shared by a published plan's reader and writer.
public final class PlanPaths {
  public static final String PLANS = ".ae/plans";
  public static final String SHARED_PENDING = ".ae-world/.protection-shares-pending";

  public static final String MANIFEST = "manifest.json";
  public static final String CLAIMS = "claims.json";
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

  /// The durable decision marker of a world plan publication.
  public static String pending(WorldView layout) {
    return layout.store().getFileName() + "/.publish-pending";
  }

  /// The namespace of plans published in this world.
  public static String plans(WorldView layout) {
    return layout.store().getFileName() + "/plans";
  }

  /// Imported plans are immutable and can never be submitted as new work.
  public static String legacy(WorldView layout) {
    return layout.store().getFileName() + "/history/legacy/plans";
  }

  /// The directory in which a new plan is published.
  public static String directory(WorldView layout, String planId) {
    return plans(layout) + "/" + planId;
  }

  /// Coverage belongs only to a new plan, outside its hashed directory.
  public static String coverage(WorldView layout, String planId) {
    return directory(layout, planId) + ".coverage.json";
  }

  /// Imported plans are recognized by their declared IDs, never by a failed read of a new plan.
  public static boolean imported(WorldView layout, String planId) {
    return layout.historyPrefix().map(history -> history.plans().containsKey(planId)).orElse(false);
  }

  /// The one namespace permitted to supply the named plan.
  public static String source(WorldView layout, String planId) {
    return imported(layout, planId) ? legacy(layout) + "/" + planId : directory(layout, planId);
  }
}
