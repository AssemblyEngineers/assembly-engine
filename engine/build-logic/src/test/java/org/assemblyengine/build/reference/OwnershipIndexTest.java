package org.assemblyengine.build.reference;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.networknt.schema.SchemaLocation;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.dialect.Dialects;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/// Pins the reference merge of the ownership index fixtures check for a scoped claim and a release,
/// which no case of `engine/conformance/fixtures/index/` merges, since the plan directory fixtures
/// hold no plan with a scoped role.
class OwnershipIndexTest {
  private static final String DIMENSION = "minecraft:overworld";
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String PATH = new OwnershipIndex.Chunk(DIMENSION, 0, 0).path();
  private static final String OTHER = new OwnershipIndex.Chunk(DIMENSION, 1, 0).path();

  private static OwnershipIndex.Schemas schemas() {
    var registry =
        SchemaRegistry.withDialect(
            Dialects.getDraft202012(), b -> b.schemas(Map.of("https://test.invalid/schema", "{}")));
    var schema = registry.getSchema(SchemaLocation.of("https://test.invalid/schema"));
    return new OwnershipIndex.Schemas(schema, schema);
  }

  private static byte[] bytes(String text) {
    return text.getBytes(StandardCharsets.UTF_8);
  }

  private static TreeMap<String, byte[]> files() {
    return new TreeMap<>(ReferenceJson::compareCodePoints);
  }

  private static TreeMap<String, JsonNode> receipts() {
    return new TreeMap<>(ReferenceJson::compareCodePoints);
  }

  private static OwnershipIndex.Reading read(
      TreeMap<String, byte[]> files,
      TreeMap<String, JsonNode> receipts,
      OwnershipIndex.Selection part) {
    return OwnershipIndex.read(files, false, receipts, part, schemas());
  }

  private static TreeSet<OwnershipIndex.Break> breaks(OwnershipIndex.Break... breaks) {
    return new TreeSet<>(List.of(breaks));
  }

  @Test
  void wholeAndPartialReadsDistinguishAnEmptySelection() {
    var files = files();
    files.put(PATH, bytes("broken"));
    files.put(OTHER, bytes("broken"));

    var whole = read(files, receipts(), new OwnershipIndex.Whole());
    var partial = read(files, receipts(), new OwnershipIndex.Partial(Set.of(PATH)));
    var empty = read(files, receipts(), new OwnershipIndex.Partial(Set.of()));

    assertEquals(
        breaks(
            new OwnershipIndex.Break("R-INDEX-13", "index/" + PATH),
            new OwnershipIndex.Break("R-INDEX-7", "index/" + PATH),
            new OwnershipIndex.Break("R-INDEX-13", "index/" + OTHER),
            new OwnershipIndex.Break("R-INDEX-7", "index/" + OTHER)),
        whole.breaks());
    assertEquals(
        breaks(
            new OwnershipIndex.Break("R-INDEX-13", "index/" + PATH),
            new OwnershipIndex.Break("R-INDEX-7", "index/" + PATH)),
        partial.breaks());
    assertEquals(breaks(), empty.breaks());
    assertEquals(Map.of(), whole.index().orElseThrow().chunks());
    assertEquals(Map.of(), partial.index().orElseThrow().chunks());
    assertEquals(Map.of(), empty.index().orElseThrow().chunks());
  }

  @Test
  void unlistedBrokenChunkReportsBothFailures() {
    var files = files();
    files.put(PATH, bytes("broken"));

    var reading = read(files, receipts(), new OwnershipIndex.Whole());

    assertEquals(
        breaks(
            new OwnershipIndex.Break("R-INDEX-13", "index/" + PATH),
            new OwnershipIndex.Break("R-INDEX-7", "index/" + PATH)),
        reading.breaks());
    assertEquals(Map.of(), reading.index().orElseThrow().chunks());
  }

  @Test
  void wrongFingerprintAndInvalidLayoutBothAppearWithoutRecordValidation() {
    var files = files();
    var manifest = OwnershipIndex.Manifest.empty();
    manifest.files().put(PATH, "wrong");
    files.put(OwnershipIndex.MANIFEST, manifest.bytes());
    files.put(PATH, bytes("bad layout"));

    var reading = read(files, receipts(), new OwnershipIndex.Whole());

    assertEquals(
        breaks(
            new OwnershipIndex.Break("R-INDEX-8", "index/" + PATH),
            new OwnershipIndex.Break("R-INDEX-13", "index/" + PATH),
            new OwnershipIndex.Break("R-INDEX-87", "index/manifest.json")),
        reading.breaks());
    assertEquals(Map.of(), reading.index().orElseThrow().chunks());
  }

  @Test
  void readableAcceptancesAndChunksSurviveOtherFindingsAndPartialFiltering() {
    var files = files();
    String acceptance = OwnershipIndex.acceptancePath(2);
    files.put(acceptance, bytes("{\"receipt\":\"r-000000000001\"}"));
    files.put(OwnershipIndex.acceptancePath(3), bytes("bad"));
    var record = new OwnershipIndex.Record(0, 0, 0, 1, 1, 1, 0, List.of());
    files.put(PATH, OwnershipIndex.layout(List.of(record)));
    files.put(OTHER, bytes("bad"));

    var reading = read(files, receipts(), new OwnershipIndex.Partial(Set.of(PATH)));

    assertEquals(Set.of(acceptance), reading.acceptances().keySet());
    assertEquals(List.of(record), reading.index().orElseThrow().chunks().get(PATH));
    assertEquals(
        breaks(
            new OwnershipIndex.Break("R-INDEX-7", "index/" + PATH),
            new OwnershipIndex.Break("R-INDEX-17", "index/" + PATH),
            new OwnershipIndex.Break("R-INDEX-18", "index/" + PATH),
            new OwnershipIndex.Break("R-INDEX-22", "index/" + PATH),
            new OwnershipIndex.Break("R-INDEX-83", "index"),
            new OwnershipIndex.Break("R-INDEX-84", "index/" + OwnershipIndex.acceptancePath(3)),
            new OwnershipIndex.Break("R-INDEX-86", "index/" + acceptance)),
        reading.breaks());
  }

  @Test
  void missingAndInvalidManifestFollowAcceptanceChecks() {
    var files = files();
    String acceptance = OwnershipIndex.acceptancePath(1);
    files.put(acceptance, bytes("{\"receipt\":\"r-000000000001\"}"));
    files.put(PATH, bytes("bad"));
    var receipts = receipts();
    receipts.put("r-000000000001", JSON.readTree("{\"index\":{}}"));

    var missing = read(files, receipts, new OwnershipIndex.Whole());

    assertEquals(
        breaks(
            new OwnershipIndex.Break("R-INDEX-25", "index"),
            new OwnershipIndex.Break("R-INDEX-13", "index/" + PATH),
            new OwnershipIndex.Break("R-INDEX-7", "index/" + PATH)),
        missing.breaks());
    assertEquals(Set.of(acceptance), missing.acceptances().keySet());

    files.put(OwnershipIndex.MANIFEST, bytes("bad"));
    var invalid = read(files, receipts, new OwnershipIndex.Whole());

    assertEquals(
        breaks(new OwnershipIndex.Break("R-INDEX-5", "index/manifest.json")), invalid.breaks());
    assertEquals(Optional.empty(), invalid.index());
    assertEquals(Set.of(acceptance), invalid.acceptances().keySet());
  }

  @Test
  void acceptanceIsCheckedBeforeTheManifestUsesIt() {
    var files = files();
    files.put(OwnershipIndex.MANIFEST, OwnershipIndex.Manifest.empty().bytes());
    files.put(OwnershipIndex.acceptancePath(1), bytes("{\"after\":\"wrong\",\"receipt\":\"\"}"));

    var reading = read(files, receipts(), new OwnershipIndex.Whole());

    assertEquals(
        breaks(
            new OwnershipIndex.Break("R-INDEX-86", "index/" + OwnershipIndex.acceptancePath(1)),
            new OwnershipIndex.Break("R-INDEX-88", "index/manifest.json")),
        reading.breaks());
    assertEquals(1, reading.acceptances().size());
    assertEquals(OwnershipIndex.Manifest.empty(), reading.index().orElseThrow().manifest());
  }

  @Test
  void schemaInvalidManifestStopsChunksAfterAcceptances() {
    var registry =
        SchemaRegistry.withDialect(
            Dialects.getDraft202012(),
            b -> b.schemas(Map.of("https://test.invalid/schema", "{\"required\":[\"elements\"]}")));
    var manifestSchema = registry.getSchema(SchemaLocation.of("https://test.invalid/schema"));
    var files = files();
    files.put(OwnershipIndex.MANIFEST, bytes("{}"));
    files.put(OwnershipIndex.acceptancePath(1), bytes("{\"receipt\":\"r-000000000001\"}"));
    files.put(PATH, bytes("bad"));

    var reading =
        OwnershipIndex.read(
            files,
            false,
            receipts(),
            new OwnershipIndex.Whole(),
            new OwnershipIndex.Schemas(manifestSchema, schemas().acceptance()));

    assertEquals(
        breaks(
            new OwnershipIndex.Break("R-INDEX-6", "index/manifest.json"),
            new OwnershipIndex.Break("R-INDEX-86", "index/" + OwnershipIndex.acceptancePath(1))),
        reading.breaks());
    assertEquals(Optional.empty(), reading.index());
    assertEquals(1, reading.acceptances().size());
  }

  private static OwnershipIndex.Index held() {
    var elements = new TreeMap<String, Integer>(ReferenceJson::compareCodePoints);
    elements.put("floor", 1);
    var roles = new TreeMap<String, OwnershipIndex.Role>(ReferenceJson::compareCodePoints);
    roles.put("core:base", new OwnershipIndex.Role("body", 1, false));
    var manifest =
        new OwnershipIndex.Manifest(
            elements,
            new TreeMap<>(ReferenceJson::compareCodePoints),
            2,
            2,
            "r-000000000001",
            roles);
    var chunks = new TreeMap<String, List<OwnershipIndex.Record>>(ReferenceJson::compareCodePoints);
    chunks.put(
        OwnershipIndex.Chunk.of(DIMENSION, 3, 1).path(),
        List.of(
            new OwnershipIndex.Record(3, 0, 1, 1, 1, 1, 0, List.of()),
            new OwnershipIndex.Record(4, 0, 1, 1, 1, 1, 0, List.of())));
    return new OwnershipIndex.Index(manifest, chunks);
  }

  @Test
  void aScopedClaimRetiresOnlyTheLiveRecordsOfItsOwnRoleAndAnUnscopedWriteRetiresThemAll() {
    var declared = new TreeMap<String, OwnershipIndex.Role>(ReferenceJson::compareCodePoints);
    declared.put("core:base", new OwnershipIndex.Role("body", 1, false));
    declared.put("shapes:glaze", new OwnershipIndex.Role("overlay", 9, true));
    var cells =
        List.of(
            new OwnershipIndex.Cell(
                3, 0, 1, new OwnershipIndex.Owned("paint", "shapes:glaze"), List.of()),
            new OwnershipIndex.Cell(
                4, 0, 1, new OwnershipIndex.Owned("paint", "core:base"), List.of()));

    OwnershipIndex.Index merged =
        OwnershipIndex.merge(
            held(), DIMENSION, declared, cells, "r-000000000002", List.of(), Set.of());

    // The claim at x 3 leaves floor's record under core:base live and adds paint's under the
    // scoped role, which gets the next id, 2; the write at x 4 retires floor's record.
    assertEquals(
        List.of(
            new OwnershipIndex.Record(3, 0, 1, 1, 1, 1, 0, List.of()),
            new OwnershipIndex.Record(3, 0, 1, 2, 2, 2, 0, List.of()),
            new OwnershipIndex.Record(4, 0, 1, 1, 1, 1, 2, List.of()),
            new OwnershipIndex.Record(4, 0, 1, 1, 2, 2, 0, List.of())),
        merged.chunks().get(OwnershipIndex.Chunk.of(DIMENSION, 3, 1).path()));
    assertEquals(
        new OwnershipIndex.Role("overlay", 2, true), merged.manifest().roles().get("shapes:glaze"));
  }

  @Test
  void aScopedClaimReplacesTheLiveRecordOfItsOwnRole() {
    var declared = new TreeMap<String, OwnershipIndex.Role>(ReferenceJson::compareCodePoints);
    declared.put("core:base", new OwnershipIndex.Role("body", 1, false));
    declared.put("shapes:glaze", new OwnershipIndex.Role("overlay", 9, true));
    var first =
        List.of(
            new OwnershipIndex.Cell(
                3, 0, 1, new OwnershipIndex.Owned("paint", "shapes:glaze"), List.of()));
    OwnershipIndex.Index claimed =
        OwnershipIndex.merge(
            held(), DIMENSION, declared, first, "r-000000000002", List.of(), Set.of());

    OwnershipIndex.Index replaced =
        OwnershipIndex.merge(
            claimed,
            DIMENSION,
            declared,
            List.of(
                new OwnershipIndex.Cell(
                    3, 0, 1, new OwnershipIndex.Owned("stripe", "shapes:glaze"), List.of())),
            "r-000000000003",
            List.of(),
            Set.of());

    // paint's record ends and stripe's begins, and floor's record under core:base stays live.
    assertEquals(
        List.of(
            new OwnershipIndex.Record(3, 0, 1, 1, 1, 1, 0, List.of()),
            new OwnershipIndex.Record(3, 0, 1, 2, 2, 2, 3, List.of()),
            new OwnershipIndex.Record(3, 0, 1, 2, 3, 3, 0, List.of())),
        replaced.chunks().get(OwnershipIndex.Chunk.of(DIMENSION, 3, 1).path()).subList(0, 3));
  }

  @Test
  void
      aReleaseRetiresTheRecordsOfTheReleasedElementsInTheChunksTheReceiptNamesAndKeepsAnOwnersShare() {
    var elements = new TreeMap<String, Integer>(ReferenceJson::compareCodePoints);
    elements.put("gate", 1);
    elements.put("wall", 2);
    var roles = new TreeMap<String, OwnershipIndex.Role>(ReferenceJson::compareCodePoints);
    roles.put("core:base", new OwnershipIndex.Role("body", 1, false));
    var manifest =
        new OwnershipIndex.Manifest(
            elements,
            new TreeMap<>(ReferenceJson::compareCodePoints),
            3,
            2,
            "r-000000000001",
            roles);
    var chunks = new TreeMap<String, List<OwnershipIndex.Record>>(ReferenceJson::compareCodePoints);
    String path = OwnershipIndex.Chunk.of(DIMENSION, 3, 1).path();
    // gate's record at x 3, and wall's at x 4 which gate co-owns.
    chunks.put(
        path,
        List.of(
            new OwnershipIndex.Record(3, 0, 1, 1, 1, 1, 0, List.of()),
            new OwnershipIndex.Record(4, 0, 1, 1, 2, 1, 0, List.of(1))));
    var declared = new TreeMap<String, OwnershipIndex.Role>(ReferenceJson::compareCodePoints);
    declared.put("core:base", new OwnershipIndex.Role("body", 1, false));

    // The plan writes the cell at x 9 of the same chunk, owned by nobody, and releases gate.
    OwnershipIndex.Index merged =
        OwnershipIndex.merge(
            new OwnershipIndex.Index(manifest, chunks),
            DIMENSION,
            declared,
            List.of(new OwnershipIndex.Cell(9, 0, 1, new OwnershipIndex.Ownerless(), List.of())),
            "r-000000000002",
            List.of("gate", "ghost"),
            Set.of(path));

    // Gate's record ends, and wall's ends and is added again without gate.
    assertEquals(
        List.of(
            new OwnershipIndex.Record(3, 0, 1, 1, 1, 1, 2, List.of()),
            new OwnershipIndex.Record(4, 0, 1, 1, 2, 1, 2, List.of(1)),
            new OwnershipIndex.Record(4, 0, 1, 1, 2, 2, 0, List.of())),
        merged.chunks().get(path));
    // A chunk the receipt does not name is not read.
    assertEquals(
        chunks.get(path),
        OwnershipIndex.merge(
                new OwnershipIndex.Index(manifest, chunks),
                DIMENSION,
                declared,
                List.of(
                    new OwnershipIndex.Cell(9, 0, 1, new OwnershipIndex.Ownerless(), List.of())),
                "r-000000000002",
                List.of("gate"),
                Set.of())
            .chunks()
            .get(path));
  }

  @Test
  void releaseKeepsOnlySharesNotRetiredByOverlappingWrites() {
    var elements = new TreeMap<String, Integer>(ReferenceJson::compareCodePoints);
    elements.put("gate", 1);
    elements.put("wall", 2);
    var roles = new TreeMap<String, OwnershipIndex.Role>(ReferenceJson::compareCodePoints);
    roles.put("base", new OwnershipIndex.Role("body", 1, false));
    roles.put("overlay", new OwnershipIndex.Role("overlay", 2, true));
    roles.put("other", new OwnershipIndex.Role("overlay", 3, true));
    var manifest =
        new OwnershipIndex.Manifest(
            elements,
            new TreeMap<>(ReferenceJson::compareCodePoints),
            3,
            4,
            "r-000000000001",
            roles);

    String path = OwnershipIndex.Chunk.of(DIMENSION, 0, 0).path();
    var chunks = new TreeMap<String, List<OwnershipIndex.Record>>(ReferenceJson::compareCodePoints);
    chunks.put(
        path,
        List.of(
            new OwnershipIndex.Record(0, 0, 0, 2, 2, 1, 0, List.of(1)),
            new OwnershipIndex.Record(1, 0, 0, 2, 2, 1, 0, List.of(1)),
            new OwnershipIndex.Record(2, 0, 0, 2, 2, 1, 0, List.of(1)),
            new OwnershipIndex.Record(3, 0, 0, 2, 2, 1, 0, List.of(1)),
            new OwnershipIndex.Record(4, 0, 0, 2, 2, 1, 0, List.of(1))));

    var cells =
        List.of(
            new OwnershipIndex.Cell(0, 0, 0, new OwnershipIndex.Ownerless(), List.of()),
            new OwnershipIndex.Cell(1, 0, 0, new OwnershipIndex.Owned("wall", "base"), List.of()),
            new OwnershipIndex.Cell(
                2, 0, 0, new OwnershipIndex.Owned("wall", "overlay"), List.of()),
            new OwnershipIndex.Cell(3, 0, 0, new OwnershipIndex.Owned("wall", "other"), List.of()));

    var merged =
        OwnershipIndex.merge(
            new OwnershipIndex.Index(manifest, chunks),
            DIMENSION,
            roles,
            cells,
            "r-000000000002",
            List.of("gate"),
            Set.of(path));

    assertEquals(
        List.of(
            new OwnershipIndex.Record(0, 0, 0, 2, 2, 1, 2, List.of(1)),
            new OwnershipIndex.Record(1, 0, 0, 1, 2, 2, 0, List.of()),
            new OwnershipIndex.Record(1, 0, 0, 2, 2, 1, 2, List.of(1)),
            new OwnershipIndex.Record(2, 0, 0, 2, 2, 1, 2, List.of(1)),
            new OwnershipIndex.Record(2, 0, 0, 2, 2, 2, 0, List.of()),
            new OwnershipIndex.Record(3, 0, 0, 2, 2, 1, 2, List.of(1)),
            new OwnershipIndex.Record(3, 0, 0, 2, 2, 2, 0, List.of()),
            new OwnershipIndex.Record(3, 0, 0, 3, 2, 2, 0, List.of()),
            new OwnershipIndex.Record(4, 0, 0, 2, 2, 1, 2, List.of(1)),
            new OwnershipIndex.Record(4, 0, 0, 2, 2, 2, 0, List.of())),
        merged.chunks().get(path));
  }
}
