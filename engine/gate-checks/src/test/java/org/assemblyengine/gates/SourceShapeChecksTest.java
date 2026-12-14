package org.assemblyengine.gates;

import com.google.errorprone.CompilationTestHelper;
import org.junit.jupiter.api.Test;

/// Proves the catch, switch, comment and documentation checks fire and stay quiet on good code.
class SourceShapeChecksTest {
  @Test
  void broadCatchIsRefused() {
    CompilationTestHelper.newInstance(BroadCatch.class, getClass())
        .addSourceLines(
            "Broad.java",
            """
            class Broad {
              void run() throws java.io.IOException {
                try {
                  work();
                  // BUG: Diagnostic contains: Exception, RuntimeException or Throwable
                } catch (Exception e) {
                  throw new IllegalStateException(e);
                }
                try {
                  work();
                  // BUG: Diagnostic contains: Exception, RuntimeException or Throwable
                } catch (RuntimeException e) {
                  throw e;
                }
                try {
                  work();
                  // BUG: Diagnostic contains: Exception, RuntimeException or Throwable
                } catch (Throwable t) {
                  throw new IllegalStateException(t);
                }
                try {
                  work();
                  // BUG: Diagnostic contains: Exception, RuntimeException or Throwable
                } catch (java.io.IOException | RuntimeException e) {
                  throw new IllegalStateException(e);
                }
                try {
                  work();
                } catch (java.io.IOException e) {
                  throw new IllegalStateException(e);
                }
              }

              void work() throws java.io.IOException {}
            }
            """)
        .doTest();
  }

  @Test
  void swallowedExceptionIsRefused() {
    CompilationTestHelper.newInstance(SwallowedException.class, getClass())
        .addSourceLines(
            "Swallow.java",
            """
            class Swallow {
              Object run() {
                try {
                  work();
                  // BUG: Diagnostic contains: must not discard
                } catch (java.io.IOException e) {
                }
                try {
                  work();
                  // BUG: Diagnostic contains: must not discard
                } catch (java.io.IOException e) {
                  return null;
                }
                try {
                  work();
                } catch (java.io.IOException e) {
                  throw new IllegalStateException("work failed", e);
                }
                return "";
              }

              void work() throws java.io.IOException {}
            }
            """)
        .doTest();
  }

  @Test
  void defaultOnAnExceptionPathIsRefused() {
    CompilationTestHelper.newInstance(OrElseOnExceptionPath.class, getClass())
        .addSourceLines(
            "OrElse.java",
            """
            import java.util.Map;
            import java.util.Optional;

            class OrElse {
              String run(Optional<String> value, Map<String, String> map) {
                try {
                  work();
                } catch (java.io.IOException e) {
                  // BUG: Diagnostic contains: default value on an exception path
                  return value.orElse("fallback");
                }
                try {
                  work();
                } catch (java.io.IOException e) {
                  // BUG: Diagnostic contains: default value on an exception path
                  return map.getOrDefault("k", "fallback");
                }
                return value.orElse("fine outside a catch");
              }

              void work() throws java.io.IOException {}
            }
            """)
        .doTest();
  }

  @Test
  void defaultOnAClosedSwitchIsRefused() {
    CompilationTestHelper.newInstance(DefaultOnClosedSwitch.class, getClass())
        .addSourceLines(
            "Closed.java",
            """
            class Closed {
              enum Color { RED, GREEN }

              sealed interface Shape permits Circle, Square {}

              record Circle() implements Shape {}

              record Square() implements Shape {}

              int enumSwitch(Color color) {
                return switch (color) {
                  case RED -> 1;
                  // BUG: Diagnostic contains: no default
                  default -> 2;
                };
              }

              int sealedSwitch(Shape shape) {
                return switch (shape) {
                  case Circle c -> 1;
                  // BUG: Diagnostic contains: no default
                  default -> 2;
                };
              }

              int statementSwitch(Color color) {
                switch (color) {
                  case RED:
                    return 1;
                  // BUG: Diagnostic contains: no default
                  default:
                    return 2;
                }
              }

              int exhaustive(Shape shape) {
                return switch (shape) {
                  case Circle c -> 1;
                  case Square s -> 2;
                };
              }

              int openSwitch(int number) {
                return switch (number) {
                  case 1 -> 1;
                  default -> 2;
                };
              }
            }
            """)
        .doTest();
  }

  @Test
  void blockDocCommentsAreRefused() {
    CompilationTestHelper.newInstance(BlockDocComment.class, getClass())
        .addSourceLines(
            "Block.java",
            """
            // BUG: Diagnostic contains: markdown
            /** A block comment. */
            class Block {
              /// A markdown comment.
              void fine() {}

              /* A plain block comment is allowed. */
              void plain() {
                String s = "/** inside a string is not a comment */";
              }

              void inside() {
                // BUG: Diagnostic contains: markdown
                /** Even inside a method. */
                int x = 1;
              }
            }
            """)
        .doTest();
  }

  @Test
  void missingTypeDocumentationIsRefused() {
    CompilationTestHelper.newInstance(MissingTypeDoc.class, getClass())
        .setArgs("-Xdoclint:all,-missing")
        .addSourceLines(
            "Docs.java",
            """
            /// Documented.
            public class Docs {
              // BUG: Diagnostic contains: Every type needs a doc comment
              class Undocumented {}

              /// Documented.
              class Documented {}

              // BUG: Diagnostic contains: Every type needs a doc comment
              record Point(int x, int y) {}

              // BUG: Diagnostic contains: Every type needs a doc comment
              enum Mode { A }
            }
            """)
        .doTest();
  }

  @Test
  void missingMethodDocumentationIsRefused() {
    CompilationTestHelper.newInstance(MissingMethodDoc.class, getClass())
        .setArgs("-Xdoclint:all,-missing")
        .addSourceLines(
            "Docs.java",
            """
            /// Documented.
            public class Docs {
              // BUG: Diagnostic contains: needs a doc comment
              public void exposed() {}

              /// Documented.
              public void exposedAndDescribed() {}

              void shortAndPrivate() {}

              // BUG: Diagnostic contains: needs a doc comment
              void longMethod() {
                int a = 1;
                int b = 2;
                int c = 3;
                int d = 4;
              }

              @Override
              public String toString() {
                return "";
              }
            }
            """)
        .doTest();
  }
}
