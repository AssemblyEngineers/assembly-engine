package org.assemblyengine.engine.command;

import java.util.regex.Pattern;

/// The local name recorded by server configuration and receipts.
public final class ServerName {
  /// The shared syntax for a name, independent of where it is recorded.
  public static final Pattern FORM = Pattern.compile("[a-z][a-z0-9_-]{0,63}");

  private ServerName() {}
}
