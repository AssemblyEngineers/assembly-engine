package org.assemblyengine.engine.kit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.stream.Stream;
import org.assemblyengine.engine.language.syntax.Numbers;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.kit.Surface;
import org.assemblyengine.extension.api.space.BlockState;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

/// Each row gives the offered tops, request, stack, actual height and signed difference.
class SurfaceConformanceTest {
  private static final BlockState FULL = block("F");

  @TestFactory
  Stream<DynamicTest> answers() throws IOException {
    var path =
        Path.of(System.getProperty("assembly.fixtureRoot"), "surface-heights", "answers.txt");
    return Files.readAllLines(path).stream().map(row -> dynamicTest(row, () -> verify(row)));
  }

  private static void verify(String row) {
    String[] fields = row.split(" ", -1);
    var partials = new ArrayList<Surface.Variant>();
    for (String name : fields[0].split(",", -1)) {
      if (name.equals("F")) continue;
      Rational height =
          switch (name) {
            case "H" -> new Rational(1, 2);
            case "T" -> new Rational(1, 3);
            default -> number(name.substring(1) + "/8");
          };
      partials.add(new Surface.Variant(height, block(name)));
    }
    var request = number(fields[1]);
    var answer = new Surface(FULL, partials).nearest(request);
    assertEquals(answer, new Surface(FULL, partials.reversed()).nearest(request));
    Locale before = Locale.getDefault();
    try {
      Locale.setDefault(Locale.forLanguageTag("tr-TR-u-nu-arab"));
      for (long seed : List.of(1L, 574L)) {
        Collections.shuffle(partials, new Random(seed));
        assertEquals(answer, new Surface(FULL, partials).nearest(request));
      }
    } finally {
      Locale.setDefault(before);
    }
    assertEquals(request, answer.requested());
    assertEquals(number(fields[3]), answer.actual());
    var difference = number(fields[4].replace("+", ""));
    assertEquals(difference.numerator() + "/" + difference.denominator(), answer.difference());
    var stack = Stream.of(fields[2].split(",", -1)).map(SurfaceConformanceTest::block).toList();
    assertEquals(stack, answer.stack());
    assertEquals(FULL, answer.fullBlock());
    assertEquals(stack.stream().filter(FULL::equals).count(), answer.fullCount());
    assertEquals(!stack.getLast().equals(FULL), answer.top().isPresent());
    assertThrows(UnsupportedOperationException.class, answer.stack()::clear);
  }

  @Test
  void exactLimitsAndTies() {
    var half = new Surface(FULL, List.of(new Surface.Variant(new Rational(1, 2), block("H"))));
    assertThrows(IllegalArgumentException.class, () -> half.nearest(new Rational(0, 1)));
    assertThrows(IllegalArgumentException.class, () -> half.nearest(new Rational(-1, 1)));
    assertThrows(
        IllegalArgumentException.class, () -> half.nearest(new Rational(Long.MAX_VALUE, 1)));
    assertThrows(IllegalArgumentException.class, () -> half.nearest(new Rational(3, 2), 1));
    assertEquals(1, half.nearest(new Rational(9, 8), 1).fullCount());
    long denominator = Long.MAX_VALUE;
    long below = denominator / 4 * 3;
    assertEquals(new Rational(1, 2), half.nearest(new Rational(below, denominator)).actual());
    assertEquals(new Rational(1, 1), half.nearest(new Rational(below + 3, denominator)).actual());
    var tiny =
        new Surface(FULL, List.of(new Surface.Variant(new Rational(1, denominator), block("E1"))));
    assertThrows(
        IllegalArgumentException.class,
        () -> tiny.nearest(new Rational(denominator - 1, denominator - 2)));
    assertEquals(
        "-1/85070591730234615838173535747377725442",
        tiny.nearest(new Rational(1, denominator - 1)).difference());
  }

  private static BlockState block(String name) {
    return new BlockState("demo:" + name, Map.of());
  }

  private static Rational number(String spelling) {
    var number = Numbers.reduced(spelling).orElseThrow();
    return new Rational(number.numerator().longValueExact(), number.denominator().longValueExact());
  }
}
