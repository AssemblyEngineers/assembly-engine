package org.assemblyengine.engine.render.scene;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Optional;
import java.util.function.Supplier;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.editor.DesignCells;
import org.assemblyengine.engine.editor.RetainedCompile;
import org.assemblyengine.engine.editor.SceneReply;

/// Answers `ae/scene/designCells`: the cells every element of the retained compile plans to set in
/// a box, as runs along X, written to a file in the site's scene store.
///
/// The checks are made in a fixed order and the first that fails is the refusal: the shape of the
/// parameters, the box, the compile, and the store. A refusal writes nothing.
public final class DesignCellsRequest {
  /// The method of the request, which a finding names it by.
  public static final String METHOD = "ae/scene/designCells";

  private DesignCellsRequest() {}

  /// Parameters of the right shape: the compile asked for and the box.
  private record Asked(String compile, SceneParams.Box box) {}

  /// Answers a request for the retained compile of the session, if one bound.
  ///
  /// @param site the site directory, which holds the scene store
  /// @param params the request's parameters
  /// @param retained the latest bound compile of the session, or none
  /// @throws EngineIoException when the file cannot be written
  public static SceneReply answer(Path site, JsonValue params, RetainedCompile retained)
      throws EngineIoException {
    return answer(site, params, () -> retained);
  }

  /// Answers a request, obtaining the retained compile after the preceding checks pass.
  public static SceneReply answer(Path site, JsonValue params, Supplier<RetainedCompile> retained)
      throws EngineIoException {
    return answer(new SceneStore(site), params, retained);
  }

  /// Use the selected store for every response, including cached design cells.
  public static SceneReply answer(
      SceneStore store, JsonValue params, Supplier<RetainedCompile> retained)
      throws EngineIoException {
    Optional<Asked> shape = shape(params);
    if (shape.isEmpty()) {
      return SceneReply.invalid();
    }

    Asked asked = shape.orElseThrow();
    Optional<DesignCells.Region> box = asked.box().region();
    if (box.isEmpty()) {
      return SceneReply.refusal(Cause.REGION, METHOD);
    }

    return switch (RetainedDesign.of(retained.get(), asked.compile(), METHOD)) {
      case RetainedDesign.Refused refused -> refused.reply();
      case RetainedDesign.Found found -> write(store, found, box.orElseThrow());
    };
  }

  /// Writes the cells of the compile inside the region, unless the store holds a link.
  private static SceneReply write(
      SceneStore store, RetainedDesign.Found found, DesignCells.Region region)
      throws EngineIoException {
    if (store.hasLink()) {
      return SceneReply.refusal(Cause.STORE_IS_LINK, METHOD);
    }

    DesignCells inside = found.cells().get().within(region);
    byte[] bytes = DesignCellsFile.file(region, inside);
    String digest = Fingerprint.of(bytes).digits();
    SceneStore.Placed placed = store.place(SceneStore.Folder.CELLS, digest, bytes);

    return new SceneReply.Result(result(found.compile(), placed, inside.runs().size()));
  }

  /// The result of a request: the compile's status beside the file and its count of runs.
  private static JsonValue result(
      RetainedCompile.Bound compile, SceneStore.Placed placed, int runs) {
    var members = new LinkedHashMap<String, JsonValue>();
    members.put("built", placed.built() ? JsonBoolean.TRUE : JsonBoolean.FALSE);
    members.put("compile", new JsonString(compile.identity()));
    members.put("path", new JsonString(placed.path()));
    members.put("runs", new JsonInteger(runs));
    members.put("stale", compile.stale() ? JsonBoolean.TRUE : JsonBoolean.FALSE);
    members.put("versions", RetainedDesign.versions(compile));

    return new JsonObject(members);
  }

  /// The compile and the box of parameters that are an object of exactly `compile`, a compile
  /// identity, and `region`, a box, or nothing when they are not.
  private static Optional<Asked> shape(JsonValue params) {
    if (!(params instanceof JsonObject object)
        || object.members().size() != 2
        || !(object.members().get("compile") instanceof JsonString(String compile))
        || !SceneParams.isIdentity(compile)) {
      return Optional.empty();
    }

    return Optional.ofNullable(object.members().get("region"))
        .flatMap(SceneParams::box)
        .map(box -> new Asked(compile, box));
  }
}
