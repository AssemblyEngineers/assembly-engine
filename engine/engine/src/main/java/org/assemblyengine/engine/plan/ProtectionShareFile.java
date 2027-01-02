package org.assemblyengine.engine.plan;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.plan.ProtectionShare.Guard;
import org.assemblyengine.engine.reader.Abort;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.reader.Refusal;
import org.assemblyengine.engine.schema.PositionJson;
import org.assemblyengine.engine.schema.Tree;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.world.Coordinates;

/// Both the inventory and the contents are required. In particular, an empty share must remain
/// distinguishable from a missing share and a first plan.
final class ProtectionShareFile {
  static final String PATH = ".ae-world/protection-shares.json";
  private static final long FORMAT = 1;

  private ProtectionShareFile() {}

  /// Cover the inventory as a whole so losing both entries for a share is detectable.
  static byte[] write(ProtectionShares record) {
    var published = new TreeMap<String, JsonValue>();
    var shares = new TreeMap<String, JsonValue>();
    record
        .shares()
        .forEach((name, share) -> {
          var body = share(share);
          shares.put(name, body);
          published.put(name, new JsonString(Fingerprint.of(body).text()));
        });
    var fields = new TreeMap<String, JsonValue>();
    fields.put("format", JsonInteger.of(FORMAT));
    fields.put("published", new JsonObject(published));
    fields.put("shares", new JsonObject(shares));
    fields.put("world", new JsonString(record.world()));
    fields.put("fingerprint", new JsonString(Fingerprint.of(new JsonObject(fields)).text()));
    return CanonicalJson.write(new JsonObject(fields));
  }

  /// Use the same members as ordinary protections.json, including the world as the single server
  /// identity.
  static byte[] serverBytes(ProtectionShares record) {
    var list = record.serverList();
    return CanonicalJson.write(
        new JsonObject(
            Map.of("protections", boxes(list.boxes()), "site", new JsonString(list.site()))));
  }

  /// Keep preview coordinates in the same order and spelling as the server list.
  static JsonArray boxes(List<org.assemblyengine.sync.protocol.Box> source) {
    var boxes = new ArrayList<JsonValue>();
    for (var box : source) {
      boxes.add(
          new JsonObject(
              Map.of(
                  "dimension", new JsonString(box.dimension()),
                  "max", PositionJson.write(box.max()),
                  "min", PositionJson.write(box.min()))));
    }
    return new JsonArray(boxes);
  }

  /// Omit allows for unconditional boxes. An explicit empty list is invalid.
  private static JsonObject share(ProtectionShare share) {
    var protections = new ArrayList<JsonValue>();
    for (Guard guard : share.protections()) {
      var fields = new TreeMap<String, JsonValue>();
      fields.put("name", new JsonString(guard.name()));
      fields.put("min", PositionJson.write(guard.box().min()));
      fields.put("max", PositionJson.write(guard.box().max()));
      if (!guard.unconditional()) {
        var allowed = new ArrayList<JsonValue>();
        for (String name : guard.allows()) allowed.add(new JsonString(name));
        fields.put("allows", new JsonArray(allowed));
      }
      protections.add(new JsonObject(fields));
    }
    var body = new TreeMap<String, JsonValue>();
    body.put("dimension", new JsonString(share.dimension()));
    body.put("protections", new JsonArray(protections));
    if (!share.previous().isEmpty()) body.put("previous", boxes(share.previous()));
    return new JsonObject(body);
  }

  /// Check individual shares first so a damaged entry can name the assembly to plan again.
  static Reading<ProtectionShares> read(String world, byte[] bytes) {
    if (!(CanonicalJson.read(bytes) instanceof ReadResult.Accepted accepted)) {
      return refused(Cause.NOT_CANONICAL, PATH + " is not canonical JSON.");
    }
    var root = Tree.of(accepted.value(), Cause.INVALID_RECORD, PATH, PATH);
    try {
      root.object(List.of("format", "fingerprint", "published", "shares", "world"), List.of());
      root.member("format").integerBetween(FORMAT, FORMAT);
      if (!world.equals(root.member("world").string())) {
        throw root.member("world").mismatch("must match world " + world);
      }
      var published = root.member("published").entries();
      var shares = root.member("shares").entries();
      var checked = new TreeMap<String, ProtectionShare>();
      for (var entry : published.entrySet()) {
        String name = entry.getKey();
        var body = shares.get(name);
        if (body == null) return damaged(Cause.MISSING, name, "missing");
        try {
          if (!Fingerprint.of(body.value()).text().equals(entry.getValue().string())) {
            return damaged(Cause.FINGERPRINT_MISMATCH, name, "altered");
          }
          checked.put(name, readShare(name, body));
        } catch (Abort e) {
          var failure = e.refusal();
          return refused(failure.cause(), failure.reason() + ". Plan assembly " + name + " again.");
        }
      }
      for (String name : shares.keySet()) {
        if (!published.containsKey(name)) return damaged(Cause.INVALID_RECORD, name, "unlisted");
      }
      var fields = new TreeMap<>(((JsonObject) root.value()).members());
      fields.remove("fingerprint");
      if (!Fingerprint.of(new JsonObject(fields))
          .text()
          .equals(root.member("fingerprint").string())) {
        return refused(
            Cause.FINGERPRINT_MISMATCH,
            PATH
                + " has an altered inventory for world "
                + world
                + ". Check the protections for these assemblies: "
                + String.join(", ", published.keySet())
                + ".");
      }
      return new Reading.Accepted<>(root.build(() -> new ProtectionShares(world, checked)));
    } catch (Abort e) {
      return new Reading.Refused<>(e.refusal());
    }
  }

  /// Identify the assembly whose publication needs repair.
  private static Reading<ProtectionShares> damaged(Cause cause, String name, String reason) {
    return refused(
        cause,
        "The protections for assembly "
            + name
            + " are "
            + reason
            + ". Plan assembly "
            + name
            + " again.");
  }

  private static Reading<ProtectionShares> refused(Cause cause, String message) {
    return new Reading.Refused<>(new Refusal(cause, message, Optional.of(PATH)));
  }

  /// Check the shape before the model checks names, ordering and overlaps.
  private static ProtectionShare readShare(String name, Tree body) {
    body.object(List.of("dimension", "protections"), List.of("previous"));
    var dimension = body.member("dimension").resourceId();
    var guards = new ArrayList<Guard>();
    for (Tree node : body.member("protections").array()) {
      node.object(List.of("name", "min", "max"), List.of("allows"));
      var min = Coordinates.fromSync(node.member("min").position());
      var max = Coordinates.fromSync(node.member("max").position());
      var allowed = new ArrayList<String>();
      if (node.has("allows")) {
        for (Tree element : node.member("allows").array(1)) allowed.add(element.string());
      }
      guards.add(
          node.build(() -> new Guard(node.member("name").string(), new Box(min, max), allowed)));
    }
    var previous =
        body.has("previous")
            ? ProtectionsFile.boxes(body.member("previous"))
            : List.<org.assemblyengine.sync.protocol.Box>of();
    if (body.has("previous") && previous.isEmpty()) {
      throw body.member("previous").mismatch("must contain at least one box");
    }
    return body.build(() -> new ProtectionShare(name, dimension, guards, previous));
  }
}
