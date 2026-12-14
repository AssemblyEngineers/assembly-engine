package org.assemblyengine.engine.apply;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.io.IOException;
import java.util.List;

/// Render evidence and inspection notes for an apply plan.
record ApplyReview(ApplyFiles files) {
  // The path of a render of the plan, relative to the site.
  static String render(String planId, String name) {
    return ".ae/plans/" + planId + "/renders/" + name;
  }

  // Writes a render's bytes and notes it by `maintainer`.
  void noted(String planId, String bytes) throws IOException {
    files.write(render(planId, "iso.change.png"), bytes);

    var outcome =
        new InspectionNote(files.site())
            .note(planId, "maintainer", List.of(render(planId, "iso.change.png")));

    assertInstanceOf(org.assemblyengine.engine.core.Outcome.Done.class, outcome);
  }

  static String record(String planId) {
    return ".ae/reviews/" + planId + ".json";
  }
}
