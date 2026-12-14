package org.assemblyengine.gates;

import com.google.errorprone.CompilationTestHelper;
import org.junit.jupiter.api.Test;

/// Checks behavioral declarations and the record and external API exceptions.
class BooleanParameterTest {
  @Test
  void distinguishesDeclarations() {
    CompilationTestHelper.newInstance(BooleanParameterDeclaration.class, getClass())
        .addSourceLines(
            "Example.java",
            """
            interface Internal {
              // BUG: Diagnostic contains: boolean parameters
              void call(boolean value);
            }
            class Example implements Internal {
              // BUG: Diagnostic contains: boolean parameters
              Example(boolean value) {}
              // BUG: Diagnostic contains: boolean parameters
              void run(boolean value) {}
              // BUG: Diagnostic contains: boolean parameters
              @Override public void call(boolean value) {}
              boolean result() { boolean value = true; return value; }
            }
            record Data(boolean value, int count) {
              Data { }
              Data(boolean value) { this(value, 0); }
              // BUG: Diagnostic contains: boolean parameters
              void run(boolean value) {}
            }
            record Explicit(boolean value) {
              Explicit(boolean value) { this.value = value; }
            }
            record Grown(int count, boolean flag, String extra) {
              Grown(int count, boolean flag) { this(count, flag, ""); }
              // BUG: Diagnostic contains: boolean parameters
              Grown(boolean flag, int count) { this(count, flag, ""); }
              // BUG: Diagnostic contains: boolean parameters
              Grown(boolean flag) { this(0, flag); }
            }
            record Prologue(boolean flag, int extra) {
              // BUG: Diagnostic contains: boolean parameters
              Prologue(boolean flag) { java.util.Objects.requireNonNull(flag); this(flag, 0); }
            }
            abstract class External implements javax.swing.ListSelectionModel {
              @Override public void setValueIsAdjusting(boolean value) {}
            }
            """)
        .doTest();
  }

  @Test
  void onlyExemptsRecordConstructorsThatForwardTheirParametersInOrder() {
    CompilationTestHelper.newInstance(BooleanParameterDeclaration.class, getClass())
        .addSourceLines(
            "Forwarding.java",
            """
            record Behavioral(boolean enabled, int count) {
              // BUG: Diagnostic contains: boolean parameters
              Behavioral(boolean doubleCount) { this(false, doubleCount ? 2 : 1); }
            }
            record Reordered(int start, int end, boolean enabled, String extra) {
              // BUG: Diagnostic contains: boolean parameters
              Reordered(int start, int end, boolean enabled) { this(end, start, enabled, ""); }
            }
            record Forwarding(int count, boolean enabled, String extra) {
              Forwarding(int count, boolean originalEnabled) { this(count, (originalEnabled), ""); }
            }
            """)
        .doTest();
  }
}
