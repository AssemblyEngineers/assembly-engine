package org.assemblyengine.engine.language;

import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import org.assemblyengine.engine.command.ResourceLocation;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.FindingCells;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.SocketFacts;
import org.assemblyengine.engine.language.Site.MemberValue;
import org.assemblyengine.engine.language.syntax.Numbers;
import org.assemblyengine.engine.language.syntax.SourceText;
import org.assemblyengine.engine.language.syntax.Syntax.IntegerValue;
import org.assemblyengine.engine.language.syntax.Syntax.ListValue;
import org.assemblyengine.engine.language.syntax.Syntax.Member;
import org.assemblyengine.engine.language.syntax.Syntax.NumberValue;
import org.assemblyengine.engine.language.syntax.Syntax.Placeholder;
import org.assemblyengine.engine.language.syntax.Syntax.RecordValue;
import org.assemblyengine.engine.language.syntax.Syntax.Scalar;
import org.assemblyengine.engine.language.syntax.Syntax.StringValue;
import org.assemblyengine.engine.language.syntax.Syntax.Value;
import org.assemblyengine.engine.language.syntax.Syntax.WordValue;
import org.assemblyengine.engine.schema.Forms;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.space.Position;

/// The checks of the binding stage that look at one member's value and nothing else: whether it is
/// of the type its field asks for, and whether it spells a value the language accepts. Each check
/// returns the value it accepts or the one finding it raises, so [Binder] decides where the
/// findings go and owns the walk over blocks and members.
///
/// A value of the wrong type has the `wrong_type` cause and no other, so a check that finds the
/// type wrong never also judges what the value spells.
final class MemberChecks {
  // A bare word, which the grammar calls a `Name`.
  private static final Pattern WORD_SYNTAX = Pattern.compile("[a-z][a-z0-9_]*");
  // The most characters a block state property name or value holds in a plan, which the sync
  // protocol checks, so binding refuses longer ones rather than leaving them to fail there.
  static final int MAX_PROPERTY_TEXT = 64;
  private static final String SUPPORTED_LANGUAGE = "1";
  private static final String IN_PLACE = "in_place";

  private MemberChecks() {}

  /// The finding for a value that is not the type its member asks for.
  static Finding wrongType(SourceText source, Member member) {
    return value(source, member, member.value().offset(), Cause.WRONG_TYPE);
  }

  /// The finding for a value of the right type that the language does not accept, placed at an
  /// offset in the file.
  static Finding value(SourceText source, Member member, int offset, Cause cause) {
    return new Finding.Named(Code.VALUE, cause, Positions.at(source, offset), member.name().text());
  }

  /// Checks that a value is a string, of any spelling.
  static Outcome<MemberValue> string(SourceText source, Member member) {
    if (!(member.value() instanceof StringValue string)) {
      return refused(wrongType(source, member));
    }

    return accepted(new MemberValue.TextValue(string.text()));
  }

  /// Checks that a value is a list of strings, which may be empty. A word in it is a value of the
  /// wrong type, found once for each word.
  static Outcome<MemberValue> listOfStrings(SourceText source, Member member) {
    Optional<List<Scalar>> items = textItems(member);
    if (items.isEmpty()) {
      return refused(wrongType(source, member));
    }

    List<Finding> words = wordItems(source, member, items.get());
    if (!words.isEmpty()) {
      return new Outcome.Refused<>(words);
    }

    List<String> texts = items.get().stream().map(item -> ((StringValue) item).text()).toList();
    return accepted(new MemberValue.TextsValue(texts));
  }

  /// The strings of a member whose value is a list of strings, in order, and none when the value is
  /// anything else, a word among the items included.
  static Optional<List<StringValue>> strings(Member member) {
    if (!(member.value() instanceof ListValue list)
        || !list.items().stream().allMatch(StringValue.class::isInstance)) {
      return Optional.empty();
    }

    return Optional.of(list.items().stream().map(StringValue.class::cast).toList());
  }

  /// The items of a member whose value is a list of strings and words, in order, and none when the
  /// value is anything else.
  static Optional<List<Scalar>> textItems(Member member) {
    if (!(member.value() instanceof ListValue list)
        || !list.items().stream()
            .allMatch(item -> item instanceof StringValue || item instanceof WordValue)) {
      return Optional.empty();
    }

    return Optional.of(list.items().stream().map(Scalar.class::cast).toList());
  }

  /// A finding of the wrong type at each word among the items of a list of strings.
  static List<Finding> wordItems(SourceText source, Member member, List<Scalar> items) {
    return items.stream()
        .filter(WordValue.class::isInstance)
        .map(word -> value(source, member, word.offset(), Cause.WRONG_TYPE))
        .toList();
  }

  /// The finding for a string where the member takes a word.
  private static Finding quotedWord(SourceText source, Member member, StringValue string) {
    return value(source, member, string.offset(), Cause.QUOTED_WORD);
  }

  /// Checks that a value is an integer.
  static Outcome<MemberValue> integer(SourceText source, Member member) {
    if (!(member.value() instanceof IntegerValue integer)) {
      return refused(wrongType(source, member));
    }

    return accepted(new MemberValue.IntegerValue(Long.parseLong(integer.text())));
  }

  /// Checks that a value is an integer, a decimal or a fraction. The syntax stage has already
  /// refused one that does not fit 64 bits, so its reduced parts are `long`s.
  static Outcome<MemberValue> number(SourceText source, Member member) {
    Optional<String> spelling =
        switch (member.value()) {
          case IntegerValue integer -> Optional.of(integer.text());
          case NumberValue number -> Optional.of(number.text());
          case StringValue _, WordValue _, ListValue _, RecordValue _, Placeholder _ ->
              Optional.empty();
        };
    if (spelling.isEmpty()) {
      return refused(wrongType(source, member));
    }

    Numbers.Reduced reduced = Numbers.reduced(spelling.get()).orElseThrow();
    var value =
        new Rational(reduced.numerator().longValueExact(), reduced.denominator().longValueExact());
    return accepted(new MemberValue.NumberValue(value));
  }

  /// Checks that a value is a list of three integers.
  static Optional<Finding> point(SourceText source, Member member) {
    return Shapes.position(member.value()).isPresent()
        ? Optional.empty()
        : Optional.of(wrongType(source, member));
  }

  /// Checks that every item is a position.
  static Outcome<MemberValue> positions(SourceText source, Member member) {
    if (!(member.value() instanceof ListValue list)) {
      return refused(wrongType(source, member));
    }

    List<Position> positions =
        list.items().stream().flatMap(item -> Shapes.position(item).stream()).toList();
    if (positions.size() != list.items().size()) {
      return refused(wrongType(source, member));
    }

    return accepted(new MemberValue.PositionsValue(positions));
  }

  /// Checks that a value is a list whose items are each an integer, which may be empty. The syntax
  /// stage has already refused an integer that does not fit 64 bits.
  static Outcome<MemberValue> integers(SourceText source, Member member) {
    if (!(member.value() instanceof ListValue list)
        || !list.items().stream().allMatch(IntegerValue.class::isInstance)) {
      return refused(wrongType(source, member));
    }

    List<Long> values =
        list.items().stream().map(item -> Long.parseLong(((IntegerValue) item).text())).toList();
    return accepted(new MemberValue.IntegersValue(values));
  }

  /// Checks that a value is a word that is one of the words a choice declares. A string is a quoted
  /// word and is judged no further.
  static Outcome<MemberValue> choice(SourceText source, Member member, List<String> choices) {
    return choice(source, member, choices, Optional.empty());
  }

  static Outcome<MemberValue> choice(SourceText source, Member member, List<String> choices,
      Optional<SocketFacts> socket) {
    if (member.value() instanceof StringValue string) {
      return refused(quotedWord(source, member, string));
    }
    if (!(member.value() instanceof WordValue word)) {
      return refused(wrongType(source, member));
    }

    if (!choices.contains(word.text())) {
      Place place = Positions.at(source, word.offset());
      if (socket.isPresent()) {
        return refused(new Finding.Named(Code.CHOICE, Cause.UNSUPPORTED_CHOICE, place,
            member.name().text(), FindingCells.NONE, socket.orElseThrow().unsupported(word.text())));
      }
      return refused(
          new Finding.Named(Code.CHOICE, Cause.UNSUPPORTED_CHOICE, place, member.name().text()));
    }
    return accepted(new MemberValue.ChoiceValue(word.text()));
  }

  /// Checks that a box with exactly one `min` and one `max`, each a position, is not inverted. A
  /// box without that shape is left alone, so one mistake raises one finding.
  static Optional<Finding> invertedBox(SourceText source, Member member, RecordValue box) {
    if (!Shapes.inverted(box)) {
      return Optional.empty();
    }

    return Optional.of(value(source, member, member.name().offset(), Cause.INVERTED_BOX));
  }

  /// Checks that a `language` value is the integer 1, the only language version.
  static Optional<Finding> language(SourceText source, Member member) {
    return switch (member.value()) {
      case IntegerValue integer when integer.text().equals(SUPPORTED_LANGUAGE) -> Optional.empty();
      case IntegerValue integer ->
          Optional.of(value(source, member, integer.offset(), Cause.UNSUPPORTED_LANGUAGE));
      case StringValue _, WordValue _, NumberValue _, ListValue _, RecordValue _, Placeholder _ ->
          Optional.of(wrongType(source, member));
    };
  }

  /// Checks that an `adopt` value is the word `in_place`, the only way to adopt.
  static Outcome<MemberValue> adoption(SourceText source, Member member) {
    if (member.value() instanceof StringValue string) {
      return refused(quotedWord(source, member, string));
    }
    if (!(member.value() instanceof WordValue word)) {
      return refused(wrongType(source, member));
    }

    if (!word.text().equals(IN_PLACE)) {
      return refused(value(source, member, word.offset(), Cause.UNSUPPORTED_ADOPTION));
    }
    return accepted(new MemberValue.TextValue(word.text()));
  }

  /// Checks that a value of a property of a `properties` member is a bare word or a whole number
  /// without a sign, and gives its text. A string that would be a bare word is a quoted word, and
  /// any other string, a negative number or a value of another type is of the wrong type.
  static Optional<String> propertyValue(
      SourceText source, Member property, List<Finding> findings) {
    Value value = property.value();
    if (value instanceof WordValue word && word.text().length() <= MAX_PROPERTY_TEXT) {
      return Optional.of(word.text());
    }
    if (value instanceof IntegerValue integer
        && !integer.text().startsWith("-")
        && integer.text().length() <= MAX_PROPERTY_TEXT) {
      return Optional.of(integer.text());
    }

    // Removing the quotes of a string longer than the limit would only lead to wrong_type.
    if (value instanceof StringValue string
        && WORD_SYNTAX.matcher(string.text()).matches()
        && string.text().length() <= MAX_PROPERTY_TEXT) {
      findings.add(quotedWord(source, property, string));
    } else {
      findings.add(wrongType(source, property));
    }
    return Optional.empty();
  }

  /// Checks that a `look` value is the word `top` or `iso`, the looks `ae render` draws.
  static Outcome<MemberValue> look(SourceText source, Member member) {
    if (member.value() instanceof StringValue string) {
      return refused(quotedWord(source, member, string));
    }
    if (!(member.value() instanceof WordValue word)) {
      return refused(wrongType(source, member));
    }

    if (!Language.KERNEL_VIEWS.contains(word.text())) {
      return refused(value(source, member, word.offset(), Cause.UNSUPPORTED_LOOK));
    }
    return accepted(new MemberValue.TextValue(word.text()));
  }

  /// Checks that a value is a string holding a resource id. Its length is checked here too, since
  /// the content that cells are made of takes no longer id and would fail far from the member.
  static Outcome<MemberValue> resourceId(SourceText source, Member member) {
    if (!(member.value() instanceof StringValue string)) {
      return refused(wrongType(source, member));
    }

    if (!ResourceLocation.isValid(string.inner())) {
      return refused(value(source, member, string.offset(), Cause.MALFORMED_RESOURCE_ID));
    }
    return accepted(new MemberValue.ResourceIdValue(string.inner()));
  }

  /// Checks that a value is a list of words, which may be empty, and gives a finding for every
  /// string among them, which is a quoted word. Whether an element of that name exists is for
  /// lowering to find.
  static Outcome<MemberValue> elements(SourceText source, Member member) {
    Optional<List<Scalar>> items = textItems(member);
    if (items.isEmpty()) {
      return refused(wrongType(source, member));
    }

    List<Finding> quoted =
        items.get().stream()
            .filter(StringValue.class::isInstance)
            .map(string -> quotedWord(source, member, (StringValue) string))
            .toList();
    if (!quoted.isEmpty()) {
      return new Outcome.Refused<>(quoted);
    }

    return accepted(
        new MemberValue.ElementsValue(
            items.get().stream().map(item -> ((WordValue) item).text()).toList()));
  }

  /// Checks that a value is a word, which is a `Name` by the grammar. A string is a quoted word and
  /// is judged no further. Whether a block or a slot of that name exists is for lowering to find.
  ///
  /// @param valueOf makes the value of the name
  static Outcome<MemberValue> name(
      SourceText source, Member member, Function<String, MemberValue> valueOf) {
    if (member.value() instanceof StringValue string) {
      return refused(quotedWord(source, member, string));
    }
    if (!(member.value() instanceof WordValue word)) {
      return refused(wrongType(source, member));
    }

    return accepted(valueOf.apply(word.text()));
  }

  /// Checks that a value is a string that names a data file. A path of segments, each a `Name` and
  /// an optional extension, names a regular file under the `data/` of the site, or of the library
  /// whose design file holds the member. A library's id and a colon before the path name a file of
  /// that library instead. A string that is malformed is not looked for.
  ///
  /// @param isDataFile says whether a path relative to the site is a regular file of the site
  static Outcome<MemberValue> dataFile(
      SourceText source, Member member, Kinds kinds, Predicate<String> isDataFile) {
    if (!(member.value() instanceof StringValue string)) {
      return refused(wrongType(source, member));
    }

    String written = string.text();
    Place place = Positions.at(source, string.offset());
    if (LibraryPath.meant(written)) {
      return libraryFile(written, place, kinds, isDataFile);
    }
    if (!dataPath(written)) {
      return refused(dataFileFinding(Cause.MALFORMED_PATH, place, written));
    }

    String inSite = kinds.dataFile(source.path(), written);
    if (SiteDirectory.privateStore(inSite) || !isDataFile.test(inSite)) {
      return refused(dataFileFinding(Cause.MISSING, place, written));
    }
    return accepted(new MemberValue.DataFileValue(inSite));
  }

  /// Checks a member that names a kit as [#dataFile] checks a data file, after refusing a well
  /// formed path, of a library or not, that no kit file has, since nothing else would check that
  /// file as a kit.
  static Outcome<MemberValue> kitFile(
      SourceText source, Member member, Kinds kinds, Predicate<String> isDataFile) {
    if (member.value() instanceof StringValue string
        && wellFormed(string.text())
        && !Formatter.isKit(string.text())) {
      Place place = Positions.at(source, string.offset());
      return refused(dataFileFinding(Cause.NOT_A_KIT, place, string.text()));
    }
    return dataFile(source, member, kinds, isDataFile);
  }

  /// Whether a string has the form of one that names a data file, of a library or not.
  private static boolean wellFormed(String written) {
    return LibraryPath.meant(written) ? LibraryPath.read(written).isPresent() : dataPath(written);
  }

  /// Whether a string has the form of a path below `data/`.
  static boolean dataPath(String path) {
    return Forms.DATA_PATH.matcher(path).matches();
  }

  /// Checks a string with a colon. An id the lock does not name has no directory to look in.
  static Outcome<MemberValue> libraryFile(
      String written, Place place, Kinds kinds, Predicate<String> isDataFile) {
    Optional<LibraryPath> named = LibraryPath.read(written);
    if (named.isEmpty()) {
      return refused(dataFileFinding(Cause.MALFORMED_PATH, place, written));
    }
    String directory = kinds.libraryIds().get(named.get().library());
    if (directory == null) {
      return refused(dataFileFinding(Cause.UNLOCKED_LIBRARY, place, written));
    }

    Optional<String> file = named.get().file(directory).filter(isDataFile);
    if (file.isEmpty()) {
      return refused(dataFileFinding(Cause.MISSING, place, written));
    }
    return accepted(new MemberValue.DataFileValue(file.get()));
  }

  /// A finding about the file a string names, which it names as written.
  private static Finding dataFileFinding(Cause cause, Place place, String written) {
    return new Finding.Named(Code.DATA_FILE, cause, place, written);
  }

  private static Outcome<MemberValue> accepted(MemberValue value) {
    return new Outcome.Done<>(value);
  }

  private static Outcome<MemberValue> refused(Finding finding) {
    return new Outcome.Refused<>(List.of(finding));
  }
}
