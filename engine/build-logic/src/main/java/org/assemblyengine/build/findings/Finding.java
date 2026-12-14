package org.assemblyengine.build.findings;

/// A problem a check found, reported as `path:line: message`.
public record Finding(String path, int line, String message) {
  @Override
  public String toString() {
    return path + ":" + line + ": " + message;
  }
}
