package org.assemblyengine.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Setting;
import org.assemblyengine.extension.api.SettingsDeclaration;

/// A settings case: the components of a site, whether the site uses each, the group each registers
/// with its settings, the site's blocks, and the reads a solver makes, each with what it gives. The
/// settings are integers, since the read rules do not depend on a setting's type.
final class SettingsCases {
  private SettingsCases() {}

  static void run(List<String> facts, List<String> reads) {
    var used = new LinkedHashMap<String, Boolean>();
    var groups = new TreeMap<String, String>();
    var members = new TreeMap<String, List<Member>>();
    var blocks = new TreeMap<String, Map<String, JsonValue>>();
    for (String fact : facts) {
      String[] fields = fact.split(" ", -1);
      switch (fields[0]) {
        case "component" -> used.put(fields[1], fields[2].equals("used"));
        case "group" -> groups.put(fields[1], fields[2]);
        case "setting" ->
            members
                .computeIfAbsent(fields[1], _ -> new ArrayList<>())
                .add(
                    new Member(
                        new Name(fields[2]),
                        Member.Type.INTEGER,
                        fields[3].equals("required")
                            ? Member.Presence.REQUIRED
                            : Member.Presence.OPTIONAL,
                        List.of()));
        case "block" -> {
          var values = new TreeMap<String, JsonValue>();
          for (int i = 2; i < fields.length; i++) {
            String[] pair = fields[i].split("=", 2);
            values.put(pair[0], new JsonInteger(Long.parseLong(pair[1])));
          }
          blocks.put(fields[1], values);
        }
        default -> throw new AssertionError("no fact " + fact);
      }
    }

    var components = new ArrayList<SiteSettings.Component>();
    used.forEach((id, isUsed) ->
        components.add(
            new SiteSettings.Component(
                id,
                isUsed,
                Optional.ofNullable(groups.get(id))
                    .map(group ->
                        new SettingsDeclaration(
                            new Name(group), members.getOrDefault(id, List.of()))))));
    var settings = new SiteSettings(components, blocks);

    for (String read : reads) {
      String[] fields = read.split(" ", 4);
      assertEquals(fields[3], given(settings, fields, fields[3]), "the read " + read);
    }
  }

  /// What a read gives: a value, or the class of what it threw, with the message when the case
  /// names one.
  private static String given(SiteSettings settings, String[] fields, String expected) {
    try {
      Setting setting = settings.setting(new Name(fields[0]), new Name(fields[1]));
      return fields[2].equals("has")
          ? Boolean.toString(setting.has())
          : Long.toString(setting.integer());
    } catch (RuntimeException thrown) {
      String name = thrown.getClass().getSimpleName();
      return expected.startsWith(name + " ") ? name + " " + thrown.getMessage() : name;
    }
  }
}
