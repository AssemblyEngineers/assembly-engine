package org.assemblyengine.engine.index;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.schema.Contents;
import org.assemblyengine.engine.schema.PositionJson;
import org.assemblyengine.engine.schema.Tree;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Position;
import org.jspecify.annotations.Nullable;

/// One `index/accepted/a-<12 digits>.json`: the evidence of one acceptance of drift, the records it
/// retired by the names the manifest gives their ids, with the content each receipt left and the
/// content the snapshot showed. Its shape is `schemas/index-acceptance.schema.json`, and
/// [IndexReader] checks that its `receipt` names a receipt that has an index. It checks `after`
/// only on the last acceptance file whose `receipt` is the manifest's `receipt`, which must give
/// the fingerprint of that manifest; the `after` of an earlier acceptance is not compared.
///
/// @param after the fingerprint of the manifest the acceptance wrote
/// @param dimension the snapshot's dimension
/// @param receipt the manifest's `receipt` the acceptance kept
/// @param records the records it retired, in code point order of the paths of their chunk files and
///   then in the order of each file
/// @param snapshot the fingerprint of the stored snapshot
/// @param tick the snapshot's tick
/// @param claims the shared history rows, checked against the manifest roles during replay
public record IndexAcceptance(
    String after,
    String dimension,
    String receipt,
    List<Accepted> records,
    String snapshot,
    long tick,
    Optional<JsonArray> claims) {
  /// The directory of the acceptance files, relative to `index/`.
  public static final String DIRECTORY = "accepted";

  private static final Pattern PATH = Pattern.compile("accepted/a-([0-9]{12})\\.json");
  private static final Pattern FINGERPRINT = Pattern.compile("sha256:[0-9a-f]{64}");
  private static final Pattern RECEIPT = Pattern.compile("r-[0-9]{12}");
  private static final Pattern ELEMENT = Pattern.compile("[a-z][a-z0-9_]*");
  private static final List<String> MEMBERS =
      List.of("after", "dimension", "receipt", "records", "snapshot", "tick");
  private static final List<String> RECORD_MEMBERS =
      List.of("at", "co_owners", "element", "expected", "found", "role", "since");

  /// A record the acceptance retired.
  ///
  /// @param at the record's cell
  /// @param coOwners the names of its co-owners, in the order of their ids
  /// @param element the name of its element
  /// @param expected the content its `since` receipt left at the cell
  /// @param found the content the snapshot gives the cell
  /// @param role the name of its role
  /// @param since the id of the receipt that merged it
  public record Accepted(
      Position at,
      List<String> coOwners,
      String element,
      Content expected,
      Content found,
      String role,
      String since) {
    /// Copies the co-owners.
    public Accepted {
      coOwners = List.copyOf(coOwners);
    }
  }

  /// Copies the records.
  public IndexAcceptance {
    records = List.copyOf(records);
  }

  /// Preserve the exact earlier shape for ordinary drift acceptance.
  public IndexAcceptance(
      String after,
      String dimension,
      String receipt,
      List<Accepted> records,
      String snapshot,
      long tick) {
    this(after, dimension, receipt, records, snapshot, tick, Optional.empty());
  }

  /// Bind the final manifest after projecting the acceptance into its history head.
  public IndexAcceptance withAfter(String fingerprint) {
    return new IndexAcceptance(fingerprint, dimension, receipt, records, snapshot, tick, claims);
  }

  /// The path relative to `index/` of the acceptance file with the number.
  public static String path(long number) {
    return String.format(Locale.ROOT, "accepted/a-%012d.json", number);
  }

  /// The id of the acceptance file with the number, `a-` and its 12 digits.
  public static String id(long number) {
    return String.format(Locale.ROOT, "a-%012d", number);
  }

  /// The number of an acceptance file's path relative to `index/`, or none when it is not one.
  public static Optional<Long> number(String path) {
    Matcher matcher = PATH.matcher(path);
    return matcher.matches() ? Optional.of(Long.parseLong(matcher.group(1))) : Optional.empty();
  }

  /// Reads the acceptance from a tree carrying its reader's context.
  static IndexAcceptance parse(Tree tree) {
    return parse(tree, IndexScope.SITE);
  }

  /// Read the acceptance in its original namespace before resolving its element references.
  static IndexAcceptance parse(Tree tree, IndexScope scope) {
    boolean shared = scope.shared() && !scope.imported();
    Tree root = scope.check(tree, MEMBERS, shared ? List.of("features", "claims") : List.of());

    // The records are read first, and the other members after them in the order of their names.
    List<Accepted> records = records(root.member("records"), scope);
    Details details = details(root);

    return new IndexAcceptance(
        details.after(),
        details.dimension(),
        details.receipt(),
        records,
        details.snapshot(),
        details.tick(),
        claims(root, scope));
  }

  /// The feature declaration and evidence travel together, including at the activation boundary.
  private static Optional<JsonArray> claims(Tree root, IndexScope scope) {
    if (!root.has("features") && !root.has("claims")) return Optional.empty();
    if (!root.has("features")
        || !root.has("claims")
        || !root.member("features").array().stream()
            .map(Tree::string)
            .toList()
            .equals(Objects.requireNonNull(scope.layout()).features())) {
      throw root.mismatch("must identify the world features and shared acceptance rows");
    }
    var rows = root.member("claims");
    for (var row : rows.array(1)) row.object(List.of("at", "before", "after"), List.of());
    return Optional.of((JsonArray) rows.value());
  }

  /// The values after the records, in the order of their names.
  private record Details(
      String after, String dimension, String receipt, String snapshot, long tick) {}

  /// Reads the members that follow the records.
  private static Details details(Tree root) {
    String after = root.member("after").string(FINGERPRINT, "must be a fingerprint");
    String dimension = root.member("dimension").resourceId();
    String receipt = root.member("receipt").string(RECEIPT, "must be a receipt id");
    String snapshot = root.member("snapshot").string(FINGERPRINT, "must be a fingerprint");
    long tick = root.member("tick").integer();

    return new Details(after, dimension, receipt, snapshot, tick);
  }

  /// The records an acceptance retired, of which there is at least one.
  private static List<Accepted> records(Tree listed, IndexScope scope) {
    return listed.array(1).stream().map(node -> retired(node, scope)).toList();
  }

  /// One retired record: its co-owners, then its cell, element, expected and found content, role
  /// and `since`.
  private static Accepted retired(Tree node, IndexScope scope) {
    node.object(RECORD_MEMBERS, List.of());
    List<String> coOwners = elementNames(node.member("co_owners"), scope);
    Position at = node.member("at").position();
    String element = element(node.member("element"), scope);
    Content expected = Contents.read(node.member("expected"));
    Content found = Contents.read(node.member("found"));
    String role = node.member("role").resourceId();
    String since = node.member("since").string(RECEIPT, "must be a receipt id");

    return new Accepted(at, coOwners, element, expected, found, role, since);
  }

  /// The element names in an array, which may be empty.
  private static List<String> elementNames(Tree listed, IndexScope scope) {
    return listed.array().stream().map(name -> element(name, scope)).toList();
  }

  private static String element(Tree node, IndexScope scope) {
    if (scope.layout() == null) return node.string(ELEMENT, "must be an element name");
    return scope.element(node.string(), node);
  }

  /// The acceptance file's bytes, canonical JSON.
  public byte[] bytes() {
    return bytes(null);
  }

  /// Records the world identity along with the retired owners and the exact capture.
  public byte[] bytes(@Nullable WorldView layout) {
    return bytes(layout, UnaryOperator.identity());
  }

  /// The historical prefix includes the original local spellings, before the table was qualified.
  public byte[] prefixBytes(WorldView layout, long number) {
    long last = layout.historyPrefix().map(WorldView.LegacyHistory::acceptances).orElse(0L);
    return number <= last
        ? bytes(null, layout.origin().orElseThrow().scope()::local)
        : bytes(layout);
  }

  /// The owner projection applies only to element fields, including co-owners in their ID order.
  private byte[] bytes(@Nullable WorldView layout, UnaryOperator<String> element) {
    var list = new ArrayList<JsonValue>(records.size());
    for (Accepted record : records) {
      var coOwners = new ArrayList<JsonValue>();
      record.coOwners().forEach(name -> coOwners.add(new JsonString(element.apply(name))));

      var members = new LinkedHashMap<String, JsonValue>();
      members.put("at", PositionJson.write(record.at()));
      members.put("co_owners", new JsonArray(coOwners));
      members.put("element", new JsonString(element.apply(record.element())));
      members.put("expected", Contents.write(record.expected()));
      members.put("found", Contents.write(record.found()));
      members.put("role", new JsonString(record.role()));
      members.put("since", new JsonString(record.since()));

      list.add(new JsonObject(members));
    }

    var members = new LinkedHashMap<String, JsonValue>();
    IndexScope.identify(members, layout);
    claims.ifPresent(rows -> {
      members.put(
          "features",
          new JsonArray(
              Objects.requireNonNull(layout).features().stream()
                  .<JsonValue>map(JsonString::new)
                  .toList()));
      members.put("claims", rows);
    });
    members.put("after", new JsonString(after));
    members.put("dimension", new JsonString(dimension));
    members.put("receipt", new JsonString(receipt));
    members.put("records", new JsonArray(list));
    members.put("snapshot", new JsonString(snapshot));
    members.put("tick", new JsonInteger(tick));
    return CanonicalJson.write(new JsonObject(members));
  }
}
