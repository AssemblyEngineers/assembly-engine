package org.assemblyengine.engine.apply.fidelity;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.apply.server.Answers;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.language.SiteDirectory;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.plan.directory.BlockFamily;
import org.assemblyengine.engine.plan.directory.PlanPaths;
import org.assemblyengine.engine.plan.directory.PlanReading;
import org.assemblyengine.engine.reader.Abort;
import org.assemblyengine.engine.receipt.RequestMasks;
import org.assemblyengine.engine.registry.Family;
import org.assemblyengine.engine.schema.Contents;
import org.assemblyengine.engine.schema.Tree;
import org.assemblyengine.engine.sync.Servers;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Equality;
import org.assemblyengine.sync.protocol.Info;
import org.assemblyengine.sync.protocol.Mask;
import org.assemblyengine.sync.protocol.Nbt;
import org.assemblyengine.sync.protocol.Registry;
import org.jspecify.annotations.Nullable;

/// Step 7 of the apply pipeline: before a plan writes a block-entity payload, checks that the
/// payload survives a round trip through the mod. Each payload family without a record is written
/// into the target's scratch box as a fidelity run, read back 20 ticks after it is done, compared
/// by the masks of the site's block packs, and cleaned up; a family that passed gets a record in
/// the site, so it is not sampled again while its record key holds. The block pack data comes from
/// a read, which loads no class, so step 7 runs no component code.
///
/// This class decides which families need a sample and writes the record of one that passed; a
/// [FidelitySample] drives the transactions of one sample. A family is checked against the plan and
/// the registries before any request, so a plan with a stale or unknown family is refused without
/// touching the server. The samples then run one at a time, and the first that fails ends step 7.
public final class Fidelity {
  static final String RECORDS = ".ae/fidelity";
  private static final Pattern KEY = Pattern.compile("[A-Za-z0-9._:-]{1,128}");
  private static final Pattern FINGERPRINT = Pattern.compile("sha256:[0-9a-f]{64}");
  private static final List<String> RECORD_MEMBERS =
      List.of("behavior", "block", "declaration", "readback", "run");
  private static final List<String> BEHAVIOR_MEMBERS = List.of("mod", "states", "version");
  private static final List<String> READBACK_MEMBERS = List.of("content", "tick");
  private static final List<String> RUN_MEMBERS = List.of("finished_tick", "key", "request");

  private Fidelity() {}

  /// A payload family that passed the checks made before any request, with what its record key is
  /// made of.
  ///
  /// @param block the block id
  /// @param sample its sample content
  /// @param mod the `mod` of the block's registry entry
  /// @param version that mod's version in the registry
  /// @param states the block's states fingerprint in the registry
  /// @param declaration the declaration fingerprint of its family
  record Candidate(
      String block,
      Content sample,
      String mod,
      String version,
      String states,
      String declaration,
      String records) {
    /// The site path is retained for the original record format.
    Candidate(
        String block,
        Content sample,
        String mod,
        String version,
        String states,
        String declaration) {
      this(block, sample, mod, version, states, declaration, RECORDS);
    }

    /// The `behavior` of the record key: what the target's registry gives the block.
    JsonValue behavior() {
      return object(
          "mod", new JsonString(mod),
          "states", new JsonString(states),
          "version", new JsonString(version));
    }

    /// The 64 hexadecimal digits of the fingerprint of the record key.
    String digest() {
      JsonValue key = object("behavior", behavior(), "declaration", new JsonString(declaration));
      return Fingerprint.of(key).digits();
    }

    /// The path of the family's record, relative to the site.
    String path() {
      return records + "/" + digest() + ".json";
    }

    Place place() {
      return new Place.WholeFile(path());
    }

    /// The record key a record of this family has to hold.
    private Key key() {
      return new Key(block, declaration, new Behavior(mod, states, version));
    }
  }

  /// What the target's registry gives a block, which a record key holds as its `behavior`.
  ///
  /// @param mod the mod of the block's registry entry
  /// @param states the block's states fingerprint
  /// @param version the mod's version
  private record Behavior(String mod, String states, String version) {}

  /// What a record says its family's record key is made of.
  ///
  /// @param block the block id
  /// @param declaration the declaration fingerprint
  /// @param behavior what the registry gives the block
  private record Key(String block, String declaration, Behavior behavior) {}

  /// Runs step 7 for a selected request. The target's answer at step 5 is `registry` and gives the
  /// plan's blocks the identities `families`. The apply has already checked the site's block pack
  /// data in `declared`, so this step does not load it again. Only payload families in the selected
  /// request need sampling.
  public static Outcome<Optional<Info>> run(
      Path site,
      PlanReading.Request request,
      Servers.Server server,
      Registry registry,
      Map<String, BlockFamily> families,
      List<Family> declared)
      throws EngineIoException {
    return run(site, null, request, server, registry, families, declared);
  }

  /// Sampling is shared across plans of the same world and isolated from stray site records.
  public static Outcome<Optional<Info>> run(
      Path site,
      @Nullable WorldView layout,
      PlanReading.Request request,
      Servers.Server server,
      Registry registry,
      Map<String, BlockFamily> families,
      List<Family> declared)
      throws EngineIoException {
    SortedSet<String> blocks = payloadFamilies(request);
    if (blocks.isEmpty()) {
      return new Outcome.Done<>(Optional.empty());
    }
    if (layout != null) WorldView.checkPublication(site, layout.store().resolve("fidelity"));

    return switch (screen(site, layout, request, registry, families, blocks, declared)) {
      case Outcome.Refused<List<Candidate>> refused -> refused.refusedAs();
      case Outcome.Done<List<Candidate>> done -> sample(site, server, done.value(), declared);
    };
  }

  /// The content each write cell of the plan is to hold.
  private static List<Content> writes(PlanReading.Request request) {
    return request.cells().units().stream().flatMap(List::stream).map(Cell::write).toList();
  }

  /// The blocks the `to` of a write cell of the plan holds with a payload, in code point order.
  private static SortedSet<String> payloadFamilies(PlanReading.Request request) {
    var blocks = new TreeSet<String>(CodePointOrder.INSTANCE);
    for (List<Cell> unit : request.cells().units()) {
      for (Cell cell : unit) {
        if (cell.write().optionalPayload().isPresent()) {
          blocks.add(cell.write().block());
        }
      }
    }

    return blocks;
  }

  /// Checks each payload family before any request: it needs a family with a default payload in the
  /// site's block packs, a plan that writes no payload of the block that differs from the sample's
  /// outside the tags the family's design set names, a mod version in the registry, and a record
  /// that is absent or valid. A refusal gives every finding; success gives families with no record
  /// yet.
  private static Outcome<List<Candidate>> screen(
      Path site,
      @Nullable WorldView layout,
      PlanReading.Request request,
      Registry registry,
      Map<String, BlockFamily> families,
      SortedSet<String> blocks,
      List<Family> declared)
      throws EngineIoException {
    var byBlock = new TreeMap<String, Family>(CodePointOrder.INSTANCE);
    for (Family family : declared) {
      byBlock.put(family.block(), family);
    }

    var planPlace =
        new Place.WholeFile(
            layout == null
                ? PlanPaths.directory(request.planId())
                : PlanPaths.directory(layout, request.planId()));
    var findings = new ArrayList<Finding>();
    var unrecorded = new ArrayList<Candidate>();

    for (String block : blocks) {
      Family family = byBlock.get(block);
      if (family == null || family.defaultPayload().isEmpty()) {
        findings.add(finding(Cause.NO_FAMILY, planPlace, block));
        continue;
      }

      // Step 5 accepted every block of the plan, so the registry and the plan list each one.
      Registry.Family entry = registry.blocks().get(block);
      BlockFamily planned = families.get(block);
      if (entry == null || planned == null) {
        throw new EngineFault("fidelity-family", "a payload block step 5 did not check");
      }

      var sample =
          new Content.WithPayload(block, entry.states().defaults(), family.defaultPayload().get());
      if (stale(writes(request), family)) {
        findings.add(finding(Cause.STALE_FAMILY, planPlace, block));
        continue;
      }

      String version = registry.mods().get(entry.mod());
      if (version == null) {
        findings.add(finding(Cause.NO_MOD_VERSION, planPlace, block));
        continue;
      }

      var candidate =
          new Candidate(
              block,
              sample,
              entry.mod(),
              version,
              planned.states(),
              family.fingerprint(),
              layout == null ? RECORDS : layout.store().getFileName() + "/fidelity");
      Path path = site.resolve(candidate.path());
      if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
        unrecorded.add(candidate);
      } else if (!isRecord(path, candidate)) {
        findings.add(finding(Cause.INVALID_RECORD, candidate.place(), block));
      }
    }

    if (!findings.isEmpty()) {
      return new Outcome.Refused<>(findings);
    }

    return new Outcome.Done<>(List.copyOf(unrecorded));
  }

  /// Samples each family that has no record, one at a time, and writes the record of each that
  /// passes. The first that fails ends step 7. When a sample ran, the target is asked for its info
  /// again, since the samples moved its tick.
  private static Outcome<Optional<Info>> sample(
      Path site, Servers.Server server, List<Candidate> unrecorded, List<Family> declared)
      throws EngineIoException {
    for (Candidate candidate : unrecorded) {
      switch (new FidelitySample(server, candidate, declared).run()) {
        case Outcome.Refused<FidelitySample.Evidence> refused -> {
          return refused.refusedAs();
        }
        case Outcome.Done<FidelitySample.Evidence> done -> write(site, candidate, done.value());
      }
    }

    if (unrecorded.isEmpty()) {
      return new Outcome.Done<>(Optional.empty());
    }

    return Answers.info(server).map(Optional::of);
  }

  /// Whether a write holds the family's block with a payload that differs from the family's default
  /// payload outside the tags of the family's design set. The state of a written cell is the
  /// design's to choose, so its properties are not compared.
  ///
  /// @param writes the content each written cell of a plan is to hold
  /// @param family the family as the apply's read of the block packs gives it, with a default
  ///   payload
  public static boolean stale(Collection<Content> writes, Family family) {
    String sampled = family.defaultPayload().orElseThrow();
    return writes.stream()
        .anyMatch(write -> write.block().equals(family.block()) && differs(write, sampled, family));
  }

  /// Whether the written payload differs from the sampled one in a tag the design set does not
  /// name. A family with no design set must be written with its default payload as it is, and one
  /// with a design set with the default payload but for those tags.
  private static boolean differs(Content write, String sampled, Family family) {
    Optional<String> written = write.optionalPayload();
    if (written.equals(Optional.of(sampled))) {
      return false;
    }
    if (family.designSet().isEmpty() || written.isEmpty() || Nbt.parse(written.get()).isEmpty()) {
      return true;
    }

    // Equality leaves out the tags a mask names, so the design set stands in for one. Both contents
    // take the write's properties, which are not what is compared.
    var equality =
        new Equality(Map.of(write.block(), new Mask(List.of(), family.designSet(), List.of())));
    var asWritten = new Content.WithPayload(write.block(), write.properties(), written.get());
    var asSampled = new Content.WithPayload(write.block(), write.properties(), sampled);
    return !equality.matches(asWritten, asSampled);
  }

  /// Whether the entry at a record path is a record of the family.
  private static boolean isRecord(Path path, Candidate candidate) throws EngineIoException {
    if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
      return false;
    }
    byte[] bytes;
    try {
      bytes = Files.readAllBytes(path);
    } catch (IOException e) {
      throw new EngineIoException(candidate.path(), "reading the record", e);
    }

    if (!(CanonicalJson.read(bytes) instanceof ReadResult.Accepted(JsonValue value))) {
      return false;
    }

    return keyOf(value, candidate.path()).filter(candidate.key()::equals).isPresent();
  }

  /// The key a record is made of, or empty when it breaks the record schema. The first member that
  /// breaks it ends the read.
  private static Optional<Key> keyOf(JsonValue value, String path) {
    try {
      Tree root = Tree.of(value, Cause.INVALID_RECORD, path);
      root.object(RECORD_MEMBERS, List.of());

      Behavior behavior = behavior(root.member("behavior"));
      String block = root.member("block").resourceId();
      String declaration = fingerprint(root.member("declaration"));
      checkReadback(root.member("readback"));
      checkRun(root.member("run"));

      return Optional.of(new Key(block, declaration, behavior));
    } catch (Abort _) {
      return Optional.empty();
    }
  }

  /// The `behavior` of a record, reading `mod`, `states` then `version`.
  private static Behavior behavior(Tree node) {
    node.object(BEHAVIOR_MEMBERS, List.of());

    String mod = node.member("mod").nonEmptyString();
    String states = fingerprint(node.member("states"));
    String version = node.member("version").string();

    return new Behavior(mod, states, version);
  }

  /// Checks the `readback` of a record, which is evidence and no part of the key.
  private static void checkReadback(Tree node) {
    node.object(READBACK_MEMBERS, List.of());

    Contents.read(node.member("content"));
    tick(node.member("tick"));
  }

  /// Checks the `run` of a record, which is evidence and no part of the key.
  private static void checkRun(Tree node) {
    node.object(RUN_MEMBERS, List.of());

    tick(node.member("finished_tick"));
    node.member("key").string(KEY, "must be a transaction key");
    fingerprint(node.member("request"));
  }

  private static String fingerprint(Tree node) {
    return node.string(FINGERPRINT, "must be sha256: and 64 lowercase hexadecimal digits");
  }

  private static long tick(Tree node) {
    return node.integerBetween(0, Long.MAX_VALUE);
  }

  /// The mask of each family the read gives, by block id, which the engine compares the server's
  /// cells under before it sends a request.
  public static Map<String, Mask> masks(List<Family> declared) {
    var masks = new TreeMap<String, Mask>(CodePointOrder.INSTANCE);
    for (Family family : declared) {
      masks.put(family.block(), family.mask());
    }

    return masks;
  }

  /// The masks that a request of these units sends, a fidelity run's as a plan transaction's: those
  /// of the families, in the form [RequestMasks] gives them for the server.
  public static Map<String, Mask> masks(
      List<Family> declared, List<List<Cell>> units, RequestMasks.Form form) {
    return form == RequestMasks.Form.PREDICTING
        ? RequestMasks.predicting(masks(declared), corners(declared), posts(declared))
        : RequestMasks.leaveOut(masks(declared), corners(declared), units);
  }

  /// The post property of each block of the families that has one, by block id.
  public static SortedMap<String, String> posts(List<Family> declared) {
    var posts = new TreeMap<String, String>(CodePointOrder.INSTANCE);
    for (Family family : declared) {
      family.post().ifPresent(post -> posts.put(family.block(), post.property()));
    }

    return posts;
  }

  /// The corner property of each block of the families that has one, by block id.
  public static SortedMap<String, String> corners(List<Family> declared) {
    var corners = new TreeMap<String, String>(CodePointOrder.INSTANCE);
    for (Family family : declared) {
      family.corner().ifPresent(corner -> corners.put(family.block(), corner.property()));
    }

    return corners;
  }

  /// Writes the record of a sample that passed under another name in its directory, then moves it
  /// into place with one atomic move.
  private static void write(Path site, Candidate candidate, FidelitySample.Evidence evidence)
      throws EngineIoException {
    JsonValue readback =
        object(
            "content",
            Contents.write(evidence.readback()),
            "tick",
            new JsonInteger(evidence.readbackTick()));
    JsonValue run =
        object(
            "finished_tick", new JsonInteger(evidence.finishedTick()),
            "key", new JsonString(evidence.key()),
            "request", new JsonString(evidence.request()));
    var members = new LinkedHashMap<String, JsonValue>();
    members.put("behavior", candidate.behavior());
    members.put("block", new JsonString(candidate.block()));
    members.put("declaration", new JsonString(candidate.declaration()));
    members.put("readback", readback);
    members.put("run", run);
    byte[] bytes = CanonicalJson.write(new JsonObject(members));

    String path = candidate.path();
    Path directory = site.resolve(candidate.records());
    Path temporary;
    try {
      WorldView.checkManagedParent(site, directory);
      Files.createDirectories(directory);
      temporary = SiteDirectory.createScratchFile(directory, "record-");
    } catch (IOException e) {
      throw new EngineIoException(path, "writing the record", e);
    }

    try {
      Files.write(temporary, bytes);
      WorldView.checkManagedParent(site, directory);
      Files.move(temporary, site.resolve(path), StandardCopyOption.ATOMIC_MOVE);
    } catch (IOException e) {
      try {
        Files.deleteIfExists(temporary);
      } catch (IOException cleanup) {
        e.addSuppressed(cleanup);
      }
      throw new EngineIoException(path, "writing the record", e);
    }
  }

  /// An object of two members, in the order given, which is code point order where it is used.
  private static JsonValue object(String name, JsonValue value, String other, JsonValue second) {
    var members = new LinkedHashMap<String, JsonValue>();
    members.put(name, value);
    members.put(other, second);

    return new JsonObject(members);
  }

  /// An object of three members, in the order given, which is code point order where it is used.
  private static JsonValue object(
      String first,
      JsonValue firstValue,
      String second,
      JsonValue secondValue,
      String third,
      JsonValue thirdValue) {
    var members = new LinkedHashMap<String, JsonValue>();
    members.put(first, firstValue);
    members.put(second, secondValue);
    members.put(third, thirdValue);

    return new JsonObject(members);
  }

  private static Finding finding(Cause cause, Place place, String block) {
    return new Finding.Named(Code.APPLY_FIDELITY, cause, place, block);
  }
}
