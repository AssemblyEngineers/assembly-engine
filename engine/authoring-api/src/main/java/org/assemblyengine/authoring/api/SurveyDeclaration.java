package org.assemblyengine.authoring.api;

import java.util.List;
import java.util.Objects;
import java.util.function.Function;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.MemberPresentation;
import org.assemblyengine.extension.api.Name;

/// A named survey, the settings it takes and the callback that proposes data files and elements.
///
/// A setting is a member of type `INTEGER`, `NUMBER`, `CHOICE`, `RESOURCE_ID` or `NAME`, required
/// or optional. A setting of type `NAME` is made with [Member#openName(Name, Name)], whose scope
/// means nothing here. A setting can have the presentation a member of a kind can have, without
/// `inherits`, `group`, `singular`, `footprint` and `closedWhen`. The engine checks the
/// presentation when the survey is registered.
///
/// @param name the survey's name, unique among the surveys of its component
/// @param settings the settings in the order declared, at most 32 and no two of one name
/// @param presentation the display facts and fallbacks of the settings that have any
/// @param surveyor the callback that reads the world and proposes
/// @since 0.2.5
public record SurveyDeclaration(
    Name name,
    List<Member> settings,
    List<MemberPresentation.Declaration> presentation,
    Surveyor surveyor) {
  private static final int MAX_SETTINGS = 32;

  /// Copies the lists and checks the settings.
  ///
  /// @throws NullPointerException when a part is null or a list holds null
  /// @throws IllegalArgumentException when there are more than 32 settings, two of one name, a
  ///   setting of another type, a name setting that is not open, or a choice whose words are not a
  ///   nonempty list of distinct names
  public SurveyDeclaration {
    Objects.requireNonNull(name, "a survey needs a name");
    settings = List.copyOf(Objects.requireNonNull(settings, "a survey needs its settings"));
    presentation =
        List.copyOf(Objects.requireNonNull(presentation, "a survey needs its presentation"));
    Objects.requireNonNull(surveyor, "a survey declaration needs its surveyor");
    if (settings.size() > MAX_SETTINGS) {
      throw new IllegalArgumentException("a survey takes at most 32 settings");
    }
    Checks.distinct(settings, Member::name, "the survey " + name.text() + " declares the setting ");
    settings.forEach(SurveyDeclaration::check);
  }

  /// Declares a survey whose settings have no presentation.
  ///
  /// @param name the survey's name
  /// @param settings the settings in the order declared
  /// @param surveyor the callback that reads the world and proposes
  /// @throws NullPointerException when a part is null or the list holds null
  /// @throws IllegalArgumentException when the settings are refused
  public SurveyDeclaration(Name name, List<Member> settings, Surveyor surveyor) {
    this(name, settings, List.of(), surveyor);
  }

  /// Refuses a setting that a request cannot give a value of.
  private static void check(Member setting) {
    String name = setting.name().text();
    switch (setting.type()) {
      case INTEGER, NUMBER, RESOURCE_ID -> {}
      case CHOICE -> checkWords(setting);
      case NAME -> {
        if (setting.names().orElseThrow().use() != Member.LocalNames.Use.OPEN) {
          throw new IllegalArgumentException(
              "the name setting " + name + " neither defines nor refers to a name");
        }
      }
      case BOX, ELEMENT, ELEMENTS, DATA_FILE, POSITIONS, RECORDS, INTEGERS ->
          throw new IllegalArgumentException(
              "the setting " + name + " cannot be of type " + setting.type());
    }
  }

  /// Registration of a kind's member holds a choice to the same words, so a design and a request
  /// spell them alike.
  private static void checkWords(Member setting) {
    String name = setting.name().text();
    if (setting.choices().isEmpty()) {
      throw new IllegalArgumentException("the choice " + name + " has no word");
    }
    Checks.distinct(setting.choices(), Function.identity(), "the choice " + name + " has ");
    setting.choices().forEach(Name::new);
  }
}
