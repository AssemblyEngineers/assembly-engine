package org.assemblyengine.engine.plan.lower;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.stream.IntStream;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Key;
import org.assemblyengine.extension.api.lowering.Place;
import org.assemblyengine.extension.api.lowering.Section;

/// The sections of a sweep at each of its stations: a fixed profile's as given at every station, or
/// a keyed profile's, stepped at a key the next one does not join and moved between two keys that
/// are joined, each value rounded half up per station in exact rationals.
///
/// A station's sections are worked out when they are asked for, so nothing is held for each
/// station, whatever the length of the path.
final class StationProfile {
  private final List<Section> fixed;
  private final List<Key> keys;
  private final List<Fraction> positions;

  /// A position along the path, in stations: a numerator over a positive denominator.
  private record Fraction(BigInteger numerator, BigInteger denominator) {
    /// Whether the position is at or before a station.
    boolean atOrBefore(long station) {
      return numerator.compareTo(denominator.multiply(BigInteger.valueOf(station))) <= 0;
    }

    int compareTo(Fraction other) {
      return numerator.multiply(other.denominator).compareTo(other.numerator.multiply(denominator));
    }
  }

  /// The profile of a sweep whose path has a number of stations.
  StationProfile(Form.Sweep sweep, long count) {
    this.fixed = sweep.profile();

    var placed = new ArrayList<Key>(sweep.keys());
    // A stable sort keeps keys of one position in the order of the list.
    placed.sort(Comparator.comparing(key -> position(key.at(), count), Fraction::compareTo));
    this.keys = List.copyOf(placed);
    this.positions = keys.stream().map(key -> position(key.at(), count)).toList();
  }

  /// Whether the profile is given by keys.
  boolean keyed() {
    return !keys.isEmpty();
  }

  /// Exclusive upper bound for stations that can contribute sections. An empty intermediate key may
  /// be followed by another span. Only the final key rules out the entire remaining path. A
  /// fractional key takes effect at the first integer station at or after it.
  long sectionLimit(long count) {
    if (!keyed() || !keys.getLast().sections().isEmpty()) return count;
    return Math.min(count, ceiling(positions.getLast()));
  }

  /// The sections at a station, in the order of the key or the profile they come from.
  List<Section> at(long station) {
    if (!keyed()) {
      return fixed;
    }

    int last = lastAtOrBefore(station);
    if (last < 0) {
      return keys.getFirst().sections();
    }

    if (last + 1 == keys.size() || !joined(keys.get(last), keys.get(last + 1))) {
      return keys.get(last).sections();
    }

    return between(last, station);
  }

  /// The offsets that the sections a choice picks take at some station of a path of a number of
  /// stations. Between two joined keys an offset changes by at most one a station when the keys are
  /// at least as many stations apart as their offsets, and then every offset between the first
  /// station's and the last's is taken, so the stations need not be visited one by one.
  ///
  /// @param chosen the indices of the sections to take at a station, from its list of sections
  SortedSet<Long> acrosses(long count, Function<List<Section>, IntStream> chosen) {
    var acrosses = new TreeSet<Long>();
    if (!keyed()) {
      chosen.apply(fixed).forEach(index -> acrosses.add(fixed.get(index).across()));
      return acrosses;
    }

    long first = Math.min(count, ceiling(positions.getFirst()));
    if (first > 0) {
      List<Section> sections = keys.getFirst().sections();
      chosen.apply(sections).forEach(index -> acrosses.add(sections.get(index).across()));
    }

    for (int k = 0; k < keys.size(); k++) {
      long from = Math.min(count, ceiling(positions.get(k)));
      long to = k + 1 < keys.size() ? Math.min(count, ceiling(positions.get(k + 1))) : count;
      if (from < to) {
        taken(k, from, to - 1, chosen, acrosses);
      }
    }

    return acrosses;
  }

  /// Adds the offsets that the chosen sections take from one station to another, both included, all
  /// of them from the key of an index's position up to the next key's.
  private void taken(
      int k, long from, long to, Function<List<Section>, IntStream> chosen, Set<Long> acrosses) {
    List<Section> sections = keys.get(k).sections();
    if (k + 1 == keys.size() || !joined(keys.get(k), keys.get(k + 1))) {
      chosen.apply(sections).forEach(index -> acrosses.add(sections.get(index).across()));
      return;
    }

    List<Section> start = between(k, from);
    List<Section> end = between(k, to);
    boolean gapless = gapless(k);
    chosen
        .apply(sections)
        .forEach(index -> {
          long low = Math.min(start.get(index).across(), end.get(index).across());
          long high = Math.max(start.get(index).across(), end.get(index).across());
          if (gapless || high - low <= 1) {
            for (long across = low; across <= high; across++) {
              acrosses.add(across);
            }
          } else {
            for (long station = from; station <= to; station++) {
              acrosses.add(between(k, station).get(index).across());
            }
          }
        });
  }

  /// Whether the offsets of every section change by at most one a station between the key of an
  /// index and the next: the keys are at least as many stations apart as each offset changes.
  private boolean gapless(int k) {
    Fraction p = positions.get(k);
    Fraction q = positions.get(k + 1);
    BigInteger apart =
        q.numerator().multiply(p.denominator()).subtract(p.numerator().multiply(q.denominator()));
    BigInteger scale = p.denominator().multiply(q.denominator());

    List<Section> from = keys.get(k).sections();
    List<Section> to = keys.get(k + 1).sections();
    return IntStream.range(0, from.size())
        .allMatch(index -> {
          BigInteger change =
              BigInteger.valueOf(to.get(index).across())
                  .subtract(BigInteger.valueOf(from.get(index).across()))
                  .abs();
          return change.multiply(scale).compareTo(apart) <= 0;
        });
  }

  /// The first station at or after a position, or `Long.MAX_VALUE` past any station.
  private static long ceiling(Fraction position) {
    BigInteger[] division = position.numerator().divideAndRemainder(position.denominator());
    BigInteger ceiling = division[1].signum() > 0 ? division[0].add(BigInteger.ONE) : division[0];
    return ceiling.bitLength() < Long.SIZE ? ceiling.longValue() : Long.MAX_VALUE;
  }

  /// Whether the section of an index goes on from one station's sections to the next's: lists of
  /// one size, and one name, or none, and one part at that index.
  static boolean continues(List<Section> here, List<Section> next, int index) {
    return here.size() == next.size() && matches(here.get(index), next.get(index));
  }

  /// Whether a section moves from one station to the next: it goes on, and its offset, bottom or
  /// top changes.
  static boolean moves(List<Section> here, List<Section> next, int index) {
    if (!continues(here, next, index)) {
      return false;
    }

    Section a = here.get(index);
    Section b = next.get(index);
    return a.across() != b.across() || a.up() != b.up() || a.toUp() != b.toUp();
  }

  /// The position of a key, in stations: its index, or its fraction of the stations after the
  /// first.
  private static Fraction position(Place place, long count) {
    return switch (place) {
      case Place.Station station ->
          new Fraction(BigInteger.valueOf(station.index()), BigInteger.ONE);
      case Place.Fraction fraction ->
          new Fraction(
              BigInteger.valueOf(fraction.fraction().numerator())
                  .multiply(BigInteger.valueOf(count - 1)),
              BigInteger.valueOf(fraction.fraction().denominator()));
    };
  }

  /// The index of the last key whose position is at or before the station, or -1 for none.
  private int lastAtOrBefore(long station) {
    int low = 0;
    int high = positions.size();
    while (low < high) {
      int middle = (low + high) >>> 1;
      if (positions.get(middle).atOrBefore(station)) {
        low = middle + 1;
      } else {
        high = middle;
      }
    }

    return low - 1;
  }

  /// Whether two keys hold as many sections, and one name, or none, and one part at each index.
  private static boolean joined(Key a, Key b) {
    List<Section> first = a.sections();
    List<Section> second = b.sections();
    return first.size() == second.size()
        && IntStream.range(0, first.size())
            .allMatch(index -> matches(first.get(index), second.get(index)));
  }

  private static boolean matches(Section a, Section b) {
    return a.name().equals(b.name()) && a.part().equals(b.part());
  }

  /// The sections at a station between the key of an index and the one after it, which are joined.
  private List<Section> between(int index, long station) {
    Fraction p = positions.get(index);
    Fraction q = positions.get(index + 1);
    // (i - p) / (q - p), as a numerator over a positive denominator.
    BigInteger numerator =
        BigInteger.valueOf(station)
            .multiply(p.denominator())
            .subtract(p.numerator())
            .multiply(q.denominator());
    BigInteger denominator =
        q.numerator().multiply(p.denominator()).subtract(p.numerator().multiply(q.denominator()));

    List<Section> from = keys.get(index).sections();
    List<Section> to = keys.get(index + 1).sections();
    var sections = new ArrayList<Section>();
    for (int s = 0; s < from.size(); s++) {
      Section a = from.get(s);
      Section b = to.get(s);
      sections.add(
          new Section(
              halfUp(a.across(), b.across(), numerator, denominator),
              halfUp(a.up(), b.up(), numerator, denominator),
              halfUp(a.toUp(), b.toUp(), numerator, denominator),
              a.part(),
              a.name()));
    }

    return List.copyOf(sections);
  }

  /// `floor(a + (b - a) * t + 1/2)` for `t` the numerator over the positive denominator, exactly.
  /// The value lies between `a` and `b`, so it fits a `long`.
  private static long halfUp(long a, long b, BigInteger numerator, BigInteger denominator) {
    BigInteger value =
        BigInteger.valueOf(a)
            .multiply(denominator)
            .add(BigInteger.valueOf(b).subtract(BigInteger.valueOf(a)).multiply(numerator));
    BigInteger twice = denominator.shiftLeft(1);
    BigInteger[] division = value.shiftLeft(1).add(denominator).divideAndRemainder(twice);
    BigInteger floor =
        division[1].signum() < 0 ? division[0].subtract(BigInteger.ONE) : division[0];
    return floor.longValueExact();
  }
}
