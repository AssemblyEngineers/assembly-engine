package org.assemblyengine.extension.api;

import java.util.Objects;
import org.assemblyengine.extension.api.report.ReportContributor;

/// A report contributor as a component declares it with [Registry#report], for the elements of an
/// element kind it registered: the plan calls it after composition for each of them that has a cell
/// in the plan, and writes what it returns into the plan as `reports/<last id
/// segment>.<name>.json`. A contributor is code, so it runs only when a plan is made, and apply,
/// check, rollback and render read its file as data.
///
/// @param kind the name of an element kind the component registered with [Registry#elementKind]
///   before it declares the contributor
/// @param name the contributor's name among all the contributors of the component, which names its
///   file
/// @param contributor what reports on each element of the kind
public record ReportDeclaration(Name kind, Name name, ReportContributor contributor) {
  /// Checks the parts.
  ///
  /// @throws NullPointerException when the kind, the name or the contributor is null
  public ReportDeclaration {
    Objects.requireNonNull(kind, "a report contributor needs an element kind");
    Objects.requireNonNull(name, "a report contributor needs a name");
    Objects.requireNonNull(contributor, "a report contributor needs its code");
  }
}
