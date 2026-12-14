package org.assemblyengine.gates;

import com.google.errorprone.CompilationTestHelper;
import org.junit.jupiter.api.Test;

/// Proves every item of the determinism list is refused and that the compliant spelling passes.
class ForbiddenApiTest {
  private final CompilationTestHelper helper =
      CompilationTestHelper.newInstance(ForbiddenApi.class, getClass());

  @Test
  void refusesEveryItemOfTheDeterminismList() {
    helper
        .addSourceLines(
            "Violations.java",
            """
            import java.io.*;
            import java.nio.file.*;
            import java.time.*;
            import java.util.*;
            import java.util.stream.*;

            class Violations {
              void clock() {
                // BUG: Diagnostic contains: wall clock
                long a = System.currentTimeMillis();
                // BUG: Diagnostic contains: wall clock
                long b = System.nanoTime();
                // BUG: Diagnostic contains: wall clock
                Instant c = Instant.now();
                // BUG: Diagnostic contains: wall clock
                LocalDateTime d = LocalDateTime.now();
                // BUG: Diagnostic contains: wall clock
                Clock e = Clock.systemUTC();
              }

              void randomness() {
                // BUG: Diagnostic contains: unseeded randomness
                Random a = new Random();
                // BUG: Diagnostic contains: unseeded randomness
                double b = Math.random();
                // BUG: Diagnostic contains: unseeded randomness
                int c = java.util.concurrent.ThreadLocalRandom.current().nextInt();
                // BUG: Diagnostic contains: unseeded randomness
                UUID d = UUID.randomUUID();
              }

              void hashOrder(List<String> names) {
                // BUG: Diagnostic contains: hash iteration order
                Map<String, String> a = new HashMap<>();
                // BUG: Diagnostic contains: hash iteration order
                Set<String> b = new HashSet<>();
                // BUG: Diagnostic contains: hash iteration order
                Set<String> c = names.stream().collect(Collectors.toSet());
                // BUG: Diagnostic contains: hash iteration order
                Map<Integer, List<String>> d = names.stream().collect(Collectors.groupingBy(String::length));
              }

              void locale(String s) {
                // BUG: Diagnostic contains: default locale
                String a = s.toLowerCase();
                // BUG: Diagnostic contains: default locale
                String b = String.format("%d", 1);
                // BUG: Diagnostic contains: default locale
                String c = s.toUpperCase();
              }

              void charset(File f, byte[] bytes, String s) throws IOException {
                // BUG: Diagnostic contains: default charset
                Reader a = new FileReader(f);
                // BUG: Diagnostic contains: default charset
                Writer b = new FileWriter(f);
                // BUG: Diagnostic contains: default charset
                String c = new String(bytes);
                // BUG: Diagnostic contains: default charset
                byte[] d = s.getBytes();
                // BUG: Diagnostic contains: default charset
                String e = Files.readString(f.toPath());
              }

              int ordering(String a, String b) {
                // BUG: Diagnostic contains: UTF-16 code unit
                return a.compareTo(b);
              }

              Comparator<String> reference() {
                // BUG: Diagnostic contains: UTF-16 code unit
                return String::compareTo;
              }
            }
            """)
        .doTest();
  }

  @Test
  void acceptsTheCompliantSpelling() {
    helper
        .addSourceLines(
            "Compliant.java",
            """
            import java.io.*;
            import java.nio.charset.StandardCharsets;
            import java.nio.file.*;
            import java.util.*;

            class Compliant {
              void run(File f, byte[] bytes, String s) throws IOException {
                Random seeded = new Random(42L);
                Map<String, String> ordered = new LinkedHashMap<>();
                Map<String, String> sorted = new TreeMap<>();
                String lower = s.toLowerCase(Locale.ROOT);
                String text = String.format(Locale.ROOT, "%d", 1);
                String decoded = new String(bytes, StandardCharsets.UTF_8);
                byte[] encoded = s.getBytes(StandardCharsets.UTF_8);
                String content = Files.readString(f.toPath(), StandardCharsets.UTF_8);
                int order = Integer.compare(s.codePointAt(0), 1);
              }
            }
            """)
        .doTest();
  }
}
