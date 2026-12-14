package org.assemblyengine.gates;

import com.google.errorprone.CompilationTestHelper;
import org.junit.jupiter.api.Test;

/// Checks positions of resolved Optional types.
class OptionalPositionTest {
  @Test
  void checksPositions() {
    CompilationTestHelper.newInstance(OptionalPosition.class, getClass())
        .addSourceLines(
            "Positions.java",
            """
            import java.util.List;
            import java.util.Map;
            import java.util.Optional;

            class Positions {
              // BUG: Diagnostic contains: Optional is not allowed
              Optional<String> field;
              // BUG: Diagnostic contains: Optional is not allowed
              void parameter(java.util.Optional<String> value) {}
              Optional<String> allowed() {
                Optional<String> local = Optional.empty();
                java.util.function.Function<Optional<String>, String> f = value -> value.orElse("");
                return local;
              }
              // BUG: Diagnostic contains: Optional is not allowed
              List<Optional<String>> badReturn() { return List.of(); }
              // BUG: Diagnostic contains: Optional is not allowed
              Map<String, List<Optional<String>>> nested;
              // BUG: Diagnostic contains: Optional is not allowed
              List<? extends Optional<String>> wildcard;
              // BUG: Diagnostic contains: Optional is not allowed
              Optional<List<Optional<String>>> nestedReturn() { return Optional.empty(); }
            }

            record Value(Optional<String> value) {
              Value(Optional<String> value) { this.value = value; }
              // BUG: Diagnostic contains: Optional is not allowed
              static Optional<String> field = Optional.empty();
              // BUG: Diagnostic contains: Optional is not allowed
              Value(Optional<String> value, int extra) { this(value); }
              // BUG: Diagnostic contains: Optional is not allowed
              void method(Optional<String> other) {}
            }

            // BUG: Diagnostic contains: Optional is not allowed
            record Bad(List<Optional<String>> values) {}
            """)
        .doTest();
  }

  @Test
  void allowsTheEarlierConstructorOfARecordThatGainedAComponent() {
    CompilationTestHelper.newInstance(OptionalPosition.class, getClass())
        .addSourceLines(
            "Shorter.java",
            """
            import java.util.Optional;

            record Grown(String name, Optional<String> note, Optional<String> extra) {
              Grown(String name, Optional<String> note) { this(name, note, Optional.empty()); }
              Grown(String name) { this(name, Optional.empty()); }
            }

            record Shifted(String name, Optional<Integer> extra, Optional<String> note) {
              // BUG: Diagnostic contains: Optional is not allowed
              Shifted(String name, Optional<String> note) { this(name, Optional.empty(), note); }
            }

            record Reordered(int count, Optional<String> note, int extra) {
              // BUG: Diagnostic contains: Optional is not allowed
              Reordered(Optional<String> note, int count) { this(count, note, 0); }
              // BUG: Diagnostic contains: Optional is not allowed
              Reordered(Optional<String> note) { this(note, 1); }
            }

            record Chained(Optional<String> note, int count, int extra) {
              Chained(Optional<String> note, int count) { this(note, count, 0); }
              // BUG: Diagnostic contains: Optional is not allowed
              Chained(Optional<String> note) { this(note, 1); }
            }

            record Longer(Optional<String> note) {
              // BUG: Diagnostic contains: Optional is not allowed
              Longer(Optional<String> note, int extra) { this(note); }
            }

            record Prologue(Optional<String> note, int extra) {
              // BUG: Diagnostic contains: Optional is not allowed
              Prologue(Optional<String> note) { java.util.Objects.requireNonNull(note); this(note, 0); }
            }
            """)
        .doTest();
  }

  @Test
  void checksInheritedElementTypes() {
    CompilationTestHelper.newInstance(OptionalPosition.class, getClass())
        .addSourceLines(
            "Specializations.java",
            """
            import java.util.*;

            class OptionalList extends ArrayList<Optional<String>> {}
            class OptionalMap extends HashMap<String, List<? extends Optional<String>>> {}
            class GenericList<T> extends ArrayList<T> {}
            class GenericMap<T> extends HashMap<T, String> {}
            class StringList extends GenericList<String> {}
            class StringMap extends GenericMap<String> {}
            class Recursive<T extends Recursive<T>> {}

            class Specializations {
              // BUG: Diagnostic contains: Optional is not allowed
              OptionalList list;
              // BUG: Diagnostic contains: Optional is not allowed
              OptionalMap map;
              // BUG: Diagnostic contains: Optional is not allowed
              GenericList<Optional<String>> genericList;
              // BUG: Diagnostic contains: Optional is not allowed
              GenericMap<Optional<String>> genericMap;
              // BUG: Diagnostic contains: Optional is not allowed
              void parameter(OptionalList list) {}
              // BUG: Diagnostic contains: Optional is not allowed
              OptionalMap result() { return null; }
              // BUG: Diagnostic contains: Optional is not allowed
              List<? extends OptionalList> nested;
              StringList goodList;
              StringMap goodMap;
              GenericList<String> goodGeneric;
              Recursive<?> recursive;
              Optional<String> goodReturn() { return Optional.empty(); }
            }
            """)
        .doTest();
  }
}
