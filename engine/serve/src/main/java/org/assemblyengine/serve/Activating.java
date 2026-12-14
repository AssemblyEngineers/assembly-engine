package org.assemblyengine.serve;

/// Starts compilation after the replacement process has replayed its carried inputs.
record Activating() implements Entry {
  @Override
  public long size() {
    return 0;
  }

  @Override
  public Outbound outbound() {
    return new Outbound.Control(Controls.activate());
  }
}
