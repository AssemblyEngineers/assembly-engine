package org.assemblyengine.build.fixtures;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CanonicalOfferPathsTest {
  @TempDir Path site;

  @Test
  void parentSegmentsNormalizeThePathAndRemainVisibleAcrossMoves() {
    var paths = new CanonicalOffer.Paths(site);
    String base = site.toUri().getRawPath();
    assertEquals("a", paths.decode("FILE://LOCALHOST" + base + "./%61"));
    assertFalse(paths.finish(identity()).traversal());

    assertEquals("a", paths.decode("file:" + base + "sub/%2E%2e/a"));
    assertEquals("b", paths.decode("file:" + base + "b"));
    assertTrue(paths.finish(identity()).traversal());
  }

  @Test
  void pathAndUriRejectionsHappenBeforeAnOfferCanBind() {
    var paths = new CanonicalOffer.Paths(site);
    String base = site.toUri().getRawPath();
    for (String uri :
        List.of(
            "https:" + base + "a",
            "file://other" + base + "a",
            "file:relative",
            "file:" + base + "a?b",
            "file:" + base + "a#b",
            "file:" + base + "a/",
            "file:" + base + "a%2Fb",
            "file:" + base + "%00",
            "file:" + base + "%FF",
            "file:" + base + "../outside")) {
      assertThrows(IllegalArgumentException.class, () -> paths.decode(uri), uri);
    }
  }

  private static CanonicalOffer.Identity identity() {
    String job = "0".repeat(64);
    String digest = "sha256:" + job;
    var move = new CanonicalOffer.Move(".ae/jobs/" + job + "/solution", "data/solved/a.b", digest);
    var solved = new CanonicalOffer.Solved("a", 1L, digest, null, move);
    return new CanonicalOffer.Identity(job, solved, Optional.empty());
  }
}
