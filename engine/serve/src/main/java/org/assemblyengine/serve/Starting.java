package org.assemblyengine.serve;

/// The start of a compile process's session, which the process takes before any message.
record Starting(Delivery.Begin begin) implements Entry {
  @Override
  public long size() {
    return 0;
  }

  @Override
  public Outbound outbound() {
    return new Outbound.Control(Controls.begin(begin));
  }
}
