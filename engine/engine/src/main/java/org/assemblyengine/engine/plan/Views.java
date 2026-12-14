package org.assemblyengine.engine.plan;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.plan.directory.PlanPaths;
import org.assemblyengine.engine.schema.PositionJson;

/// What `views.json` holds: the views a site's `view` blocks declare, so that `ae render` can draw
/// one from the plan alone.
final class Views {
  /// The member of `views.json` that lists the entries.
  static final String ENTRIES = PlanPaths.VIEW_ENTRIES;

  private Views() {}

  /// The value of `views.json` for a site with a `view` block, and none for a site without one. The
  /// site's views are in code point order of their names, which is the order of the entries.
  static Optional<JsonValue> of(Site site) {
    if (site.views().isEmpty()) {
      return Optional.empty();
    }

    List<JsonValue> entries = site.views().stream().map(Views::entry).toList();

    var members = new LinkedHashMap<String, JsonValue>();
    members.put(ENTRIES, new JsonArray(entries));

    return Optional.of(new JsonObject(members));
  }

  /// The entry of a view: its box, its look and its name.
  private static JsonValue entry(Site.View view) {
    var box = new LinkedHashMap<String, JsonValue>();
    box.put("max", PositionJson.write(view.box().max()));
    box.put("min", PositionJson.write(view.box().min()));

    var members = new LinkedHashMap<String, JsonValue>();
    members.put("box", new JsonObject(box));
    members.put("look", new JsonString(view.look()));
    members.put("name", new JsonString(view.name()));

    return new JsonObject(members);
  }
}
