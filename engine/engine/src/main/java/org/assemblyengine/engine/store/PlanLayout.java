package org.assemblyengine.engine.store;

/// Where a site keeps its plans, as far as prune needs to know: the directory that holds one
/// directory for each plan, and the name of the file in a plan's directory that names its snapshot.
/// The store does not depend on the package that writes plans, so its caller says.
///
/// @param directory the plans' directory, relative to the site
/// @param manifest the name of the file in a plan's directory that names the plan's snapshot
public record PlanLayout(String directory, String manifest) {
  /// The path of the snapshot-naming file of the plan with the id, relative to the site.
  public String manifestPath(String planId) {
    return directory + "/" + planId + "/" + manifest;
  }
}
