package org.assemblyengine.engine.apply;

/// Canonical protection data shared by publication and ownership-index scenarios.
final class ApplyProtections {
  // The name of the `site` block of the sites these scenarios plan.
  static final String SITE = "hall";

  private ApplyProtections() {}

  // A protections file of the boxes, in the order given, for the site `SITE`.
  static String protections(String... boxes) {
    return "{\"protections\":[" + String.join(",", boxes) + "],\"site\":\"" + SITE + "\"}";
  }

  // The body of the request that publishes a site's protection list: the boxes in the order given,
  // the name of the site's `site` block as the site, and the version.
  static String published(long version, String... boxes) {
    return "{\"protections\":["
        + String.join(",", boxes)
        + "],\"site\":\""
        + SITE
        + "\",\"version\":"
        + version
        + "}";
  }

  // A box in the overworld, as canonical JSON.
  static String box(String min, String max) {
    return "{\"dimension\":\"minecraft:overworld\",\"max\":" + max + ",\"min\":" + min + "}";
  }
}
