package org.assemblyengine.cli;

import java.math.BigInteger;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.command.BoxQuery;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.command.ImageKind;
import org.assemblyengine.engine.command.Region;
import org.assemblyengine.engine.command.RenderCamera;
import org.assemblyengine.engine.command.ResourceLocation;
import picocli.CommandLine.ITypeConverter;
import picocli.CommandLine.TypeConversionException;

/// The form a value on the command line must have: a value outside it is a usage error with the
/// cause `invalid_value`, and each form says in words what it accepts. Most forms are picocli
/// converters. [ArgumentOrder] reads the form of a command's id where the id is due, and picocli
/// converts every value once the order of the line is accepted. The others only describe values a
/// command checks itself.
interface Form<T> extends ITypeConverter<T> {
  /// What the text reads as, or empty when it is outside the form.
  Optional<T> read(String text);

  /// One sentence that says what the form accepts, for the refusal of a value outside it.
  String accepts();

  /// A value the form accepts.
  String example();

  @Override
  default T convert(String text) {
    return read(text)
        .orElseThrow(() -> new TypeConversionException("'" + text + "' is outside the form"));
  }

  /// The form of the JSON events, by its number.
  final class Events implements Form<EventForm> {
    @Override
    public Optional<EventForm> read(String text) {
      return Arrays.stream(EventForm.values())
          .filter(form -> form.written().equals(text))
          .findFirst();
    }

    @Override
    public String accepts() {
      return "The form of the events is `1` or `2`.";
    }

    @Override
    public String example() {
      return EventForm.SECOND.written();
    }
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

    @Override
    public String accepts() {
      return "A plan id is `p-` and 1 to 16 lowercase hexadecimal digits.";
    }

    @Override
    public String example() {
      return "p-1a2b3c4d";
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

    @Override
    public String accepts() {
      return "Here a plan id is written in full: `p-` and 16 lowercase hexadecimal digits.";
    }

    @Override
    public String example() {
      return "p-0123456789abcdef";
    }
  }

  /// A receipt: its id, `r-` and 12 decimal digits, or the path `ae apply` prints for it, so that
  /// what a person just read can be passed back. A path noted before a site was converted to a
  /// world starts with `receipts/`, and conversion keeps the ids, so it names the same receipt.
  /// Every form reads as the id.
  final class ReceiptId implements Form<String> {
    private static final Pattern FORM =
        Pattern.compile("(?:receipts/|\\.ae-world/history/entries/)?(r-[0-9]{12})");

    @Override
    public Optional<String> read(String text) {
      Matcher matched = FORM.matcher(text);
      return matched.matches() ? Optional.of(matched.group(1)) : Optional.empty();
    }

    @Override
    public String accepts() {
      return "A receipt is named by its id, `r-` and 12 digits, or by the path `ae apply` prints.";
    }

    @Override
    public String example() {
      return "r-000000000001";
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

    @Override
    public String accepts() {
      return "A finding code is `AE`, a digit from 1 to 8 and three more digits.";
    }

    @Override
    public String example() {
      return "AE1003";
    }
  }

  /// The site reader checks the path against its actual kit files and locked libraries.
  final class KitPath implements Form<String> {
    @Override
    public Optional<String> read(String text) {
      return text.endsWith(".aekit") ? Optional.of(text) : Optional.empty();
    }

    @Override
    public String accepts() {
      return "The path of a kit file ends in `.aekit`.";
    }

    @Override
    public String example() {
      return "data/bench.aekit";
    }
  }

  /// A name of the design language.
  final class Name implements Form<String> {
    @Override
    public Optional<String> read(String text) {
      return text.matches("[a-z][a-z0-9_]*") ? Optional.of(text) : Optional.empty();
    }

    @Override
    public String accepts() {
      return "A name is a lowercase letter and then lowercase letters, digits and `_`.";
    }

    @Override
    public String example() {
      return "harbor";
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

    @Override
    public String accepts() {
      return "An element is its name, or its assembly's name, `.` and its name, all in lowercase.";
    }

    @Override
    public String example() {
      return "harbor.lamp";
    }
  }

  /// The component id of an `ae component` command: lowercase names joined by `.`.
  final class ComponentId implements Form<String> {
    @Override
    public Optional<String> read(String text) {
      return Engine.isComponentId(text) ? Optional.of(text) : Optional.empty();
    }

    @Override
    public String accepts() {
      return "A component id is one or more lowercase names joined by `.`.";
    }

    @Override
    public String example() {
      return "acme.lamps";
    }
  }

  /// The value of `ae component add --version`: `MAJOR.MINOR.PATCH` in decimal, with no leading
  /// zero and at most nine digits in each number.
  final class ComponentVersion implements Form<String> {
    @Override
    public Optional<String> read(String text) {
      return Engine.isComponentVersion(text) ? Optional.of(text) : Optional.empty();
    }

    @Override
    public String accepts() {
      return "A version is three numbers joined by `.`, each with no leading zero and at most nine"
          + " digits.";
    }

    @Override
    public String example() {
      return "1.4.0";
    }
  }

  /// The value of `ae fetch snapshot --region`: four whole numbers joined by commas, the first
  /// chunk and the counts, all of whose chunks are in the range of a world.
  final class ChunkRegion implements Form<Region> {
    @Override
    public Optional<Region> read(String text) {
      return Region.read(text);
    }

    @Override
    public String accepts() {
      return "A region is `cx,cz,countX,countZ`: whole numbers with no leading zero, counts of at"
          + " least 1, and every chunk inside the world.";
    }

    @Override
    public String example() {
      return "0,0,4,4";
    }
  }

  /// The stored file of `--snapshot` and `--registry`, named by its digest or a prefix of it, with
  /// `sha256:` before the digits or without.
  final class Digest implements Form<DigestPrefix> {
    @Override
    public Optional<DigestPrefix> read(String text) {
      return DigestPrefix.parse(text);
    }

    @Override
    public String accepts() {
      return "A stored file is named by 1 to 64 lowercase hexadecimal digits of its digest, with"
          + " `sha256:` before them or without.";
    }

    @Override
    public String example() {
      return "sha256:1a2b3c";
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

    @Override
    public String accepts() {
      return "A scene is named by its whole digest: 64 lowercase hexadecimal digits.";
    }

    @Override
    public String example() {
      return "0123456789abcdef".repeat(4);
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

    @Override
    public String accepts() {
      return new Digest().accepts();
    }

    @Override
    public String example() {
      return new Digest().example();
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

    @Override
    public String accepts() {
      return "A stage is a whole number of cells from 1 to "
          + Engine.MAX_STAGE_CELLS
          + ", with no sign and no leading zero.";
    }

    @Override
    public String example() {
      return "100000";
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

    @Override
    public String accepts() {
      return "A time limit is a whole number and then `s`, `m` or `h`, from `1s` to `24h`.";
    }

    @Override
    public String example() {
      return "10m";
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

    @Override
    public String accepts() {
      return "A view name is a lowercase letter and then lowercase letters, digits and `_`.";
    }

    @Override
    public String example() {
      return "entrance";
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

    @Override
    public String accepts() {
      return "A game version is 1 to 64 ASCII letters, digits, `.`, `_` or `-`, and starts with a"
          + " letter or a digit.";
    }

    @Override
    public String example() {
      return "1.21.4";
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

    @Override
    public String accepts() {
      return "A corner is `x,y,z`: three whole numbers of 32 bits, joined by commas with no spaces.";
    }

    @Override
    public String example() {
      return "0,64,0";
    }
  }

  /// A value that is any text but none, such as a path of `ae assets build`. Which files the paths
  /// name is known only once the run reads them.
  final class NonEmpty implements Form<String> {
    @Override
    public Optional<String> read(String text) {
      return text.isEmpty() ? Optional.empty() : Optional.of(text);
    }

    @Override
    public String accepts() {
      return "A path here may not be empty.";
    }

    @Override
    public String example() {
      return "build/example";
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

    @Override
    public String accepts() {
      return "An orbit is whole degrees from 0 to 359.";
    }

    @Override
    public String example() {
      return "90";
    }
  }

  /// The value of `ae render --tilt`: whole degrees from -90 to 90.
  final class Tilt implements Form<Integer> {
    private static final Pattern FORM = Pattern.compile("-?[0-9]+");

    @Override
    public Optional<Integer> read(String text) {
      return bounded(text, FORM, -90, 90);
    }

    @Override
    public String accepts() {
      return "A tilt is whole degrees from -90 to 90.";
    }

    @Override
    public String example() {
      return "-15";
    }
  }

  /// The value of `ae render --distance`: a whole percent from 1 to 400.
  final class Distance implements Form<Integer> {
    private static final Pattern FORM = Pattern.compile("[0-9]+");

    @Override
    public Optional<Integer> read(String text) {
      return bounded(text, FORM, 1, 400);
    }

    @Override
    public String accepts() {
      return "A distance is a whole percent from 1 to 400.";
    }

    @Override
    public String example() {
      return "150";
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

    @Override
    public String accepts() {
      return "A shift is `x,y,z`: three whole numbers of cells joined by commas, each from -"
          + RenderCamera.SHIFT_LIMIT
          + " to "
          + RenderCamera.SHIFT_LIMIT
          + ".";
    }

    @Override
    public String example() {
      return "0,4,0";
    }
  }

  /// The value of `ae render --image`: the name of an [ImageKind].
  final class Image implements Form<ImageKind> {
    @Override
    public Optional<ImageKind> read(String text) {
      return ImageKind.parse(text);
    }

    @Override
    public String accepts() {
      return "An image is `after`, `before` or `change`.";
    }

    @Override
    public String example() {
      return "after";
    }
  }

  /// The value of `ae update --notice`.
  final class Notice implements Form<UpdateNotice.Setting> {
    @Override
    public Optional<UpdateNotice.Setting> read(String text) {
      return switch (text) {
        case "on" -> Optional.of(UpdateNotice.Setting.ON);
        case "off" -> Optional.of(UpdateNotice.Setting.OFF);
        default -> Optional.empty();
      };
    }

    @Override
    public String accepts() {
      return "The notice is `on` or `off`.";
    }

    @Override
    public String example() {
      return "off";
    }
  }

  /// A whole number as picocli reads an `int` option that has no form of its own.
  final class WholeNumber implements Form<Integer> {
    @Override
    public Optional<Integer> read(String text) {
      try {
        return Optional.of(Integer.valueOf(text));
      } catch (NumberFormatException _) {
        return Optional.empty();
      }
    }

    @Override
    public String accepts() {
      return "The value is a whole number that fits in 32 bits.";
    }

    @Override
    public String example() {
      return "4";
    }
  }

  /// The name of `ae receipt note --by`, which the command checks itself.
  final class NoteName implements Form<String> {
    @Override
    public Optional<String> read(String text) {
      return Engine.isNoteName(text) ? Optional.of(text) : Optional.empty();
    }

    @Override
    public String accepts() {
      return "A name here is a lowercase letter and then at most 63 lowercase letters, digits, `_`"
          + " and `-`.";
    }

    @Override
    public String example() {
      return "sam";
    }
  }

  /// The value of `ae world create --dimension`, which the command checks itself.
  final class Dimension implements Form<String> {
    @Override
    public Optional<String> read(String text) {
      return ResourceLocation.isValid(text) ? Optional.of(text) : Optional.empty();
    }

    @Override
    public String accepts() {
      return "A dimension is a namespace, `:` and a path, in lowercase.";
    }

    @Override
    public String example() {
      return "minecraft:overworld";
    }
  }

  /// The assembly a world command makes. Some names are taken by a world's own directories.
  final class AssemblyName implements Form<String> {
    private static final List<String> RESERVED = List.of("shared", "receipts", "index");

    @Override
    public Optional<String> read(String text) {
      return new Name().read(text).filter(name -> !RESERVED.contains(name));
    }

    @Override
    public String accepts() {
      return "An assembly name is a lowercase letter and then lowercase letters, digits and `_`,"
          + " other than `shared`, `receipts` and `index`.";
    }

    @Override
    public String example() {
      return "harbor";
    }
  }

  /// A `--render` of `ae receipt note`: an image in the renders of the plan the note is for.
  ///
  /// @param plan the plan's id
  /// @param rollback whether the note is for the rollback, which takes the before images
  /// @param accepted the command's own test of a render, which depends on how much of the site it
  ///   has read
  record NoteRender(String plan, boolean rollback, Predicate<String> accepted)
      implements Form<String> {
    @Override
    public Optional<String> read(String text) {
      return Optional.of(text).filter(accepted);
    }

    @Override
    public String accepts() {
      return rollback
          ? "A note of a rollback takes the before images in this plan's renders."
          : "A render is an image in this plan's renders, as `ae render` writes it.";
    }

    @Override
    public String example() {
      return ".ae-world/plans/" + plan + "/renders/iso." + (rollback ? "before" : "after") + ".png";
    }
  }
}
