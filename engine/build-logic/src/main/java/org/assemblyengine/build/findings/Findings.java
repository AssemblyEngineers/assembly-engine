package org.assemblyengine.build.findings;

import java.util.List;
import org.gradle.api.GradleException;

/// Turns a list of findings into a task result: silence when empty, a failed build otherwise.
public final class Findings {
  private Findings() {}

  /// Fails the build with every finding listed when there is at least one.
  public static void failIfAny(String check, List<Finding> findings) {
    if (findings.isEmpty()) {
      return;
    }

    var message =
        new StringBuilder(check).append(" found ").append(findings.size()).append(" problem(s):");

    for (Finding finding : findings) {
      message.append(System.lineSeparator()).append("  ").append(finding);
    }

    throw new GradleException(message.toString());
  }
}
