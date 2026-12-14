package org.assemblyengine.sync.protocol;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;

/// Valid bodies of every kind, written out as canonical JSON in the test source so that no test
/// depends on the code under test to say what a valid body is, and the edits that break them one
/// member at a time.
final class Bodies {
  // The SHA-256 of the text "a", the digest of the key "a" (FIPS 180-4 test vector), which a
  // transaction id is `tx-` followed by.
  static final String ID_OF_A =
      "tx-ca978112ca1bbdcafac231b39a23dc4da786eff8147c4e72b9807785afee48bb";

  static final String REQUEST =
      """
      {"dimension":"minecraft:overworld","key":"site-a:apply:0001",\
      "masks":{"minecraft:dirt":{"fields":[],"properties":[],\
      "transition":["minecraft:grass_block"]},\
      "minecraft:grass_block":{"fields":[["Items"]],"properties":["snowy"],\
      "transition":["minecraft:dirt"]}},"not_after_tick":100,\
      "units":[[{"at":[1,64,2],"expect":{"block":"minecraft:air","properties":{}},\
      "write":{"block":"minecraft:chest","payload":"CgAACQAFSXRlbXMAAAAAAAA=",\
      "properties":{"facing":"north"}}},\
      {"at":[2,64,2],"expect":{"block":"minecraft:dirt","properties":{}},\
      "write":{"block":"minecraft:stone","properties":{}}}],\
      [{"at":[3,64,2],"expect":{"block":"minecraft:air","properties":{}},\
      "write":{"block":"minecraft:stone","properties":{}}}]]}\
      """;

  // The request as a fidelity run, whose purpose sorts before units.
  static final String FIDELITY_REQUEST =
      REQUEST.replace(
          "\"not_after_tick\":100,", "\"not_after_tick\":100,\"purpose\":\"fidelity\",");

  static final String QUEUED =
      """
      {"cells":3,"id":"tx-ca978112ca1bbdcafac231b39a23dc4da786eff8147c4e72b9807785afee48bb",\
      "key":"a","state":"queued","written":0}\
      """;

  static final String RUNNING =
      """
      {"cells":3,"id":"tx-ca978112ca1bbdcafac231b39a23dc4da786eff8147c4e72b9807785afee48bb",\
      "key":"a","state":"running","written":2}\
      """;

  static final String RESTORING =
      """
      {"cells":3,"failure":{"code":"fault","message":"A batch broke.","places":[],"unlisted":0},\
      "id":"tx-ca978112ca1bbdcafac231b39a23dc4da786eff8147c4e72b9807785afee48bb",\
      "key":"a","state":"restoring","written":2}\
      """;

  static final String DONE =
      """
      {"cells":3,"finished_tick":9,\
      "id":"tx-ca978112ca1bbdcafac231b39a23dc4da786eff8147c4e72b9807785afee48bb",\
      "key":"a",\
      "request":"sha256:3d64df1ca5b7a2e9b5bf0a4bf8bc8f8af1e1d3ae94a2a7c5dc7d0ccbe48b8ab0",\
      "state":"done","written":3}\
      """;

  // A fidelity run that is done and cleaned up, with two cells that differ.
  static final String CLEANED =
      """
      {"cells":3,"cleanup":{"differing":[[1,64,1],[2,64,1]],"state":"restored"},\
      "finished_tick":9,\
      "id":"tx-ca978112ca1bbdcafac231b39a23dc4da786eff8147c4e72b9807785afee48bb",\
      "key":"a","purpose":"fidelity",\
      "request":"sha256:3d64df1ca5b7a2e9b5bf0a4bf8bc8f8af1e1d3ae94a2a7c5dc7d0ccbe48b8ab0",\
      "state":"done","written":3}\
      """;

  static final String FAILED =
      """
      {"cells":3,"failure":{"code":"fault","message":"A batch broke.","places":[],"unlisted":0},\
      "finished_tick":9,\
      "id":"tx-ca978112ca1bbdcafac231b39a23dc4da786eff8147c4e72b9807785afee48bb",\
      "key":"a","skipped":[[1,64,1],[2,64,1]],"state":"failed","written":2}\
      """;

  // A one-layer-high dimension: 256 cells a chunk, which the runs of the first chunk cover.
  static final String SNAPSHOT =
      """
      {"box":{"count_x":2,"count_z":1,"cx":0,"cz":0},\
      "chunks":[{"chunk":[0,0],"palette":[{"block":"minecraft:air","properties":{}},\
      {"block":"minecraft:stone","properties":{}}],"runs":[0,2048,1,2048],"status":"ok"},\
      {"chunk":[1,0],"status":"unsafe"}],\
      "dimension":"minecraft:overworld","height":16,"min_y":0,"tick":5}\
      """;

  static final String INFO =
      """
      {"dimensions":[{"height":384,"id":"minecraft:overworld","min_y":-64},\
      {"height":256,"id":"minecraft:the_nether","min_y":0}],\
      "game":"1.20.1","mod":"0.1.0","protection_version":2,"protocol":"0.2.0","scratch_box":null,\
      "settings":{"backup_schedule":"daily","forceloaded":{"minecraft:overworld":[[1,0],[0,1]]},\
      "random_tick_speed":3,"saving":true,"tile_drops":true,"transaction_item_drops":false},\
      "tick":7}\
      """;

  static final String REGISTRY =
      """
      {"blocks":{"minecraft:grass_block":{"mod":"minecraft","states":{"default":{"snowy":"false"},\
      "properties":{"snowy":["false","true"]}},"traits":{"block_entity":false}},\
      "minecraft:lantern":{"mod":"minecraft","states":{"default":{"hanging":"false"},\
      "properties":{"hanging":["true","false"]}},"traits":{"block_entity":false,\
      "support":[{"direction":"up","when":{"hanging":"true"}},\
      {"direction":"down","when":{"hanging":"false"}}]}},\
      "minecraft:oak_slab":{"mod":"minecraft","states":{"default":{"type":"bottom"},\
      "properties":{"type":["top","bottom","double"]}},"traits":{"block_entity":false,\
      "sturdy":[{"faces":["up"],"when":{"type":"top"}},\
      {"faces":["down"],"when":{"type":"bottom"}},\
      {"faces":["down","up","north","south","west","east"],"when":{"type":"double"}}]}},\
      "minecraft:pumpkin":{"mod":"minecraft","states":{"default":{},"properties":{}},\
      "traits":{"block_entity":false,"connection_exception":true,\
      "sturdy":[{"faces":["down","up","north","south","west","east"],"when":{}}]}},\
      "minecraft:tall_grass":{"mod":"minecraft","states":{"default":{"half":"lower"},\
      "properties":{"half":["upper","lower"]}},"traits":{"block_entity":false,\
      "partner":[{"direction":"down","when":{"half":"upper"}},\
      {"direction":"up","when":{"half":"lower"}}],"replaceable":true,\
      "support":[{"direction":"down","when":{"half":"lower"}}]}}},\
      "game":"1.20.1","mods":{"minecraft":"1.20.1"}}\
      """;

  static final String REFUSAL =
      """
      {"code":"protected","message":"Cells lie in a protection.","places":[{"cell":[1,64,2]}],\
      "unlisted":0}\
      """;

  private Bodies() {}

  static <T> T accepted(Parsed<T> parsed) {
    if (parsed instanceof Parsed.Invalid<T> invalid) {
      throw new AssertionError("refused: " + invalid.refusal());
    }
    return ((Parsed.Accepted<T>) parsed).value();
  }

  /// The value a canonical JSON text holds, failing the test when the text is not canonical.
  static JsonValue json(String text) {
    ReadResult result = CanonicalJson.read(text.getBytes(StandardCharsets.UTF_8));
    if (result instanceof ReadResult.Accepted accepted) {
      return accepted.value();
    }
    throw new AssertionError("the test body is not canonical JSON: " + text);
  }

  static byte[] bytes(String text) {
    return text.getBytes(StandardCharsets.UTF_8);
  }

  /// The body with the value at a JSON Pointer replaced, or added when it is an absent member.
  static JsonValue with(String text, String pointer, String value) {
    return with(json(text), pointer, value);
  }

  /// The value with a second value at a JSON Pointer replaced, for two edits to one body.
  static JsonValue with(JsonValue body, String pointer, String value) {
    return replace(body, tokens(pointer), 0, json(value));
  }

  /// The body without the member or element at a JSON Pointer.
  static JsonValue without(String text, String pointer) {
    return replace(json(text), tokens(pointer), 0, null);
  }

  private static List<String> tokens(String pointer) {
    var tokens = new ArrayList<String>();
    for (String token : pointer.substring(1).split("/", -1)) {
      tokens.add(token.replace("~1", "/").replace("~0", "~"));
    }
    return tokens;
  }

  // A null replacement removes. Only the path to the edit is copied.
  private static JsonValue replace(
      JsonValue root, List<String> path, int depth, JsonValue replacement) {
    String token = path.get(depth);
    boolean last = depth == path.size() - 1;
    if (root instanceof JsonObject object) {
      var members = new LinkedHashMap<String, JsonValue>(object.members());
      if (last && replacement == null) {
        members.remove(token);
      } else {
        members.put(
            token, last ? replacement : replace(members.get(token), path, depth + 1, replacement));
      }
      return new JsonObject(members);
    }
    var elements = new ArrayList<JsonValue>(((JsonArray) root).elements());
    int index = Integer.parseInt(token);
    if (last && replacement == null) {
      elements.remove(index);
    } else if (last) {
      elements.set(index, replacement);
    } else {
      elements.set(index, replace(elements.get(index), path, depth + 1, replacement));
    }
    return new JsonArray(elements);
  }
}
