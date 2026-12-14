package org.assemblyengine.sync.protocol;

/// What reading a body made of it: the wire model, or the refusal the protocol gives a body that is
/// not one.
///
/// A body that is not canonical JSON gets 400 `invalid_json`. A body that is canonical JSON but
/// breaks a rule of the wire format gets 400 `invalid_members`, with the first member that does not
/// match as its place. A refusal is a result, not an exception, because a body that breaks the
/// protocol is a problem in the input.
///
/// @param <T> the wire model the body should hold
public sealed interface Parsed<T> permits Parsed.Accepted, Parsed.Invalid {
  /// The body is a valid wire model.
  ///
  /// @param <T> the wire model
  /// @param value the model the body holds
  record Accepted<T>(T value) implements Parsed<T> {}

  /// The body is not a valid wire model.
  ///
  /// @param <T> the wire model the body should have held
  /// @param refusal the refusal the protocol answers it with
  record Invalid<T>(Refusal refusal) implements Parsed<T> {}
}
