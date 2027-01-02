package org.assemblyengine.gates;

import com.google.errorprone.CompilationTestHelper;
import org.junit.jupiter.api.Test;

/// Proves every item of the determinism list is refused and that the compliant spelling passes.
class ForbiddenApiTest {
  private final CompilationTestHelper helper =
      CompilationTestHelper.newInstance(ForbiddenApi.class, getClass());

  @Test
  void refusesClockRandomnessAndHashOrder() {
    helper
        .addSourceLines(
            "UnstableInputs.java",
            """
            import java.time.Clock;
            import java.time.Instant;
            import java.time.LocalDateTime;
            import java.util.HashMap;
            import java.util.HashSet;
            import java.util.List;
            import java.util.Map;
            import java.util.Random;
            import java.util.Set;
            import java.util.UUID;
            import java.util.stream.Collectors;

            class UnstableInputs {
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
            }
            """)
        .doTest();
  }

  /// An object that hands out the time is as much a clock as a call that returns it.
  @Test
  void refusesEverySourceOfTheSystemTime() {
    helper
        .addSourceLines(
            "TimeSources.java",
            """
            import java.time.Clock;
            import java.time.Duration;
            import java.time.Instant;
            import java.time.InstantSource;
            import java.time.ZoneOffset;
            import java.time.chrono.Chronology;
            import java.time.chrono.HijrahDate;
            import java.time.chrono.IsoChronology;
            import java.time.chrono.JapaneseDate;
            import java.time.chrono.MinguoDate;
            import java.time.chrono.ThaiBuddhistDate;
            import java.util.function.Supplier;

            class TimeSources {
              void system() {
                // BUG: Diagnostic contains: wall clock
                InstantSource a = InstantSource.system();
                // BUG: Diagnostic contains: wall clock
                Supplier<InstantSource> b = InstantSource::system;
                // BUG: Diagnostic contains: wall clock
                Clock c = Clock.tickMillis(ZoneOffset.UTC);
                // BUG: Diagnostic contains: wall clock
                Clock d = Clock.tickSeconds(ZoneOffset.UTC);
                // BUG: Diagnostic contains: wall clock
                Clock e = Clock.tickMinutes(ZoneOffset.UTC);
                // BUG: Diagnostic contains: wall clock
                Clock f = OwnClock.tickMinutes(ZoneOffset.UTC);
              }

              void dates(Chronology calendar) {
                // BUG: Diagnostic contains: wall clock
                Object a = HijrahDate.now();
                // BUG: Diagnostic contains: wall clock
                Object b = JapaneseDate.now();
                // BUG: Diagnostic contains: wall clock
                Object c = MinguoDate.now();
                // BUG: Diagnostic contains: wall clock
                Object d = ThaiBuddhistDate.now();
                // BUG: Diagnostic contains: wall clock
                Object e = IsoChronology.INSTANCE.dateNow();
                // BUG: Diagnostic contains: wall clock
                Object f = calendar.dateNow(ZoneOffset.UTC);
              }

              abstract static class OwnClock extends Clock {}

              Instant given(InstantSource source, Clock clock) {
                InstantSource fixed = InstantSource.fixed(Instant.EPOCH);
                Clock coarse = Clock.tick(clock, Duration.ofSeconds(1));
                return fixed.instant().isBefore(coarse.instant()) ? source.instant() : Instant.EPOCH;
              }
            }
            """)
        .doTest();
  }

  /// A named place is one method of one class, and only the clock is allowed there.
  @Test
  void acceptsTheClockOnlyInItsNamedPlaces() {
    helper
        .addSourceLines(
            "org/assemblyengine/cli/RunLog.java",
            """
            package org.assemblyengine.cli;

            import java.time.Instant;
            import java.time.InstantSource;
            import java.util.UUID;
            import java.util.function.Supplier;

            class RunLog {
              // BUG: Diagnostic contains: wall clock
              static final Instant LOADED = Instant.now();

              private static InstantSource systemClock() {
                // BUG: Diagnostic contains: unseeded randomness
                UUID id = UUID.randomUUID();
                Object inner = new Object() {
                  // BUG: Diagnostic contains: wall clock
                  final Instant field = Instant.now();

                  InstantSource systemClock() {
                    // BUG: Diagnostic contains: wall clock
                    return InstantSource.system();
                  }
                };
                return InstantSource.system();
              }

              static InstantSource systemClock(String parameter) {
                // BUG: Diagnostic contains: wall clock
                return InstantSource.system();
              }

              static InstantSource another() {
                // BUG: Diagnostic contains: wall clock
                return InstantSource.system();
              }

              static class Nested {
                static InstantSource systemClock() {
                  // BUG: Diagnostic contains: wall clock
                  return InstantSource.system();
                }
              }
            }
            """)
        .addSourceLines(
            "org/assemblyengine/engine/RunLog.java",
            """
            package org.assemblyengine.engine;

            import java.time.InstantSource;

            class RunLog {
              static InstantSource systemClock() {
                // BUG: Diagnostic contains: wall clock
                return InstantSource.system();
              }
            }
            """)
        .doTest();
  }

  @Test
  void refusesDefaultLocaleDefaultCharsetAndUtf16Order() {
    helper
        .addSourceLines(
            "UnstableText.java",
            """
            import java.io.File;
            import java.io.FileReader;
            import java.io.FileWriter;
            import java.io.IOException;
            import java.io.Reader;
            import java.io.Writer;
            import java.nio.file.Files;
            import java.util.Comparator;

            class UnstableText {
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
            import java.io.File;
            import java.io.IOException;
            import java.nio.charset.StandardCharsets;
            import java.nio.file.Files;
            import java.util.LinkedHashMap;
            import java.util.Locale;
            import java.util.Map;
            import java.util.Random;
            import java.util.TreeMap;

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
