package org.assemblyengine.engine.registry;

import java.util.List;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.SettingsDeclaration;

/// Runs fixture declarations through component registration.
public final class JobsDeclarationFixtures {
  private JobsDeclarationFixtures() {}

  /// Returns the registration outcome for a solved-data declaration.
  public static String observe(String type, String presence, String location) {
    Member member;
    try {
      member =
          new Member(
              new Name("value"),
              Member.Type.valueOf(type),
              Member.Presence.valueOf(presence),
              List.of(),
              List.of(),
              Member.DataFileKind.SOLVED);
    } catch (IllegalArgumentException _) {
      return "constructor_error";
    }
    var recorder = new Recorder("fixture");
    switch (location) {
      case "member" ->
          recorder.elementKind(
              new ElementKind(
                  new Name("route"), List.of(member), List.of(), List.of(), _ -> List.of()));
      case "feature" ->
          recorder.elementKind(
              new ElementKind(
                  new Name("route"), List.of(), List.of(member), List.of(), _ -> List.of()));
      case "field" -> {
        var records =
            new Member(
                new Name("rows"),
                Member.Type.RECORDS,
                Member.Presence.REQUIRED,
                List.of(),
                List.of(member));
        recorder.elementKind(
            new ElementKind(
                new Name("route"), List.of(records), List.of(), List.of(), _ -> List.of()));
      }
      case "setting" ->
          recorder.settings(new SettingsDeclaration(new Name("settings"), List.of(member)));
      default -> throw new IllegalArgumentException("unknown declaration location " + location);
    }
    return recorder.refused().isEmpty() ? "accept" : recorder.refused().first().cause().text();
  }
}
