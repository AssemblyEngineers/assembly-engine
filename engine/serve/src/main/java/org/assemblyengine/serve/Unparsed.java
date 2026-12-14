package org.assemblyengine.serve;

/// A client's body that is not JSON, which makes the compile process wait for fresh text.
///
/// @param size the length of the body
record Unparsed(long size) implements Entry {
  @Override
  public Outbound outbound() {
    return new Outbound.Control(Controls.unreadable());
  }
}
