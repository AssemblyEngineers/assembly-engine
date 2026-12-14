package org.assemblyengine.sync.protocol;

/// What a transaction is for: a plan transaction or a fidelity run. On the wire the `purpose`
/// member of a request and of a state holds `fidelity` for a fidelity run and is left out for a
/// plan transaction.
public enum Purpose {
  /// A transaction that applies a plan, which keeps out of the scratch box.
  PLAN,
  /// A fidelity run, which keeps inside the scratch box and is cleaned up by a restore request.
  FIDELITY;

  /// The member's value on the wire.
  private static final String FIDELITY_NAME = "fidelity";

  /// Adds the member to an object under construction, which only a fidelity run holds.
  void putInto(Out.Members members) {
    if (this == FIDELITY) {
      members.put("purpose", Out.string(FIDELITY_NAME));
    }
  }

  /// Reads the optional member of an object: a fidelity run when it is present, which it may only
  /// be with the value `fidelity`, and a plan transaction when it is not.
  static Purpose read(Node object) {
    if (!object.has("purpose")) {
      return PLAN;
    }
    String value = object.member("purpose").string();
    return object.build(() -> present(value));
  }

  /// The purpose a present member names, refusing any value but `fidelity` with a violation
  /// relative to the object that holds it.
  static Purpose present(String value) {
    if (!value.equals(FIDELITY_NAME)) {
      throw Violation.at("/purpose", "must be fidelity");
    }
    return FIDELITY;
  }
}
