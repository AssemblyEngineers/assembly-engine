package org.assemblyengine.cli;

import java.nio.charset.StandardCharsets;

/// The version of the tool, which its build writes into the jar from the `releaseVersion` property
/// of the Gradle build. It names a release and decides nothing: a component is held to the level of
/// the extension API, and a server to the version of the sync protocol.
final class ToolVersion {
  private static final String RESOURCE = "version.txt";

  private ToolVersion() {}

  /// The version as three whole numbers joined by dots.
  static String current() {
    return new String(Catalog.carried(RESOURCE), StandardCharsets.UTF_8).strip();
  }
}
