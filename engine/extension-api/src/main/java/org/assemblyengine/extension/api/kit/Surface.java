package org.assemblyengine.extension.api.kit;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.space.BlockState;

/// A role's declared flat tops. Requires extension API 0.5.29.
public final class Surface {
  /// The maximum number of cells in a single answer.
  public static final int MAX_CELLS = 262_144;

  /// A block as written and its height above the cell's base.
  ///
  /// @param height the height of the top above the cell's base
  /// @param block the block state that supplies this top
  public record Variant(Rational height, BlockState block) {
    /// Heights come from the kit or the caller's assertion for a whole role.
    ///
    /// @return the source label `declared`
    public String source() {
      return "declared";
    }
  }

  /// The nearest top, with a reduced signed fraction for actual minus requested. The stack runs
  /// from bottom to top, with a partial block only at the end.
  ///
  /// @param requested the height asked for
  /// @param actual the height reached by the stack
  /// @param difference the reduced fraction for actual minus requested
  /// @param fullCount the number of full blocks in the stack
  /// @param fullBlock the role's full block
  /// @param top the partial variant above the full blocks, empty for a whole height
  /// @param stack the blocks in placement order from bottom to top
  public record Answer(
      Rational requested,
      Rational actual,
      String difference,
      int fullCount,
      BlockState fullBlock,
      Optional<Variant> top,
      List<BlockState> stack) {
    /// Keep the answer independent of the list supplied by the caller.
    public Answer {
      stack = List.copyOf(stack);
    }
  }

  private final BlockState full;
  private final List<Variant> variants;

  /// A full block and the partial variants in any order.
  ///
  /// @param full the block that fills one cell
  /// @param partials the variants with distinct heights strictly between zero and one
  /// @throws IllegalArgumentException for a repeated height or one outside the open interval
  ///   from zero to one
  public Surface(BlockState full, List<Variant> partials) {
    this.full = full;
    var sorted = new ArrayList<>(partials);
    for (Variant variant : sorted) {
      Rational height = variant.height();
      if (height.numerator() <= 0 || height.numerator() >= height.denominator()) {
        throw new IllegalArgumentException("a partial height must be between 0 and 1");
      }
    }
    sorted.sort((a, b) -> compare(a.height(), b.height()));
    for (int index = 1; index < sorted.size(); index++) {
      if (sorted.get(index - 1).height().equals(sorted.get(index).height())) {
        throw new IllegalArgumentException("a partial height appears twice");
      }
    }
    sorted.add(new Variant(new Rational(1, 1), full));
    variants = List.copyOf(sorted);
  }

  /// The offered tops within one cell, in increasing order, ending with the full block.
  ///
  /// @return an unmodifiable list of variants in height order
  public List<Variant> variants() {
    return variants;
  }

  /// The nearest realizable positive height, choosing the higher candidate at a tie.
  ///
  /// @param request the positive height to approximate
  /// @return the nearest height and its stack
  /// @throws IllegalArgumentException for a nonpositive request, more than `MAX_CELLS` cells
  ///   or an actual height outside the range of a Rational
  public Answer nearest(Rational request) {
    return nearest(request, MAX_CELLS);
  }

  /// Apply a caller's remaining cell budget before allocating a stack.
  ///
  /// @param request the positive height to approximate
  /// @param maxCells the caller's remaining cell budget, capped at `MAX_CELLS`
  /// @return the nearest height and its stack if it fits the budget
  /// @throws IllegalArgumentException for a nonpositive request, too many cells or an actual height
  ///   outside the range of a Rational
  public Answer nearest(Rational request, int maxCells) {
    if (request.numerator() <= 0) {
      throw new IllegalArgumentException("a surface height must be positive");
    }
    long base = request.floor();
    int budget = Math.min(maxCells, MAX_CELLS);
    if (base > budget) throw tooTall();
    if (request.denominator() == 1) return answer(request, (int) base, variants.getLast());

    // Only the preceding whole height and this cell's tops can be nearest.
    var remainder =
        new Rational(request.numerator() % request.denominator(), request.denominator());
    Rational lower = new Rational(0, 1);
    Optional<Variant> below = Optional.empty();
    for (Variant variant : variants) {
      Rational upper = variant.height();
      if (compare(upper, remainder) >= 0) {
        if (base > 0 || below.isPresent()) {
          if (closerBelow(remainder, lower, upper)) {
            if (below.isPresent() && base >= budget) throw tooTall();
            return answer(request, (int) base, below.orElse(variants.getLast()));
          }
        }
        if (base >= budget) throw tooTall();
        return upper.denominator() == 1
            ? answer(request, (int) base + 1, variant)
            : answer(request, (int) base, variant);
      }
      below = Optional.of(variant);
      lower = upper;
    }
    throw new IllegalStateException("a surface needs a full block");
  }

  private static IllegalArgumentException tooTall() {
    return new IllegalArgumentException("the surface stack exceeds the cell budget");
  }

  private static int compare(Rational a, Rational b) {
    return product(a.numerator(), b.denominator())
        .compareTo(product(b.numerator(), a.denominator()));
  }

  /// Compare twice the request with the sum of the two neighbors, keeping equality above.
  private static boolean closerBelow(Rational request, Rational lower, Rational upper) {
    BigInteger twice =
        product(request.numerator(), lower.denominator())
            .multiply(BigInteger.valueOf(upper.denominator()))
            .shiftLeft(1);
    BigInteger sum =
        product(lower.numerator(), upper.denominator())
            .add(product(upper.numerator(), lower.denominator()))
            .multiply(BigInteger.valueOf(request.denominator()));
    return twice.compareTo(sum) < 0;
  }

  private static BigInteger product(long a, long b) {
    return BigInteger.valueOf(a).multiply(BigInteger.valueOf(b));
  }

  /// The partial numerator is coprime to its denominator, so adding full blocks preserves
  /// reduction.
  private Answer answer(Rational request, int count, Variant last) {
    Optional<Variant> top = last.height().denominator() == 1 ? Optional.empty() : Optional.of(last);
    var height = top.map(Variant::height).orElse(new Rational(0, 1));
    var numerator =
        product(count, height.denominator()).add(BigInteger.valueOf(height.numerator()));
    if (numerator.bitLength() > 63) {
      throw new IllegalArgumentException("the actual height exceeds the rational range");
    }
    var actual = new Rational(numerator.longValueExact(), height.denominator());
    var stack = new ArrayList<>(Collections.nCopies(count, full));
    top.ifPresent(variant -> stack.add(variant.block()));
    return new Answer(request, actual, difference(actual, request), count, full, top, stack);
  }

  /// The difference of two representable heights can exceed either long field.
  private static String difference(Rational actual, Rational request) {
    var numerator =
        product(actual.numerator(), request.denominator())
            .subtract(product(request.numerator(), actual.denominator()));
    var denominator = product(actual.denominator(), request.denominator());
    var divisor = numerator.gcd(denominator);
    return numerator.divide(divisor) + "/" + denominator.divide(divisor);
  }
}
