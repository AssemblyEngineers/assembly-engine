package org.assemblyengine.engine.render;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.command.ImageKind;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.reader.Abort;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.render.raster.Frame;
import org.assemblyengine.engine.render.raster.Scene;
import org.assemblyengine.engine.schema.PositionJson;
import org.assemblyengine.engine.schema.Tree;
import org.assemblyengine.sync.protocol.Position;

/// The record of a plan's renders, `renders/renders.json`: reading it against
/// `schemas/renders.schema.json` and writing it as canonical JSON.
final class RendersFile {
  /// The record's file name in `renders/`.
  static final String NAME = "renders.json";

  private static final Pattern PLAN_ID = Pattern.compile("p-[0-9a-f]{16}");
  private static final Pattern FINGERPRINT = Pattern.compile("sha256:[0-9a-f]{64}");
  private static final Pattern CAUSE = Pattern.compile("[a-z][a-z0-9_]*");
  private static final Pattern CODE = Pattern.compile("AE[1-8][0-9]{3}");
  private static final Pattern VIEW = Pattern.compile("[a-z][a-z0-9_]*");

  private RendersFile() {}

  /// An entry of `images`: a view and an image kind, and what became of them.
  sealed interface Entry permits Entry.Rendered, Entry.Failed {
    /// The name of the entry's view.
    String view();

    /// The entry's image kind.
    ImageKind image();

    /// The file name of the entry's image, `<view>.<image>.png`.
    default String imageName() {
      return view() + "." + image().text() + ".png";
    }

    /// The entries in the order the record lists them: code point order of the view, then of the
    /// image.
    Comparator<Entry> ORDER =
        Comparator.comparing(Entry::view, CodePointOrder.INSTANCE)
            .thenComparing(entry -> entry.image().text(), CodePointOrder.INSTANCE);

    /// A view whose image file was written.
    ///
    /// @param view the name of the view
    /// @param image the image kind
    /// @param assets the fingerprint of the asset archive the run read
    /// @param frame the frame of the view
    /// @param counts the counts of the scene's cells
    /// @param sha256 the fingerprint of the image file's bytes
    record Rendered(
        String view,
        ImageKind image,
        String assets,
        Frame frame,
        Scene.Counts counts,
        String sha256)
        implements Entry {}

    /// A view that has no pose.
    ///
    /// @param view the name of the view
    /// @param image the image kind
    /// @param failed the finding of the failure, whole as the compile reported it
    record Failed(String view, ImageKind image, JsonValue failed) implements Entry {}
  }

  /// The record: the plan it belongs to and its entries.
  ///
  /// @param planId the plan id the record names
  /// @param entries the entries in the order of the file
  record Manifest(String planId, List<Entry> entries) {}

  /// Reads the record's value against its schema.
  static Reading<Manifest> read(JsonValue value) {
    try {
      return new Reading.Accepted<>(manifest(value));
    } catch (Abort e) {
      return new Reading.Refused<>(e.refusal());
    }
  }

  /// Reads the checked members in their prescribed order.
  private static Manifest manifest(JsonValue value) {
    Tree root =
        Tree.of(value, Cause.INVALID_MEMBERS, NAME).object(List.of("images", "plan_id"), List.of());
    String planId = root.member("plan_id").string(PLAN_ID, "must be a plan id");

    List<Entry> entries = root.member("images").array(1).stream().map(RendersFile::entry).toList();

    return new Manifest(planId, entries);
  }

  /// The two shapes an entry of `images` has, told apart by whether it has a `failed` member.
  private enum Kind {
    RENDERED,
    FAILED;

    static Kind of(Tree entry) {
      return entry.has("failed") ? FAILED : RENDERED;
    }

    /// Refuses an entry that has a member its kind does not allow or lacks one it requires.
    void check(Tree entry) {
      switch (this) {
        case RENDERED ->
            entry.object(
                List.of(
                    "assets",
                    "fallbacks",
                    "frame",
                    "image",
                    "plan_fallbacks",
                    "sha256",
                    "unknown",
                    "unknown_margin",
                    "view"),
                List.of());
        case FAILED -> entry.object(List.of("failed", "image", "view"), List.of());
      }
    }
  }

  /// Reads one entry as its kind says. A refusal names the first member found wrong, so the members
  /// are read in the order each kind's method gives.
  private static Entry entry(Tree node) {
    Kind kind = Kind.of(node);
    kind.check(node);

    return switch (kind) {
      case RENDERED -> rendered(node);
      case FAILED -> failed(node);
    };
  }

  /// Reads an entry whose image file was written, against the schema's `Rendered`: the frame's own
  /// members, the counts, the view and image, the assets, the frame's corners and the image's
  /// fingerprint.
  private static Entry.Rendered rendered(Tree node) {
    Tree frame = node.member("frame").object(List.of("max", "min"), List.of());
    Scene.Counts counts = counts(node);

    String view = view(node);
    ImageKind image = image(node);
    String assets = node.member("assets").string(FINGERPRINT, "must be a fingerprint");

    Position min = frame.member("min").position();
    Position max = frame.member("max").position();

    String sha256 = node.member("sha256").string(FINGERPRINT, "must be a fingerprint");

    return new Entry.Rendered(view, image, assets, new Frame(min, max), counts, sha256);
  }

  /// The counts of a rendered entry's scene, read in the order unknown, unknown margin, fallbacks
  /// and plan fallbacks.
  private static Scene.Counts counts(Tree node) {
    long unknown = count(node.member("unknown"));
    long unknownMargin = count(node.member("unknown_margin"));
    long fallbacks = count(node.member("fallbacks"));
    long planFallbacks = count(node.member("plan_fallbacks"));

    return new Scene.Counts(unknown, unknownMargin, fallbacks, planFallbacks);
  }

  /// Reads an entry whose view failed, against the schema's `Failed` and `Finding`. The finding is
  /// kept whole as the file holds it.
  private static Entry.Failed failed(Tree node) {
    Tree finding = node.member("failed");
    checkFinding(finding);

    String view = view(node);
    ImageKind image = image(node);

    return new Entry.Failed(view, image, finding.value());
  }

  /// Refuses a finding that does not match the schema's `Finding`.
  private static void checkFinding(Tree finding) {
    finding.object(List.of("cause", "code", "message"), List.of("column", "line", "name", "path"));
    finding.member("cause").string(CAUSE, "must be a cause kind");
    finding.member("code").string(CODE, "must be a finding code");
    finding.member("message").nonEmptyString();

    Optional<Tree> name = finding.optional("name");
    Optional<Tree> path = finding.optional("path");
    Optional<Tree> column = finding.optional("column");
    Optional<Tree> line = finding.optional("line");
    name.ifPresent(Tree::nonEmptyString);
    path.ifPresent(Tree::nonEmptyString);

    // A position needs its path, and a line needs its column and the column its line.
    if (line.isPresent() != column.isPresent()) {
      throw finding.mismatch("must have a line exactly when it has a column");
    }
    if (!(line.isEmpty() || path.isPresent())) {
      throw finding.mismatch("must have a path when it has a position");
    }
    column.ifPresent(tree -> tree.integerBetween(1, Long.MAX_VALUE));
    line.ifPresent(tree -> tree.integerBetween(1, Long.MAX_VALUE));
  }

  private static String view(Tree node) {
    return node.member("view").string(VIEW, "must be a name");
  }

  private static ImageKind image(Tree node) {
    Tree image = node.member("image");
    return ImageKind.parse(image.string())
        .orElseThrow(() -> image.mismatch("must be after, before or change"));
  }

  private static long count(Tree node) {
    return node.integerBetween(0, Long.MAX_VALUE);
  }

  /// The canonical bytes of a record.
  static byte[] write(Manifest manifest) {
    var members = new LinkedHashMap<String, JsonValue>();
    members.put("plan_id", new JsonString(manifest.planId()));
    members.put(
        "images", new JsonArray(manifest.entries().stream().map(RendersFile::json).toList()));

    return CanonicalJson.write(new JsonObject(members));
  }

  /// An entry as the object `renders.json` holds.
  private static JsonValue json(Entry entry) {
    var members = new LinkedHashMap<String, JsonValue>();
    members.put("view", new JsonString(entry.view()));
    members.put("image", new JsonString(entry.image().text()));

    switch (entry) {
      case Entry.Failed failed -> members.put("failed", failed.failed());
      case Entry.Rendered rendered -> {
        members.put("assets", new JsonString(rendered.assets()));
        members.put(
            "frame",
            new JsonObject(
                Map.of(
                    "max",
                    PositionJson.write(rendered.frame().max()),
                    "min",
                    PositionJson.write(rendered.frame().min()))));

        members.put("fallbacks", new JsonInteger(rendered.counts().fallbacks()));
        members.put("plan_fallbacks", new JsonInteger(rendered.counts().planFallbacks()));
        members.put("sha256", new JsonString(rendered.sha256()));
        members.put("unknown", new JsonInteger(rendered.counts().unknown()));
        members.put("unknown_margin", new JsonInteger(rendered.counts().unknownMargin()));
      }
    }

    return new JsonObject(members);
  }

  /// A finding as the object an entry records: its cause, code and message, the name its message
  /// holds, if any, and its place.
  static JsonValue finding(Finding finding) {
    var members = new LinkedHashMap<String, JsonValue>();
    members.put("cause", new JsonString(finding.cause().text()));
    members.put("code", new JsonString(finding.code().text()));
    members.put("message", new JsonString(finding.message()));

    switch (finding.place()) {
      case Place.None _ -> {}
      case Place.WholeFile file -> members.put("path", new JsonString(file.path()));
      case Place.Position at -> {
        members.put("column", new JsonInteger(at.column()));
        members.put("line", new JsonInteger(at.line()));
        members.put("path", new JsonString(at.path()));
      }
    }

    if (finding instanceof Finding.Named named) {
      members.put("name", new JsonString(named.name()));
    }

    return new JsonObject(members);
  }
}
