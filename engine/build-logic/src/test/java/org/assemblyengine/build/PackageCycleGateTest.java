package org.assemblyengine.build;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Exercises package edges through the repository gate.
class PackageCycleGateTest {
  @TempDir Path temp;

  @Test
  void rejectsCyclesAndRecordsOnlyPassingInputs() {
    var build = new NestedBuild(temp);
    assertTrue(build.fails("packageCycleCheck").getOutput().contains("no Java source files"));

    String a = "engine/src/main/java/a/A.java";
    String b = "engine/src/main/java/b/B.java";
    build.writeInEngine(a, "package a; import b.B; class A {}\n");

    build.writeInEngine(b, "package b; class B {}\n");
    build.succeeds("packageCycleCheck");
    assertEquals(
        TaskOutcome.UP_TO_DATE,
        build.succeeds("packageCycleCheck").task(":packageCycleCheck").getOutcome());

    build.writeInEngine(b, "package b; import static a.A.*; class B {}\n");
    String output = build.fails("packageCycleCheck").getOutput();
    assertTrue(output.contains("a -> b") && output.contains("b -> a"));
    assertTrue(output.contains("a.A.*") && output.contains("b.B"));
    assertFalse(Files.exists(temp.resolve("engine/build/gates/packageCycleCheck.passed")));

    build.writeInEngine(b, "package b; class B {}\n");
    assertEquals(
        TaskOutcome.SUCCESS,
        build.succeeds("packageCycleCheck").task(":packageCycleCheck").getOutcome());
  }

  @Test
  void followsWildcardAndQualifiedNamesButIgnoresCommentsAndInference() {
    var build = new NestedBuild(temp);
    build.writeInEngine("engine/src/main/java/a/A.java", "package a; import b.*; class A {}\n");
    build.writeInEngine("engine/src/main/java/b/B.java", "package b; class B { c.C value; }\n");
    build.writeInEngine(
        "engine/src/main/java/c/C.java",
        "package c; class C { /* a.A */ void f() { var x = factory().call(); } }\n");
    build.writeInEngine(
        "other/src/main/java/c/Other.java", "package c; import a.A; class Other {}\n");

    build.succeeds("packageCycleCheck");

    build.writeInEngine(
        "engine/src/main/java/c/C.java",
        "package c; import external.Unknown; class C { a.A value; }\n");
    String output = build.fails("packageCycleCheck").getOutput();
    assertTrue(output.contains("a -> b") && output.contains("b -> c") && output.contains("c -> a"));
    assertTrue(output.contains("b.*") && output.contains("c.C") && output.contains("a.A"));
  }

  @Test
  void followsQualifiedTypesInPackageAnnotations() {
    var build = new NestedBuild(temp);
    build.writeInEngine(
        "engine/src/main/java/a/A.java",
        "package a; import b.B; public @interface A { B value(); }\n");
    build.writeInEngine("engine/src/main/java/b/B.java", "package b; class B {}\n");
    build.writeInEngine("engine/src/main/java/b/package-info.java", "@a.A package b;\n");

    String output = build.fails("packageCycleCheck").getOutput();
    assertTrue(output.contains("a -> b") && output.contains("b -> a"));
    assertTrue(output.contains("package-info.java: a.A"));

    build.writeInEngine("engine/src/main/java/a/A.java", "package a; public @interface A {}\n");
    build.succeeds("packageCycleCheck");
  }
}
