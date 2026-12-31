package org.assemblyengine.engine.apply;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.plan.directory.PlanPaths;
import org.assemblyengine.engine.reader.Abort;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.reader.Refusal;
import org.assemblyengine.engine.schema.Tree;

/// An inspection record: who looked at which renders of a plan, with the fingerprint of the bytes
/// of each, and the snapshot the plan was compiled against. It holds no clock reading, so the same
/// note gives the same bytes.
///
/// @param by who looked, a name
/// @param planId the plan's id
/// @param snapshot the manifest's `info.snapshot`
/// @param renders the renders looked at, in code point order of their paths
public record InspectionRecord(String by, String planId, String snapshot, List<Render> renders) {
  /// The directory of the records in the site.
  static final String REVIEWS = ".ae/reviews";

  /// A name: a lowercase letter, then up to 63 lowercase letters, digits, `_` and `-`.
  static final Pattern NAME = Pattern.compile("[a-z][a-z0-9_-]{0,63}");

  private static final Pattern PLAN_ID = Pattern.compile("p-[0-9a-f]{16}");
  private static final Pattern FINGERPRINT = Pattern.compile("sha256:[0-9a-f]{64}");
  private static final Pattern RENDER =
      Pattern.compile(
          "(?:\\.ae/plans|\\.ae-world/(?:history/legacy/)?plans)/(p-[0-9a-f]{16})/renders/(iso|top)\\.(after|before|change)\\.png");
  private static final String BEFORE = "before";
  private static final List<String> MEMBERS = List.of("by", "plan_id", "renders", "snapshot");
  private static final List<String> RENDER_MEMBERS = List.of("file", "hash");
  private static final Comparator<Render> ORDER =
      Comparator.comparing(Render::file, CodePointOrder.INSTANCE);

  /// A render looked at: its path relative to the site and the fingerprint of its bytes.
  ///
  /// @param file the path, under `.ae/plans/` in the plan's `renders` directory
  /// @param hash the fingerprint of its bytes
  public record Render(String file, String hash) {}

  /// Copies the renders in code point order of their paths.
  public InspectionRecord {
    renders = renders.stream().sorted(ORDER).toList();
  }

  /// The path of the record of a plan, relative to the site.
  static String path(String planId) {
    return REVIEWS + "/" + planId + ".json";
  }

  /// The path of the record of the rollback of a plan, relative to the site.
  static String rollbackPath(String planId) {
    return REVIEWS + "/" + planId + ".rollback.json";
  }

  /// One record per operation, irrespective of the plan's storage namespace.
  static String path(WorldView layout, String planId, String suffix) {
    return layout.store().getFileName() + "/reviews/" + planId + suffix;
  }

  /// The image must belong to the selected plan, in the namespace declared for its ID.
  static boolean renderOf(WorldView layout, String planId, String file) {
    return file.startsWith(PlanPaths.source(layout, planId) + "/renders/")
        && RENDER.matcher(file).matches();
  }

  /// A rollback inspection accepts only images of the state before the apply.
  static boolean rollbackRenderOf(WorldView layout, String planId, String file) {
    return renderOf(layout, planId, file) && file.endsWith(".before.png");
  }

  /// Whether a path is one that a render of the plan may have: `iso` or `top`, then `after`,
  /// `before` or `change`, in the plan's `renders` directory.
  static boolean renderOf(String planId, String file) {
    var matched = RENDER.matcher(file);
    return file.startsWith(".ae/plans/") && matched.matches() && matched.group(1).equals(planId);
  }

  /// Whether a path is one that a render in the record of a rollback may have: a render of the plan
  /// whose image is `before`, which shows what the rollback gives back.
  static boolean rollbackRenderOf(String planId, String file) {
    var matched = RENDER.matcher(file);
    return file.startsWith(".ae/plans/")
        && matched.matches()
        && matched.group(1).equals(planId)
        && matched.group(3).equals(BEFORE);
  }

  /// The canonical bytes of the record.
  byte[] toBytes() {
    var listed = new ArrayList<JsonValue>();

    for (Render render : renders) {
      var members = new LinkedHashMap<String, JsonValue>();
      members.put("file", new JsonString(render.file()));
      members.put("hash", new JsonString(render.hash()));
      listed.add(new JsonObject(members));
    }

    var members = new LinkedHashMap<String, JsonValue>();
    members.put("by", new JsonString(by));
    members.put("plan_id", new JsonString(planId));
    members.put("renders", new JsonArray(listed));
    members.put("snapshot", new JsonString(snapshot));

    return CanonicalJson.write(new JsonObject(members));
  }

  /// Reads the bytes of the record of the plan `planId`, whose manifest's `info.snapshot` is
  /// `snapshot`, or a refusal when they are not canonical JSON of the record's schema. Whether each
  /// render still has its hash is the gate's to check.
  static Reading<InspectionRecord> read(byte[] bytes, String planId, String snapshot) {
    return read(bytes, record -> record.isOf(planId, snapshot));
  }

  /// Reads the bytes of the record of the rollback of the plan `planId`, or a refusal when they are
  /// not canonical JSON of the record's schema, name another plan or list a render that is not one
  /// of its `before` images. A rollback reads no plan, so the record's `snapshot` is compared with
  /// nothing.
  static Reading<InspectionRecord> readRollback(byte[] bytes, String planId) {
    return read(bytes, record -> record.isRollbackOf(planId));
  }

  /// New records always use the world-relative image path, even for an old plan.
  static Reading<InspectionRecord> read(
      WorldView layout, byte[] bytes, String planId, String snapshot) {
    return read(
        bytes,
        record ->
            record.planId().equals(planId)
                && record.snapshot().equals(snapshot)
                && record.renders().stream()
                    .allMatch(render -> renderOf(layout, planId, render.file())));
  }

  /// A rollback record binds its own plan and before images, without reading the plan.
  static Reading<InspectionRecord> readRollback(WorldView layout, byte[] bytes, String planId) {
    return read(
        bytes,
        record ->
            record.planId().equals(planId)
                && record.renders().stream()
                    .allMatch(render -> rollbackRenderOf(layout, planId, render.file())));
  }

  /// Reads canonical JSON of the record's schema that also meets `holds`.
  private static Reading<InspectionRecord> read(byte[] bytes, Predicate<InspectionRecord> holds) {
    if (!(CanonicalJson.read(bytes) instanceof ReadResult.Accepted accepted)) {
      return refused();
    }

    try {
      InspectionRecord record = schema(accepted.value());
      return holds.test(record) ? new Reading.Accepted<>(record) : refused();
    } catch (Abort abort) {
      return new Reading.Refused<>(abort.refusal());
    }
  }

  private static Reading<InspectionRecord> refused() {
    return new Reading.Refused<>(new Refusal(Cause.UNKNOWN, ""));
  }

  /// Whether the record is the one of the plan `planId` whose manifest's `info.snapshot` is
  /// `snapshot`, with only renders that plan may have.
  private boolean isOf(String planId, String snapshot) {
    return this.planId.equals(planId)
        && this.snapshot.equals(snapshot)
        && renders.stream().allMatch(render -> renderOf(planId, render.file()));
  }

  /// Whether the record names the plan `planId`, with only `before` images of it.
  private boolean isRollbackOf(String planId) {
    return this.planId.equals(planId)
        && renders.stream().allMatch(render -> rollbackRenderOf(planId, render.file()));
  }

  /// The record against the inspection record schema, reading `by`, `plan_id`, `snapshot` and
  /// `renders`, in that order.
  private static InspectionRecord schema(JsonValue value) {
    Tree root = Tree.of(value, Cause.UNKNOWN, "").object(MEMBERS, List.of());

    String by = root.member("by").string(NAME, "must be a name");
    String planId = root.member("plan_id").string(PLAN_ID, "must be a plan id");
    String snapshot = root.member("snapshot").string(FINGERPRINT, "must be a fingerprint");
    List<Render> renders = renders(root.member("renders"));

    return new InspectionRecord(by, planId, snapshot, renders);
  }

  /// The entries of `renders`, in strictly ascending code point order of `file`, which also keeps
  /// an entry from repeating. Each entry is read whole before it is compared with the one before.
  private static List<Render> renders(Tree listed) {
    var renders = new ArrayList<Render>();

    for (Tree entry : listed.array(1)) {
      Render render = render(entry);
      if (!(renders.isEmpty()
          || CodePointOrder.INSTANCE.compare(renders.getLast().file(), render.file()) < 0)) {
        throw entry.mismatch("must follow the file of the entry before it");
      }
      renders.add(render);
    }

    return renders;
  }

  /// One entry of `renders`, reading `file` then `hash`.
  private static Render render(Tree entry) {
    entry.object(RENDER_MEMBERS, List.of());

    String file = entry.member("file").string(RENDER, "must be the path of a render");
    String hash = entry.member("hash").string(FINGERPRINT, "must be a fingerprint");

    return new Render(file, hash);
  }
}
