package org.assemblyengine.gates;

import com.google.errorprone.CompilationTestHelper;
import org.junit.jupiter.api.Test;

/// Pins the syntactic copy rule for the public records of exported packages, and that no other
/// record is checked.
class RecordCollectionCopyTest {
  @Test
  void acceptsOnlyTheExactCanonicalJsonCopiesInTheirModule() {
    checkJsonFactories("org.assemblyengine.canonical.json", "");
    checkJsonFactories("other", "// BUG: Diagnostic contains: Record collection");
  }

  private void checkJsonFactories(String module, String diagnostic) {
    CompilationTestHelper.newInstance(RecordCollectionCopy.class, getClass())
        .addSourceLines(
            "module-info.java",
            "module " + module + " { exports org.assemblyengine.canonical.json; }")
        .addSourceLines(
            "org/assemblyengine/canonical/json/Example.java",
            """
            package org.assemblyengine.canonical.json;
            import java.util.*;
            interface JsonValue {}
            final class Nesting {
              static final class Elements extends ArrayList<JsonValue> {
                static Elements copyOf(List<JsonValue> source) { return new Elements(); }
                static Elements copyOf(Collection<JsonValue> source) { return new Elements(); }
                static Elements other(List<JsonValue> source) { return new Elements(); }
              }
              static final class Members extends HashMap<String,JsonValue> {
                static Members copyOf(Map<String,JsonValue> source) { return new Members(); }
              }
            }
            final class Other {
              static final class Elements extends ArrayList<JsonValue> {
                static Elements copyOf(List<JsonValue> source) { return new Elements(); }
              }
            }
            public class Example {
              public record Array(List<JsonValue> values) {
                %s
                public Array {
                  values = Nesting.Elements.copyOf(values);
                }
              }
              public record Object(Map<String,JsonValue> values) {
                %s
                public Object {
                  values = Nesting.Members.copyOf(values);
                }
              }
              public record Bad(List<JsonValue> values) {
                // BUG: Diagnostic contains: Record collection
                public Bad {
                  values = Nesting.Elements.other(values);
                }
              }
              public record WrongParameter(List<JsonValue> values) {
                // BUG: Diagnostic contains: Record collection
                public WrongParameter {
                  values = Nesting.Elements.copyOf((Collection<JsonValue>) values);
                }
              }
              public record WrongOwner(List<JsonValue> values) {
                // BUG: Diagnostic contains: Record collection
                public WrongOwner {
                  values = Other.Elements.copyOf(values);
                }
              }
            }
            """
                .formatted(diagnostic, diagnostic))
        .doTest();
  }

  @Test
  void rejectsMissingCopiesAndBorrowedWrappers() {
    CompilationTestHelper.newInstance(RecordCollectionCopy.class, getClass())
        .addSourceLines(
            "Bad.java",
            """
            import java.util.*;
            public class Bad {
              // BUG: Diagnostic contains: Record collection
              public record Implicit(List<String> values) {}
              public record Compact(List<String> values) {
                // BUG: Diagnostic contains: Record collection
                public Compact { values = Collections.unmodifiableList(values); }
              }
              public record Explicit(java.util.Map<String, String> values) {
                // BUG: Diagnostic contains: Record collection
                public Explicit(java.util.Map<String, String> values) { this.values = values; }
              }
              public record Mutable(List<String> values) {
                // BUG: Diagnostic contains: Record collection
                public Mutable { values = new ArrayList<>(values); }
              }
              public record Unassigned(List<String> values) {
                // BUG: Diagnostic contains: Record collection
                public Unassigned { Objects.requireNonNull(values); }
              }
              public record Wrapped(List<String> values) {
                // BUG: Diagnostic contains: Record collection
                public Wrapped { values = Collections.unmodifiableList(Objects.requireNonNull(values)); }
              }
            }
            """)
        .doTest();
  }

  @Test
  void acceptsCanonicalDelegatingAndSortedSequencedCopies() {
    CompilationTestHelper.newInstance(RecordCollectionCopy.class, getClass())
        .addSourceLines(
            "Good.java",
            """
            import java.util.*;
            public class Good {
              public record Compact(List<String> values) {
                public Compact { values = List.copyOf(Objects.requireNonNull(values)); }
                Compact(List<String> values, int ignored) { this(values); }
              }
              public record Explicit(java.util.Set<String> values) {
                public Explicit(java.util.Set<String> values) { this.values = Set.copyOf(values); }
              }
              public record Sorted(SortedMap<String, String> values) {
                public Sorted { values = Collections.unmodifiableSortedMap(new TreeMap<>(values)); }
              }
              public record Sequenced(SequencedMap<String, String> values) {
                public Sequenced { values = Collections.unmodifiableSequencedMap(new LinkedHashMap<>(values)); }
              }
              public record Streamed(List<String> values) {
                public Streamed { values = values.stream().sorted().toList(); }
              }
              public record Checked(List<String> values) {
                public Checked {
                  if (values.isEmpty()) throw new IllegalArgumentException("empty");
                  values = List.copyOf(values);
                }
              }
              public record Accessor(List<String> values) {
                public Accessor { values = List.copyOf(values); }
                public List<String> values() { return values; }
              }
              public record Many(List<String> names, Map<String, String> byName, int count) {
                public Many {
                  names = List.copyOf(names);
                  byName = Map.copyOf(byName);
                }
              }
              public record Overloaded(List<String> values) {
                public Overloaded { values = List.copyOf(values); }
                public String values(int index) { return values.get(index); }
              }
              public record Nested(List<String> values) {
                public Nested {
                  values = List.copyOf(values);
                  Runnable lambda = () -> { return; };
                  Object anonymous = new Object() {
                    int answer() { return 1; }
                  };
                }
              }
            }
            """)
        .doTest();
  }

  @Test
  void rejectsCopiesThatAreViewsOrNotImmutableOrNotKnownStorage() {
    CompilationTestHelper.newInstance(RecordCollectionCopy.class, getClass())
        .addSourceLines(
            "Views.java",
            """
            import java.util.*;
            public class Views {
              static class Leaky<T> extends ArrayList<T> {
                Leaky(Collection<T> source) { super(source); }
              }
              public record Sliced(List<String> values) {
                // BUG: Diagnostic contains: Record collection
                public Sliced { values = values.subList(0, 0); }
              }
              public record Reversed(List<String> values) {
                // BUG: Diagnostic contains: Record collection
                public Reversed { values = values.reversed(); }
              }
              public record Synchronized(List<String> values) {
                // BUG: Diagnostic contains: Record collection
                public Synchronized { values = Collections.synchronizedList(new ArrayList<>(values)); }
              }
              public record Named(List<String> values) {
                // BUG: Diagnostic contains: Record collection
                public Named { values = Collections.unmodifiableList(new Leaky<>(values)); }
              }
            }
            """)
        .doTest();
  }

  @Test
  void checksEveryCollectionComponentOfARecord() {
    CompilationTestHelper.newInstance(RecordCollectionCopy.class, getClass())
        .addSourceLines(
            "Second.java",
            """
            import java.util.*;
            public class Second {
              public record Compact(List<String> names, Map<String, String> byName) {
                // BUG: Diagnostic contains: Record collection 'byName'
                public Compact { names = List.copyOf(names); }
              }
              public record Explicit(List<String> names, Set<String> tags) {
                // BUG: Diagnostic contains: Record collection 'tags'
                public Explicit(List<String> names, Set<String> tags) {
                  this.names = List.copyOf(names);
                  this.tags = tags;
                }
              }
            }
            """)
        .doTest();
  }

  @Test
  void rejectsAConstructorThatCanReturnBeforeItsLastAssignment() {
    CompilationTestHelper.newInstance(RecordCollectionCopy.class, getClass())
        .addSourceLines(
            "Early.java",
            """
            import java.util.*;
            public class Early {
              public record Kept(List<String> values, boolean keep) {
                // BUG: Diagnostic contains: Record collection
                public Kept(List<String> values, boolean keep) {
                  this.keep = keep;
                  if (keep) {
                    this.values = values;
                    return;
                  }
                  this.values = List.copyOf(values);
                }
              }
            }
            """)
        .doTest();
  }

  @Test
  void rejectsCopiesThatAreNotTheLastTopLevelAssignment() {
    CompilationTestHelper.newInstance(RecordCollectionCopy.class, getClass())
        .addSourceLines(
            "Late.java",
            """
            import java.util.*;
            public class Late {
              public record Conditional(List<String> values, boolean copy) {
                // BUG: Diagnostic contains: Record collection
                public Conditional { if (copy) values = List.copyOf(values); }
              }
              public record Overwritten(List<String> values, boolean replace) {
                // BUG: Diagnostic contains: Record collection
                public Overwritten {
                  values = List.copyOf(values);
                  if (replace) values = new ArrayList<>();
                }
              }
              public record Looped(List<String> values) {
                // BUG: Diagnostic contains: Record collection
                public Looped {
                  values = List.copyOf(values);
                  for (int index = 0; index < 1; index++) values = Collections.emptyList();
                }
              }
              public record ExplicitBranch(List<String> values, boolean flag) {
                // BUG: Diagnostic contains: Record collection
                public ExplicitBranch(List<String> values, boolean flag) {
                  if (flag) {
                    this.values = List.copyOf(values);
                  } else {
                    this.values = List.of();
                  }
                  this.flag = flag;
                }
              }
              public record Branched(List<String> values, boolean flag) {
                // BUG: Diagnostic contains: Record collection
                public Branched {
                  if (flag) {
                    values = List.copyOf(values);
                  } else {
                    values = List.copyOf(values);
                  }
                }
              }
            }
            """)
        .doTest();
  }

  @Test
  void rejectsHelpersAndStorageThatIsNotNew() {
    CompilationTestHelper.newInstance(RecordCollectionCopy.class, getClass())
        .addSourceLines(
            "Helper.java",
            """
            import java.util.*;
            public class Helper {
              public record Proven(List<String> values) {
                // BUG: Diagnostic contains: Record collection
                public Proven { values = copy(values); }
                static List<String> copy(List<String> values) { return List.copyOf(values); }
              }
              public record Local(List<String> values) {
                // BUG: Diagnostic contains: Record collection
                public Local {
                  var copy = new ArrayList<>(values);
                  values = Collections.unmodifiableList(copy);
                }
              }
              public record Alias(List<String> values) {
                // BUG: Diagnostic contains: Record collection
                public Alias {
                  var alias = values;
                  values = Collections.unmodifiableList(alias);
                }
              }
              public record Anonymous(List<String> values) {
                // BUG: Diagnostic contains: Record collection
                public Anonymous {
                  values = Collections.unmodifiableList(new ArrayList<>(values) {});
                }
              }
            }
            """)
        .doTest();
  }

  @Test
  void rejectsAccessorsThatDoNotReturnTheField() {
    CompilationTestHelper.newInstance(RecordCollectionCopy.class, getClass())
        .addSourceLines(
            "Accessors.java",
            """
            import java.util.*;
            public class Accessors {
              public record Copying(List<String> values) {
                public Copying { values = List.copyOf(values); }
                // BUG: Diagnostic contains: Record collection
                public List<String> values() { return new ArrayList<>(values); }
              }
              public record Branching(List<String> values, boolean flag) {
                public Branching { values = List.copyOf(values); }
                // BUG: Diagnostic contains: Record collection
                public List<String> values() {
                  if (flag) return values;
                  return List.of();
                }
              }
            }
            """)
        .doTest();
  }

  @Test
  void skipsRecordsThatNoCodeOutsideTheirPackageCanReach() {
    CompilationTestHelper.newInstance(RecordCollectionCopy.class, getClass())
        .addSourceLines(
            "Shown.java",
            """
            import java.util.*;
            public class Shown {
              record PackagePrivate(List<String> values) {}
              private record Private(List<String> values) {}
              void method() {
                record Local(List<String> values) {}
              }
            }
            """)
        .addSourceLines(
            "Hidden.java",
            """
            import java.util.*;
            class Hidden {
              public record Nested(List<String> values) {}
            }
            """)
        .doTest();
  }

  @Test
  void checksOnlyPublicRecordsOfExportedPackages() {
    CompilationTestHelper.newInstance(RecordCollectionCopy.class, getClass())
        .addSourceLines(
            "module-info.java",
            """
            module sample {
              exports sample.api;
              exports sample.friend to java.logging;
            }
            """)
        .addSourceLines(
            "sample/api/Exported.java",
            """
            package sample.api;

            import java.util.*;

            public class Exported {
              // BUG: Diagnostic contains: Record collection
              public record Open(List<String> values) {}
            }
            """)
        .addSourceLines(
            "sample/api/Wrapped.java",
            """
            package sample.api;

            import java.util.*;

            class Wrapped {
              public static class Inner {
                public record Buried(List<String> values) {}
              }
            }
            """)
        .addSourceLines(
            "sample/friend/Friend.java",
            """
            package sample.friend;

            import java.util.*;

            public class Friend {
              public record Named(List<String> values) {}
            }
            """)
        .addSourceLines(
            "sample/internal/Internal.java",
            """
            package sample.internal;

            import java.util.*;

            public class Internal {
              public record Shared(List<String> values) {}
            }
            """)
        .doTest();
  }
}
