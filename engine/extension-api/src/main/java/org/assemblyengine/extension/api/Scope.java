package org.assemblyengine.extension.api;

/// Whether a role is scoped: whether the claim an element makes on a cell under the role is a
/// scoped claim, which a cell holds at most one of at a time.
public enum Scope {
  /// The role is not scoped: a claim under it is an ordinary claim on the cell.
  UNSCOPED,
  /// The role is scoped: a claim under it replaces only the records of its own role at the cell and
  /// keeps those of the cell's other roles.
  SCOPED
}
