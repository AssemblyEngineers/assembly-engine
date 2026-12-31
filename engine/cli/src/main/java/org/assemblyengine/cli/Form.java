package org.assemblyengine.cli;

import java.math.BigInteger;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.command.BoxQuery;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.command.ImageKind;
import org.assemblyengine.engine.command.Region;
import org.assemblyengine.engine.command.RenderCamera;
import picocli.CommandLine.ITypeConverter;
import picocli.CommandLine.TypeConversionException;

/// The form a value on the command line must have, as a picocli converter: a value outside it is a
/// usage error with the cause `invalid_value`. [ArgumentOrder] reads the form of a command's id
/// where the id is due, and picocli converts every value once the order of the line is accepted.
interface Form<T> extends ITypeConverter<T> {
  /// What the text reads as, or empty when it is outside the form.
  Optional<T> read(String text);

  @Override
  default T convert(String text) {
    return read(text)
        .orElseThrow(() -> new TypeConversionException("'" + text + "' is outside the form"));
  }

  /// The plan id of `ae apply`, which may be abbreviated: `p-` and one to 16 lowercase hexadecimal
  /// digits, read as the prefix of the plan's digits.
  final class PlanPrefix implements Form<DigestPrefix> {
    private static final Pattern FORM = Pattern.compile("p-([0-9a-f]{1,16})");

    @Override
    public Optional<DigestPrefix> read(String text) {
      Matcher matched = FORM.matcher(text);
      return matched.matches() ? Optional.of(new DigestPrefix(matched.group(1))) : Optional.empty();
    }
  }

  /// The plan id of `ae render` and `ae receipt note`, which is written in full: `p-` and 16
  /// lowercase hexadecimal digits.
  final class PlanId implements Form<String> {
    private static final Pattern FORM = Pattern.compile("p-[0-9a-f]{16}");

    @Override
    public Optional<String> read(String text) {
      return FORM.matcher(text).matches() ? Optional.of(text) : Optional.empty();
    }
  }

  /// The receipt id of `ae check`: `r-` and 12 decimal digits.
  final class ReceiptId implements Form<String> {
    private static final Pattern FORM = Pattern.compile("r-[0-9]{12}");

    @Override
    public Optional<String> read(String text) {
      return FORM.matcher(text).matches() ? Optional.of(text) : Optional.empty();
    }
  }

  /// The receipt of `ae rollback`: its id, or the path `ae apply` prints for it, `receipts/` and
  /// the id, so that what a person just read can be passed back. Either way it reads as the id.
  final class RollbackReceipt implements Form<String> {
    private static final Pattern FORM = Pattern.compile("(?:receipts/)?(r-[0-9]{12})");

    @Override
    public Optional<String> read(String text) {
      Matcher matched = FORM.matcher(text);
      return matched.matches() ? Optional.of(matched.group(1)) : Optional.empty();
    }
  }

  /// The finding code of `ae explain`, in the form of the catalog's keys: `AE`, a stage digit from
  /// 1 to 8 and three decimal digits.
  final class FindingCode implements Form<String> {
    private static final Pattern FORM = Pattern.compile("AE[1-8][0-9]{3}");

    @Override
    public Optional<String> read(String text) {
      return FORM.matcher(text).matches() ? Optional.of(text) : Optional.empty();
    }
  }

  /// The site reader checks the path against its actual kit files and locked libraries.
  final class KitPath implements Form<String> {
    @Override
    public Optional<String> read(String text) {
      return text.endsWith(".aekit") ? Optional.of(text) : Optional.empty();
    }
  }

  /// A name of the design language.
  final class Name implements Form<String> {
    @Override
    public Optional<String> read(String text) {
      return text.matches("[a-z][a-z0-9_]*") ? Optional.of(text) : Optional.empty();
    }
  }

  /// A local name requires an explicit assembly option, checked after the whole line.
  final class Element implements Form<String> {
    @Override
    public Optional<String> read(String text) {
      return text.matches("[a-z][a-z0-9_]*([.][a-z][a-z0-9_]*)?")
          ? Optional.of(text)
          : Optional.empty();
    }
  }

  /// The component id of `ae component add`: lowercase names joined by `.`.
  final class ComponentId implements Form<String> {
    @Override
    public Optional<String> read(String text) {
      return Engine.isComponentId(text) ? Optional.of(text) : Optional.empty();
    }
  }

  /// The value of `ae component add --version`: `MAJOR.MINOR.PATCH` in decimal, with no leading
  /// zero and at most nine digits in each number.
  final class ComponentVersion implements Form<String> {
    @Override
    public Optional<String> read(String text) {
      return Engine.isComponentVersion(text) ? Optional.of(text) : Optional.empty();
    }
  }

  /// The value of `ae fetch snapshot --region`: four whole numbers joined by commas, the first
  /// chunk and the counts, all of whose chunks are in the range of a world.
  final class ChunkRegion implements Form<Region> {
    @Override
    public Optional<Region> read(String text) {
      return Region.read(text);
    }
  }

  /// The stored file of `--snapshot` and `--registry`, named by its digest or a prefix of it, with
  /// `sha256:` before the digits or without.
  final class Digest implements Form<DigestPrefix> {
    @Override
    public Optional<DigestPrefix> read(String text) {
      return DigestPrefix.parse(text);
    }
  }

  /// The digest of `ae prune scene --keep`, which names a scene file in full: 64 lowercase
  /// hexadecimal digits, the file's name without `.json`.
  final class SceneDigest implements Form<String> {
    private static final Pattern FORM = Pattern.compile("[0-9a-f]{64}");

    @Override
    public Optional<String> read(String text) {
      return FORM.matcher(text).matches() ? Optional.of(text) : Optional.empty();
    }
  }

  /// A stored file named by its digest or a prefix of it, with the text the command line gave it,
  /// for a command whose started event gives the selector as it was written.
  ///
  /// @param text the selector as written, with `sha256:` before the digits or without
  /// @param prefix the digits
  record Written(String text, DigestPrefix prefix) {}

  /// The `--snapshot` of `ae query`: a [Digest] that keeps the text it was written as.
  final class WrittenDigest implements Form<Written> {
    @Override
    public Optional<Written> read(String text) {
      return DigestPrefix.parse(text).map(prefix -> new Written(text, prefix));
    }
  }

  /// The value of `ae plan --stage`, the cells of a stage: a whole number from 1 to
  /// [Engine#MAX_STAGE_CELLS] in decimal digits, with no sign and no leading zero.
  final class StageCells implements Form<Integer> {
    // At most seven digits, so the number is read without overflow before its bound is checked.
    private static final Pattern FORM = Pattern.compile("[1-9][0-9]{0,6}");

    @Override
    public Optional<Integer> read(String text) {
      if (!FORM.matcher(text).matches()) {
        return Optional.empty();
      }
      int cells = Integer.parseInt(text);
      return cells <= Engine.MAX_STAGE_CELLS ? Optional.of(cells) : Optional.empty();
    }
  }

  /// The value of `ae plan --time-limit`, as whole seconds: a whole number and then `s`, `m` or
  /// `h`, from `1s` to `24h`, in the digits 0 to 9 with no sign and no leading zero.
  final class LimitSeconds implements Form<Integer> {
    // At most nine digits, so the number is read without overflow before its range is checked. A
    // longer number is out of the range of every unit anyway.
    private static final Pattern FORM = Pattern.compile("([1-9][0-9]{0,8})([smh])");
    private static final int LONGEST_SECONDS = 24 * 3600;

    @Override
    public Optional<Integer> read(String text) {
      Matcher matched = FORM.matcher(text);
      if (!matched.matches()) {
        return Optional.empty();
      }
      // The number is held to the range of its unit as written and only then multiplied, so the
      // seconds of a huge number of hours never wrap.
      long number = Long.parseLong(matched.group(1));
      return switch (matched.group(2)) {
        case "s" -> inRange(number, 1);
        case "m" -> inRange(number, 60);
        default -> inRange(number, 3600);
      };
    }

    private static Optional<Integer> inRange(long number, int unitSeconds) {
      return number <= LONGEST_SECONDS / unitSeconds
          ? Optional.of((int) (number * unitSeconds))
          : Optional.empty();
    }
  }

  /// The value of `ae render --view`: a name of the design language, a lowercase letter and then
  /// lowercase letters, digits and underscores. Which names are views of the plan is known only
  /// once the run reads it, so the run refuses the others.
  final class View implements Form<String> {
    private static final Pattern FORM = Pattern.compile("[a-z][a-z0-9_]*");

    @Override
    public Optional<String> read(String text) {
      return FORM.matcher(text).matches() ? Optional.of(text) : Optional.empty();
    }
  }

  /// The value of `ae assets build --game`: 1 to 64 characters, the first a letter or a digit and
  /// the rest letters, digits, `.`, `_` or `-`, with letters of ASCII only.
  final class GameVersion implements Form<String> {
    private static final Pattern FORM = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,63}");

    @Override
    public Optional<String> read(String text) {
      return FORM.matcher(text).matches() ? Optional.of(text) : Optional.empty();
    }
  }

  /// The value of `ae query --min` and `--max`: three coordinates joined by commas, each an
  /// optional minus and one or more decimal digits, in the range of a 32-bit integer. A leading
  /// zero and a minus on zero are allowed and read as the number they spell.
  final class CellCorner implements Form<BoxQuery.Corner> {
    private static final Pattern FORM = Pattern.compile("(-?[0-9]+),(-?[0-9]+),(-?[0-9]+)");

    @Override
    public Optional<BoxQuery.Corner> read(String text) {
      Matcher matched = FORM.matcher(text);
      if (!matched.matches()) {
        return Optional.empty();
      }

      var coordinates = new int[3];
      for (int axis = 0; axis < coordinates.length; axis++) {
        // Compared as a number of any size, so a coordinate past a long is refused, not wrapped.
        BigInteger number = new BigInteger(matched.group(axis + 1));
        if (number.bitLength() > Integer.SIZE - 1) {
          return Optional.empty();
        }
        coordinates[axis] = number.intValueExact();
      }
      return Optional.of(new BoxQuery.Corner(coordinates[0], coordinates[1], coordinates[2]));
    }
  }

  /// A value that is any text but none, such as a path of `ae assets build`. Which files the paths
  /// name is known only once the run reads them.
  final class NonEmpty implements Form<String> {
    @Override
    public Optional<String> read(String text) {
      return text.isEmpty() ? Optional.empty() : Optional.of(text);
    }
  }

  /// A decimal integer in ASCII, with a sign only when negatives are allowed, read as a number of
  /// any size so one past an `int` is refused, not wrapped.
  private static Optional<Integer> bounded(String text, Pattern form, int least, int greatest) {
    if (!form.matcher(text).matches()) {
      return Optional.empty();
    }

    BigInteger number = new BigInteger(text);
    if (number.compareTo(BigInteger.valueOf(least)) < 0
        || number.compareTo(BigInteger.valueOf(greatest)) > 0) {
      return Optional.empty();
    }
    return Optional.of(number.intValueExact());
  }

  /// The value of `ae render --orbit`: whole degrees from 0 to 359.
  final class Orbit implements Form<Integer> {
    private static final Pattern FORM = Pattern.compile("[0-9]+");

    @Override
    public Optional<Integer> read(String text) {
      return bounded(text, FORM, 0, 359);
    }
  }

  /// The value of `ae render --tilt`: whole degrees from -90 to 90.
  final class Tilt implements Form<Integer> {
    private static final Pattern FORM = Pattern.compile("-?[0-9]+");

    @Override
    public Optional<Integer> read(String text) {
      return bounded(text, FORM, -90, 90);
    }
  }

  /// The value of `ae render --distance`: a whole percent from 1 to 400.
  final class Distance implements Form<Integer> {
    private static final Pattern FORM = Pattern.compile("[0-9]+");

    @Override
    public Optional<Integer> read(String text) {
      return bounded(text, FORM, 1, 400);
    }
  }

  /// The value of `ae render --shift`: `x,y,z`, whole cells, each within the world's limit.
  final class Shift implements Form<Shift.Cells> {
    private static final Pattern AXIS = Pattern.compile("-?[0-9]+");
    private static final Pattern FORM = Pattern.compile("(-?[0-9]+),(-?[0-9]+),(-?[0-9]+)");

    /// The cells the target moves along each axis.
    ///
    /// @param x east
    /// @param y up
    /// @param z south
    record Cells(int x, int y, int z) {}

    @Override
    public Optional<Cells> read(String text) {
      Matcher matched = FORM.matcher(text);
      if (!matched.matches()) {
        return Optional.empty();
      }

      Optional<Integer> x = axis(matched.group(1));
      Optional<Integer> y = axis(matched.group(2));
      Optional<Integer> z = axis(matched.group(3));
      if (x.isEmpty() || y.isEmpty() || z.isEmpty()) {
        return Optional.empty();
      }
      return Optional.of(new Cells(x.get(), y.get(), z.get()));
    }

    private static Optional<Integer> axis(String text) {
      return bounded(text, AXIS, -RenderCamera.SHIFT_LIMIT, RenderCamera.SHIFT_LIMIT);
    }
  }

  /// The value of `ae render --image`: the name of an [ImageKind].
  final class Image implements Form<ImageKind> {
    @Override
    public Optional<ImageKind> read(String text) {
      return ImageKind.parse(text);
    }
  }
}
