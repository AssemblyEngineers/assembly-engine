package org.assemblyengine.build;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Exercises the comment citation gate through the repository plugin.
class CommentCitationGateTest {
  @TempDir Path temp;

  @Test
  void rejectsCitationsInLineAndBlockComments() {
    var build = new NestedBuild(temp);
    build.module("sample", "");

    for (String citation : new String[] {"R-PLAN-9", "section 5.2", "examples/sample.md"}) {
      for (String comment : new String[] {"// " + citation, "/* " + citation + " */"}) {
        build.writeInEngine("sample/src/main/java/Sample.java", comment);
        assertTrue(build.fails("commentCitationCheck").getOutput().contains("comment cites"));
      }
    }
  }

  @Test
  void ignoresLiteralsAndRequiresSources() {
    var build = new NestedBuild(temp);
    assertTrue(build.fails("commentCitationCheck").getOutput().contains("no Java source files"));

    build.module("sample", "");

    build.writeInEngine(
        "sample/src/main/java/Sample.java",
        "class Sample { String value = \"// R-PLAN-9\"; String block = \"\"\"\n/* section 5.2 */\n\"\"\"; char quote = '\\\''; }\n");
    build.succeeds("commentCitationCheck");
  }

  @Test
  void permitsAnInputPathButRejectsAnotherCitationInTheSameComment() {
    var build = new NestedBuild(temp);
    build.module("sample", "");
    String path = "sample/src/main/java/Sample.java";
    build.writeInEngine(path, "// The check reads examples/sample.md.\nclass Sample {}\n");

    build.succeeds("commentCitationCheck");

    build.writeInEngine(
        path, "// The check reads examples/sample.md. See examples/code.md.\nclass Sample {}\n");
    assertTrue(build.fails("commentCitationCheck").getOutput().contains("comment cites"));
  }

  @Test
  void limitsInputPathExceptionToItsContiguousCommentSentence() {
    var build = new NestedBuild(temp);
    build.module("sample", "");
    String path = "sample/src/main/java/Sample.java";
    build.writeInEngine(
        path, "// The checker reads input\nclass Sample {}\n// See examples/sample.md\n");
    assertTrue(build.fails("commentCitationCheck").getOutput().contains("comment cites"));

    build.writeInEngine(path, "// The checker reads\n// examples/sample.md.\nclass Sample {}\n");
    build.succeeds("commentCitationCheck");
  }

  @Test
  void rejectsReadPhraseInSeparateBlockComment() {
    var build = new NestedBuild(temp);
    build.module("sample", "");
    build.writeInEngine(
        "sample/src/main/java/Sample.java",
        "/* // The checker reads input */ // See examples/sample.md\n");
    assertTrue(build.fails("commentCitationCheck").getOutput().contains("comment cites"));
  }

  @Test
  void keepsCommentTokensSeparateFromOtherSource() {
    var build = new NestedBuild(temp);
    build.module("sample", "");
    String path = "sample/src/main/java/Sample.java";

    for (String source :
        new String[] {
          "/* // The checker reads input */ // See examples/sample.md\n",
          "/* The checker reads input */ /* See examples/sample.md */\n",
          "// The checker reads input\n\n// See examples/sample.md\n",
          "// The checker reads input\nString value = \"//\";\n// See examples/sample.md\n",
          "String value = \"reads /* input */\"; // See examples/sample.md\n",
          "String value = \"\"\"\nreads // input\n\"\"\"; // See examples/sample.md\n",
          "/* reads // input */ /* See examples/sample.md */\n"
        }) {
      build.writeInEngine(path, source);
      assertTrue(build.fails("commentCitationCheck").getOutput().contains("comment cites"), source);
    }

    build.writeInEngine(
        path,
        "/* The checker reads\n * examples/sample.md. */\n// The checker reads\n// examples/other.md\n");
    build.succeeds("commentCitationCheck");
  }
}
