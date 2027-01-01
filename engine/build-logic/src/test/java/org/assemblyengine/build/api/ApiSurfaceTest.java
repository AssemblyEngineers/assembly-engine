package org.assemblyengine.build.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/// Compiles small modules and compares what they offer.
class ApiSurfaceTest {
  private static final String MODULE =
      "module sample { exports sample.open; exports sample.friends to sample.friend; }";

  @TempDir Path temp;

  @Test
  void theLinesNameWhatOtherModulesCanUse() throws IOException {
    List<String> surface =
        surface(
            """
            public interface Shape<T extends Comparable<T>> {
              String NAME = "a \\"b\\" \\u00e9";
              T size(java.util.List<? super T> parts) throws java.io.IOException;
              default int count(int... parts) { return 0; }
              static void reset() {}
            }
            """);

    assertEquals(
        List.of(
            "module sample: Java " + Runtime.version().feature(),
            "module sample: exports sample.open",
            "module sample: requires java.base",
            "sample.open.Shape: public abstract T size(java.util.List<? super T>)"
                + " throws java.io.IOException",
            "sample.open.Shape: public default int count(int...)",
            "sample.open.Shape: public interface<T extends java.lang.Comparable<T>>"
                + " extends java.lang.Object",
            "sample.open.Shape: public static final java.lang.String NAME = \"a \\\"b\\\" \\u00e9\"",
            "sample.open.Shape: public static void reset()"),
        surface);
  }

  @ParameterizedTest(name = "{0}")
  @CsvSource(
      delimiter = '|',
      textBlock =
          """
          method added         | public class A {}                          | public class A { public void b() {} }
          protected member     | public class A {}                          | public class A { protected int b; }
          constructor          | public class A {}                          | public class A { protected A() {} }
          return type argument | public class A { public java.util.List<String> b; } | public class A { public java.util.List<Long> b; }
          record component     | public record A(int b) {}                  | public record A(int b, int c) {}
          component name       | public record A(int b) {}                  | public record A(int c) {}
          enum constant        | public enum A { B }                        | public enum A { B, C }
          order of constants   | public enum A { B, C }                     | public enum A { C, B }
          sealed subtype       | public sealed interface A { record B() implements A {} } | public sealed interface A { record B() implements A {} record C() implements A {} }
          hidden subtype       | public sealed interface A {} record B() implements A {} | public sealed interface A {} record B() implements A {} record C() implements A {}
          body added           | public interface A { void b(); }           | public interface A { default void b() {} }
          body removed         | public interface A { default void b() {} } | public interface A { void b(); }
          constant             | public class A { public static final int B = 1; } | public class A { public static final int B = 2; }
          exception            | public class A { public void b() {} }      | public class A { public void b() throws Exception {} }
          final class          | public class A {}                          | public final class A {}
          superclass           | public class A {}                          | public class A extends Thread {}
          annotation           | public class A { public void b() {} }      | public class A { @Deprecated public void b() {} }
          annotation value     | @Deprecated public class A {}              | @Deprecated(since = "2") public class A {}
          annotation default   | public @interface A { int b() default 1; } | public @interface A { int b() default 2; }
          inherited member     | public class A extends B {} class B {}     | public class A extends B {} class B { public void c() {} }
          inherited type       | public class A extends B {} class B { public static class C {} } | public class A extends B {} class B { public static class C { public void d() {} } }
          hidden abstract      | public abstract class A {}                 | public abstract class A { abstract void b(); }
          hidden result        | public class A { public B b() { return null; } } class B {} | public class A { public B b() { return null; } } class B implements Runnable { public void run() {} }
          hidden argument      | public class A { public java.util.List<? extends B[]> b; } class B {} | public class A { public java.util.List<? extends B[]> b; } abstract class B implements Runnable {}
          hidden bound         | public class A { public <T extends B> void b(T c) {} } class B {} | public class A { public <T extends B> void b(T c) {} } abstract class B implements Runnable {}
          hidden exception     | public class A { public void b() throws B {} } class B extends Exception {} | public class A { public void b() throws B {} } class B extends RuntimeException {}
          hidden supertype     | public class A { public B b; } class B extends C {} class C {} | public class A { public B b; } class B extends C {} class C extends Thread {}
          open in hidden       | public class A { public B.C b; } class B { public static class C { public void d() {} } } | public class A { public B.C b; } class B { public static class C {} }
          open in private      | public class A { public B.C b() { return null; } private static class B { public static class C { public int d; } } } | public class A { public B.C b() { return null; } private static class B { public static class C {} } }
          open through open    | public class A { public B.C b; } class B { public static class C { public D.E c; } } class D { public interface E { void f(); } } | public class A { public B.C b; } class B { public static class C { public D.E c; } } class D { public interface E {} }
          """)
  void aChangeThatCallersCanSeeChangesTheLines(String name, String before, String after)
      throws IOException {
    assertFalse(surface(before).equals(surface(after)), name);
  }

  @ParameterizedTest(name = "{0}")
  @CsvSource(
      delimiter = '|',
      textBlock =
          """
          method body      | public class A { public int b() { return 1; } } | public class A { public int b() { return 2; } }
          private member   | public class A {}                         | public class A { private int b; private void c() {} }
          package member   | public class A {}                         | public class A { int b; void c() {} }
          hidden type      | public class A {}                         | public class A {} class B { public void c() {} }
          hidden result    | public class A { public B b() { return null; } } class B {} | public class A { public B b() { return null; } } class B { public void c() {} public static class D {} }
          hidden exception | public class A { public void b() throws B {} } class B extends Exception {} | public class A { public void b() throws B {} } class B extends Exception { public void c() {} }
          order of members | public class A { public int b; public int c; } | public class A { public int c; public int b; }
          parameter name   | public class A { public void b(int c) {} } | public class A { public void b(int d) {} }
          enum body        | public enum A { B; public int c() { return 1; } } | public enum A { B { @Override public int c() { return 2; } }; public int c() { return 1; } }
          written accessor | public record A(int b) {}                 | public record A(int b) { public int b() { return b; } }
          lambda           | public class A { public void b() {} }     | public class A { public void b() { Runnable c = () -> {}; c.run(); } }
          order of subtypes | public sealed interface A { record B() implements A {} record C() implements A {} } | public sealed interface A { record C() implements A {} record B() implements A {} }
          order of throws  | public class A { public void b() throws java.io.IOException, InterruptedException {} } | public class A { public void b() throws InterruptedException, java.io.IOException {} }
          final enum method | public enum A { B; public final int c() { return 1; } } | public enum A { B {}; public final int c() { return 1; } }
          enum method      | public enum A { B { @Override public int c() { return 1; } }; public abstract int c(); } | public enum A { B; public int c() { return 1; } }
          hidden enum method | public enum A { B }                     | public enum A { B { @Override int c() { return 1; } }; abstract int c(); }
          """)
  void aChangeThatCallersCannotSeeKeepsTheLines(String name, String before, String after)
      throws IOException {
    assertEquals(surface(before), surface(after), name);
  }

  @Test
  void whatTheModuleSaysAboutItselfCounts() throws IOException {
    String module =
        """
        @Deprecated module sample {
          exports sample.open;
          requires java.logging;
          requires transitive java.xml;
          requires static java.sql;
          requires static transitive java.desktop;
        }
        """;
    List<String> surface = surface(module, "@Deprecated package sample.open;", "public class A {}");

    assertEquals(
        List.of(
            "module sample has @java.lang.Deprecated",
            "module sample: Java " + Runtime.version().feature(),
            "module sample: exports sample.open",
            "module sample: requires java.base",
            "module sample: requires java.logging",
            "module sample: requires static transitive java.desktop",
            "module sample: requires transitive java.xml",
            "package sample.open has @java.lang.Deprecated"),
        surface.stream().filter(line -> !line.startsWith("sample.")).toList());
  }

  @Test
  void aCharacterStaysOnItsLine() throws IOException {
    List<String> surface =
        surface("public @interface A { char b() default '\\n'; char c() default '\\''; }");

    assertTrue(
        surface.contains("sample.open.A: public abstract char b() default '\\u000a'"),
        surface::toString);
    assertTrue(
        surface.contains("sample.open.A: public abstract char c() default '\\''"),
        surface::toString);
  }

  @Test
  void aPackageExportedToNamedModulesDoesNotCount() throws IOException {
    List<String> surface = surface("public class A {}");

    assertTrue(surface.stream().noneMatch(line -> line.contains("friends")), surface::toString);
  }

  @Test
  void classesWithoutAModuleAreRefused() {
    assertThrows(IOException.class, () -> ApiSurface.read(temp));
  }

  /// The surface of a module whose exported package has these types in one file.
  private List<String> surface(String types) throws IOException {
    return surface(MODULE, "package sample.open;", types);
  }

  private List<String> surface(String module, String described, String types) throws IOException {
    Path root = Files.createTempDirectory(temp, "module");
    var sources = new ArrayList<String>();
    sources.add(source(root, "module-info.java", module));
    sources.add(source(root, "sample/open/package-info.java", described));
    sources.add(source(root, "sample/friends/Friend.java", friend()));
    // The file is named for its public type, which every case declares first.
    String name = types.contains("interface Shape") ? "Shape" : "A";
    sources.add(source(root, "sample/open/" + name + ".java", "package sample.open;\n" + types));

    Path classes = root.resolve("classes");
    var arguments = new ArrayList<>(List.of("-d", classes.toString(), "-Xlint:none"));
    arguments.addAll(sources);
    int status =
        ToolProvider.getSystemJavaCompiler()
            .run(null, null, null, arguments.toArray(String[]::new));
    assertEquals(0, status, "the sample does not compile");
    return ApiSurface.read(classes);
  }

  private static String friend() {
    return "package sample.friends;\npublic class Friend { public void met() {} }";
  }

  private static String source(Path root, String name, String text) throws IOException {
    Path file = root.resolve("source").resolve(name);
    Files.createDirectories(file.getParent());
    return Files.writeString(file, text).toString();
  }
}
