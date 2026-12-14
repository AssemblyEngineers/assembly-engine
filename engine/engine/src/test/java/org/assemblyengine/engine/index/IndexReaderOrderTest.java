package org.assemblyengine.engine.index;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins the order the reader checks an index in. An index that breaks several requirements is
/// refused with the first one the reader reaches, so each test breaks a step and every step after
/// it, and expects the refusal of the earlier one. The sites are written by hand: one receipt has
/// merged, and the files of the index are the ones each test lays down over it.
class IndexReaderOrderTest {
  private static final String PLAN = "p-0123456789abcdef";
  private static final String DIMENSION = "minecraft:overworld";
  private static final Chunk HOME = Chunk.of(DIMENSION, new Position(0, 0, 0));
  private static final Chunk NEXT = Chunk.of(DIMENSION, new Position(16, 0, 0));
  private static final Chunk FAR = Chunk.of(DIMENSION, new Position(32, 0, 0));
  private static final String ACCEPTED = "index/" + IndexAcceptance.path(1);
  private static final Content STONE = new Content.Plain("minecraft:stone", Map.of());
  private static final byte[] JUNK = {1};
  private static final String PRINT = "sha256:" + "0".repeat(64);

  @TempDir Path site;

  private List<StoredReceipt> receipts;
  private String receipt;
  // The fingerprint of each chunk file that the test wrote, which the manifest lists.
  private final Map<String, String> listed = new TreeMap<>(CodePointOrder.INSTANCE);

  // Merges one receipt, so the acceptance files below have a receipt with an index to name, and
  // clears the index it wrote.
  @BeforeEach
  void mergeOneReceiptAndClearItsIndex() throws IOException {
    var air = new Content.Plain("minecraft:air", Map.of());
    var unit = List.of(new Cell(new Position(0, 0, 0), air, STONE));
    StoredReceipt done =
        IndexSites.done(
            site,
            PLAN,
            id ->
                new TransactionRequest(
                    PLAN + ":" + id, DIMENSION, 1728600, Map.of(), List.of(unit)));
    IndexSites.merge(site, done, IndexSites.plan(PLAN, new ReceiptStore(site).request(done), "x"));
    receipts = ((Reading.Accepted<List<StoredReceipt>>) new ReceiptStore(site).read()).value();
    receipt = receipts.getFirst().id();

    try (var paths = Files.walk(site.resolve(IndexReader.INDEX))) {
      for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
        Files.delete(path);
      }
    }
  }

  private void write(String relative, byte[] bytes) throws IOException {
    Path file = site.resolve(relative);
    Files.createDirectories(file.getParent());
    Files.write(file, bytes);
  }

  private void write(String relative, String text) throws IOException {
    write(relative, text.getBytes(StandardCharsets.UTF_8));
  }

  // Writes the chunk file of the bytes and lists their fingerprint, as a manifest does.
  private void chunk(Chunk chunk, byte[] bytes) throws IOException {
    write("index/" + chunk.path(), bytes);
    listed.put(chunk.path(), Fingerprint.of(bytes).text());
  }

  private void chunk(Chunk chunk, List<IndexRecord> records) throws IOException {
    chunk(chunk, ChunkFile.write(records));
  }

  // A chunk file that holds one record every requirement accepts.
  private void goodChunk(Chunk chunk) throws IOException {
    chunk(chunk, List.of(record(chunk.cx() * 16, 0, 1, 1, 1, 0)));
  }

  private IndexManifest manifest() {
    return new IndexManifest(
        new TreeMap<>(Map.of("a", 1, "b", 2)),
        new TreeMap<>(
            Map.of(
                "core:base", new IndexManifest.Role("body", 1, false),
                "core:rail", new IndexManifest.Role("edge", 2, true),
                "core:glaze", new IndexManifest.Role("surface", 3, true))),
        3,
        4,
        new TreeMap<>(listed),
        receipt);
  }

  // Writes the manifest and the acceptance file that vouches for it.
  private void publish(IndexManifest manifest) throws IOException {
    byte[] bytes = manifest.bytes();
    write("index/" + IndexManifest.NAME, bytes);
    write(ACCEPTED, acceptance(Fingerprint.of(bytes).text(), receipt));
  }

  private void publish() throws IOException {
    publish(manifest());
  }

  private static byte[] acceptance(String after, String named) {
    var retired =
        new IndexAcceptance.Accepted(
            new Position(0, 0, 0), List.of(), "a", STONE, STONE, "core:base", named);

    return new IndexAcceptance(after, DIMENSION, named, List.of(retired), PRINT, 0).bytes();
  }

  private static IndexRecord record(
      long x, long y, int role, int element, long since, long until, Integer... coOwners) {
    return new IndexRecord(x, y, 0, role, element, since, until, List.of(coOwners));
  }

  // The refusal as its cause, its path and its reason.
  private static String shown(Reading<IndexView> reading) {
    var refused = ((Reading.Refused<IndexView>) reading).refusal();

    return refused.cause().text() + " " + refused.file().orElseThrow() + ": " + refused.reason();
  }

  private static String outcome(Reading<IndexView> reading) {
    return switch (reading) {
      case Reading.Accepted<IndexView> _ -> "accepted";
      case Reading.Refused<IndexView> refused -> refused.refusal().reason();
    };
  }

  private String whole() throws IOException {
    return shown(IndexReader.whole(site, receipts));
  }

  private String part(Chunk... asked) throws IOException {
    return shown(IndexReader.part(site, receipts, List.of(asked)));
  }

  // The whole read and the read of the chunks asked, which both refuse the same way.
  private List<String> wholeAndPart(Chunk... asked) throws IOException {
    return List.of(whole(), part(asked));
  }

  private static List<String> both(String refusal) {
    return List.of(refusal, refusal);
  }

  @Test
  void refusesAPendingChangeBeforeLookingAtAnyFileOfTheIndex() throws IOException {
    write(IndexReader.PENDING, "{}");
    write("index/stray.txt", "x");
    write("index/accepted/stray.txt", "x");

    String pending = "pending .ae/index/pending.json: a change to the index is pending";

    assertEquals(pending, whole());
    assertEquals(pending, part());
  }

  @Test
  void refusesTheFirstFileOfTheIndexWhosePathIsWrongInOrderOfPath() throws IOException {
    write("index/a.own", "x");
    write("index/b.txt", "x");

    assertEquals("wrong_files index/a.own: the path is not a chunk file's path", whole());

    write("index/0.txt", "x");

    assertEquals("wrong_files index: index/0.txt is not a file of the index", whole());
  }

  @Test
  void checksEveryFilePathBeforeTheNumberingOfTheAcceptanceFiles() throws IOException {
    write("index/" + IndexAcceptance.path(2), "x");
    write("index/zzz.txt", "x");

    assertEquals("wrong_files index: index/zzz.txt is not a file of the index", whole());
  }

  @Test
  void checksEveryFilePathBeforeReadingTheManifestOrAnAcceptanceFile() throws IOException {
    write("index/" + IndexManifest.NAME, "x");
    write(ACCEPTED, "x");
    write("index/zzz.txt", "x");

    assertEquals("wrong_files index: index/zzz.txt is not a file of the index", whole());
  }

  @Test
  void checksTheNamesOfThePartsAcceptanceFilesBeforeTheirNumbering() throws IOException {
    write("index/" + IndexAcceptance.path(2), "x");
    write("index/accepted/zzz.txt", "x");

    assertEquals("wrong_files index: index/accepted/zzz.txt is not a file of the index", part());
  }

  @Test
  void checksTheNumberingOfTheAcceptanceFilesBeforeReadingAny() throws IOException {
    write("index/" + IndexAcceptance.path(1), "not json");
    write("index/" + IndexAcceptance.path(3), "not json");

    String refusal = "wrong_files index: the acceptance files are not numbered from 1 with no gap";

    assertEquals(both(refusal), wholeAndPart());
  }

  @Test
  void readsTheAcceptanceFilesOneAfterTheOtherInOrderOfTheirNumbers() throws IOException {
    String second = "index/" + IndexAcceptance.path(2);
    write(ACCEPTED, acceptance(PRINT, "r-000000000009"));
    write(second, "not json");

    String notIndexed =
        "inconsistent " + ACCEPTED + ": the receipt the acceptance file names has no index";

    assertEquals(both(notIndexed), wholeAndPart());

    write(ACCEPTED, "not json");
    write(second, "{}");

    String notCanonical =
        "not_canonical " + ACCEPTED + ": the acceptance file is not canonical JSON";

    assertEquals(both(notCanonical), wholeAndPart());

    write(ACCEPTED, "{}");
    write(second, "not json");

    String invalid =
        "invalid_members " + ACCEPTED + ": " + ACCEPTED + " the file must have the member after";

    assertEquals(both(invalid), wholeAndPart());
  }

  @Test
  void readsTheAcceptanceFilesBeforeTheManifest() throws IOException {
    write("index/" + IndexManifest.NAME, "not json");
    write(ACCEPTED, "not json");

    String notCanonical =
        "not_canonical " + ACCEPTED + ": the acceptance file is not canonical JSON";

    assertEquals(both(notCanonical), wholeAndPart());

    Files.delete(site.resolve("index/" + IndexManifest.NAME));

    assertEquals(both(notCanonical), wholeAndPart());
  }

  @Test
  void refusesAReceiptWithAnIndexWhenThereIsNoManifest() throws IOException {
    String refusal = "inconsistent index: a receipt has an index but there is no manifest";

    assertEquals(both(refusal), wholeAndPart());
  }

  @Test
  void readsTheManifestAsCanonicalJsonBeforeItsSchema() throws IOException {
    String path = "index/" + IndexManifest.NAME;
    write(path, "not json");

    String notCanonical = "not_canonical " + path + ": the manifest is not canonical JSON";

    assertEquals(both(notCanonical), wholeAndPart());

    write(path, "{}");

    String invalid =
        "invalid_members " + path + ": " + path + " the file must have the member elements";

    assertEquals(both(invalid), wholeAndPart());
  }

  @Test
  void refusesTwoMembersOfOneIdBeforeAnIdPastItsCounter() throws IOException {
    var manifest = manifest();
    var twoOfOneId = new TreeMap<>(Map.of("a", 1, "b", 1));
    // The counter 1 is not above either id.
    publish(
        new IndexManifest(
            twoOfOneId, manifest.roles(), 1, manifest.nextRole(), manifest.files(), receipt));

    String path = "index/" + IndexManifest.NAME;

    assertEquals(
        both("inconsistent " + path + ": two members of a table have one id"), wholeAndPart());

    publish(
        new IndexManifest(manifest.elements(), manifest.roles(), 1, 4, manifest.files(), receipt));

    assertEquals(
        both("inconsistent " + path + ": an id is not less than its counter"), wholeAndPart());
  }

  @Test
  void checksTheIdsOfTheTablesBeforeWhoWroteTheManifest() throws IOException {
    var manifest = manifest();
    var pastItsCounter =
        new IndexManifest(manifest.elements(), manifest.roles(), 1, 4, manifest.files(), receipt);
    byte[] bytes = pastItsCounter.bytes();
    write("index/" + IndexManifest.NAME, bytes);
    // The acceptance file names another manifest than this one.
    write(ACCEPTED, acceptance(PRINT, receipt));

    String refusal =
        "inconsistent index/" + IndexManifest.NAME + ": an id is not less than its counter";

    assertEquals(both(refusal), wholeAndPart());
  }

  @Test
  void trustsTheLastAcceptanceOfTheManifestsReceiptBeforeTheReceiptsThatHaveAnIndex()
      throws IOException {
    String path = "index/" + IndexManifest.NAME;
    byte[] bytes = manifest().bytes();
    write(path, bytes);
    // The receipt's own index is an earlier manifest than this one, so only an acceptance file can
    // vouch for it.
    write(ACCEPTED, acceptance(PRINT, receipt));

    String other =
        "inconsistent "
            + path
            + ": the last acceptance file of the manifest's receipt wrote another manifest";

    assertEquals(both(other), wholeAndPart());

    write(ACCEPTED, acceptance(Fingerprint.of(bytes).text(), receipt));

    assertInstanceOf(Reading.Accepted.class, IndexReader.whole(site, receipts));
    assertInstanceOf(Reading.Accepted.class, IndexReader.part(site, receipts, List.of()));
  }

  @Test
  void refusesAManifestNoAcceptanceFileAndNoReceiptVouchesFor() throws IOException {
    write("index/" + IndexManifest.NAME, manifest().bytes());

    String refusal =
        "inconsistent index/"
            + IndexManifest.NAME
            + ": the manifest's receipt does not have this manifest as its index.after";

    assertEquals(both(refusal), wholeAndPart());
  }

  @Test
  void readsTheManifestBeforeAnyChunkFile() throws IOException {
    chunk(HOME, JUNK);
    var manifest = manifest();
    publish(
        new IndexManifest(
            new TreeMap<>(Map.of("a", 1, "b", 1)),
            manifest.roles(),
            3,
            4,
            manifest.files(),
            receipt));

    String refusal =
        "inconsistent index/" + IndexManifest.NAME + ": two members of a table have one id";

    assertEquals(both(refusal), wholeAndPart(HOME));
  }

  @Test
  void refusesAChunkFileTheManifestDoesNotListBeforeOpeningIt() throws IOException {
    // The file is no record layout, which reading it would refuse.
    write("index/" + HOME.path(), JUNK);
    publish();

    String refusal =
        "fingerprint_mismatch index/"
            + HOME.path()
            + ": the manifest's files does not list the chunk file";

    assertEquals(both(refusal), wholeAndPart(HOME));
  }

  @Test
  void comparesTheFingerprintOfAChunkFileBeforeReadingItsLayout() throws IOException {
    write("index/" + HOME.path(), JUNK);
    listed.put(HOME.path(), PRINT);
    publish();

    String refusal =
        "fingerprint_mismatch index/"
            + HOME.path()
            + ": the manifest's files gives the chunk file another fingerprint";

    assertEquals(both(refusal), wholeAndPart(HOME));
  }

  @Test
  void refusesBytesThatAreNotTheLayoutOfAChunkFileAndAChunkFileWithNoRecord() throws IOException {
    chunk(HOME, JUNK);
    publish();

    String layout =
        "not_canonical index/" + HOME.path() + ": the chunk file is not a list of records";

    assertEquals(both(layout), wholeAndPart(HOME));

    chunk(HOME, List.of());
    publish();

    String empty = "invalid_records index/" + HOME.path() + ": the chunk file holds no record";

    assertEquals(both(empty), wholeAndPart(HOME));
  }

  @Test
  void readsTheChunkFilesInOrderOfTheirPathsAndReportsTheFirstThatIsBroken() throws IOException {
    write("index/" + HOME.path(), JUNK);
    listed.put(HOME.path(), PRINT);
    write("index/" + NEXT.path(), JUNK);
    publish();

    String another =
        "fingerprint_mismatch index/"
            + HOME.path()
            + ": the manifest's files gives the chunk file another fingerprint";

    assertEquals(both(another), wholeAndPart(HOME, NEXT));

    listed.clear();
    listed.put(NEXT.path(), PRINT);
    publish();

    String unlisted =
        "fingerprint_mismatch index/"
            + HOME.path()
            + ": the manifest's files does not list the chunk file";

    assertEquals(both(unlisted), wholeAndPart(HOME, NEXT));
  }

  @Test
  void readsTheChunkFilesAskedForInOrderOfTheirPathsWhateverTheOrderAsked() throws IOException {
    write("index/" + HOME.path(), JUNK);
    listed.put(HOME.path(), PRINT);
    write("index/" + FAR.path(), JUNK);
    listed.put(FAR.path(), PRINT);
    publish();

    var reading = IndexReader.part(site, receipts, List.of(FAR, HOME));

    String refusal =
        "fingerprint_mismatch index/"
            + HOME.path()
            + ": the manifest's files gives the chunk file another fingerprint";

    assertEquals(refusal, shown(reading));
  }

  @Test
  void readsEveryChunkFileBeforeRefusingAListedFileThatHasNone() throws IOException {
    write("index/" + NEXT.path(), JUNK);
    listed.put(NEXT.path(), PRINT);
    listed.put(HOME.path(), PRINT);
    listed.put(FAR.path(), PRINT);
    publish();

    String refusal =
        "fingerprint_mismatch index/"
            + NEXT.path()
            + ": the manifest's files gives the chunk file another fingerprint";

    assertEquals(refusal, whole());

    Files.delete(site.resolve("index/" + NEXT.path()));

    String absent =
        "fingerprint_mismatch index/"
            + IndexManifest.NAME
            + ": the manifest's files lists "
            + HOME.path()
            + ", which is absent";

    assertEquals(absent, whole());
  }

  @Test
  void refusesAListedFileThatHasNoneWhenTheReadReachesItInOrderOfPath() throws IOException {
    listed.put(HOME.path(), PRINT);
    write("index/" + NEXT.path(), JUNK);
    listed.put(NEXT.path(), PRINT);
    publish();

    String absent =
        "fingerprint_mismatch index/"
            + IndexManifest.NAME
            + ": the manifest's files lists "
            + HOME.path()
            + ", which is absent";

    assertEquals(absent, part(HOME, NEXT));

    Files.delete(site.resolve("index/" + NEXT.path()));
    write("index/" + HOME.path(), JUNK);

    String another =
        "fingerprint_mismatch index/"
            + HOME.path()
            + ": the manifest's files gives the chunk file another fingerprint";

    assertEquals(another, part(HOME, NEXT));
  }

  @Test
  void readsNoChunkFileOfAPartOfAnIndexThatHasNoManifest() throws IOException {
    var reading = IndexReader.part(site, List.of(), List.of(HOME));

    var view = ((Reading.Accepted<IndexView>) reading).value();

    assertEquals(Map.of(), view.chunks());
  }

  // The records that break the requirement and no requirement above it in the order the reader
  // checks them. The ones for a requirement below it may break it as well.
  private static List<IndexRecord> breaking(String requirement) {
    return switch (requirement) {
      // Two live scoped roles in one cell.
      case "R-INDEX-179" -> List.of(record(0, 1, 2, 1, 1, 0), record(0, 1, 3, 1, 1, 0));
      // The record retires at a receipt that did not merge.
      case "R-INDEX-23" -> List.of(record(0, 2, 1, 1, 1, 2));
      // The record begins at a receipt that did not merge.
      case "R-INDEX-22" -> List.of(record(0, 3, 1, 1, 2, 0));
      // The earlier record of the cell and role is still live when the later one begins.
      case "R-INDEX-21" -> List.of(record(0, 4, 1, 1, 1, 0), record(0, 4, 1, 1, 2, 0));
      // The record retires at the receipt it begins at.
      case "R-INDEX-20" -> List.of(record(0, 5, 1, 1, 1, 1));
      // The co-owners do not ascend.
      case "R-INDEX-19" -> List.of(record(0, 6, 1, 1, 1, 0, 2, 2));
      // The manifest has no element 9.
      case "R-INDEX-18" -> List.of(record(0, 7, 1, 9, 1, 0));
      // The manifest has no role 9.
      case "R-INDEX-17" -> List.of(record(0, 8, 9, 1, 1, 0));
      // Two records of one place in the order.
      case "R-INDEX-16" -> List.of(record(0, 9, 1, 1, 1, 0), record(0, 9, 1, 1, 1, 0));
      // The cell is in the next chunk.
      case "R-INDEX-15" -> List.of(record(16, 10, 1, 1, 1, 0));
      default -> throw new IllegalArgumentException(requirement);
    };
  }

  // The refusal of the home chunk file whose records break the requirement.
  private static String brokenBy(String requirement) {
    String reason =
        switch (requirement) {
          case "R-INDEX-179" -> "a cell holds two live records of scoped roles";
          case "R-INDEX-23" -> "a record's until is not an apply receipt with an index";
          case "R-INDEX-22" -> "a record's since is not an apply receipt with an index";
          case "R-INDEX-21" -> "two records of one cell and role overlap";
          case "R-INDEX-20" -> "a record's since and until are not receipt numbers in order";
          case "R-INDEX-19" -> "a record's co-owners are not ascending or include its element";
          case "R-INDEX-18" -> "a record names an element the manifest does not give";
          case "R-INDEX-17" -> "a record names a role the manifest does not give";
          case "R-INDEX-16" -> "the records are not in strictly ascending order";
          case "R-INDEX-15" -> "a record's cell is not in the chunk";
          default -> throw new IllegalArgumentException(requirement);
        };
    String cause =
        requirement.equals("R-INDEX-22") || requirement.equals("R-INDEX-23")
            ? "inconsistent"
            : "invalid_records";

    return cause + " index/" + HOME.path() + ": " + reason;
  }

  @Test
  void checksEachRequirementOfTheRecordsOverEveryRecordBeforeTheNext() throws IOException {
    // From the lowest requirement to the highest. The records for a later requirement come first
    // in the file, so the reader finds the earlier requirement broken in the last record.
    List<String> order =
        List.of(
            "R-INDEX-15",
            "R-INDEX-16",
            "R-INDEX-17",
            "R-INDEX-18",
            "R-INDEX-19",
            "R-INDEX-20",
            "R-INDEX-21",
            "R-INDEX-22",
            "R-INDEX-23",
            "R-INDEX-179");

    for (int first = 0; first < order.size(); first++) {
      var records = new ArrayList<IndexRecord>();
      for (int later = order.size() - 1; later >= first; later--) {
        records.addAll(breaking(order.get(later)));
      }

      chunk(HOME, records);
      publish();

      String requirement = order.get(first);

      assertEquals(both(brokenBy(requirement)), wholeAndPart(HOME), requirement);
    }
  }

  @Test
  void acceptsTheRecordsOfTheOrderWhenNothingInThemIsBroken() throws IOException {
    goodChunk(HOME);
    goodChunk(NEXT);
    publish();

    var whole = ((Reading.Accepted<IndexView>) IndexReader.whole(site, receipts)).value();
    var part =
        ((Reading.Accepted<IndexView>) IndexReader.part(site, receipts, List.of(HOME))).value();

    assertEquals(List.of(HOME.path(), NEXT.path()), List.copyOf(whole.chunks().keySet()));
    assertEquals(List.of(HOME.path()), List.copyOf(part.chunks().keySet()));
  }

  // A second apply the store holds `done` whose change the index has not merged, so it has no
  // index.
  private StoredReceipt unindexedApply() throws IOException {
    var air = new Content.Plain("minecraft:air", Map.of());
    var unit = List.of(new Cell(new Position(1, 0, 0), air, STONE));
    StoredReceipt done =
        IndexSites.done(
            site,
            PLAN,
            id ->
                new TransactionRequest(
                    PLAN + ":" + id, DIMENSION, 1728601, Map.of(), List.of(unit)));
    receipts = ((Reading.Accepted<List<StoredReceipt>>) new ReceiptStore(site).read()).value();

    return done;
  }

  @Test
  void refusesARecordThatNamesAnApplyWithNoIndexAsWhereItBeginsOrEnds() throws IOException {
    unindexedApply();

    for (String requirement : List.of("R-INDEX-22", "R-INDEX-23")) {
      chunk(HOME, breaking(requirement));
      publish();

      assertEquals(both(brokenBy(requirement)), wholeAndPart(HOME), requirement);
    }
  }

  @Test
  void refusesAnAcceptanceFileThatNamesAReceiptWithNoIndex() throws IOException {
    StoredReceipt unindexed = unindexedApply();
    write(ACCEPTED, acceptance(PRINT, unindexed.id()));

    String refusal =
        "inconsistent " + ACCEPTED + ": the receipt the acceptance file names has no index";

    assertEquals(both(refusal), wholeAndPart());
  }

  @Test
  void acceptsAnEndedScopedRecordBesideAnotherLiveScopedClaim() throws IOException {
    Path scenario = Files.createDirectory(site.resolve("ended-claim"));
    var air = new Content.Plain("minecraft:air", Map.of());
    var cell = new Cell(new Position(0, 0, 0), STONE, air);
    var unit = List.of(cell);

    String glazePlan = "p-0123456789abcdef";
    StoredReceipt glaze =
        IndexSites.done(
            scenario,
            glazePlan,
            id ->
                new TransactionRequest(
                    glazePlan + ":" + id, DIMENSION, 1728601, Map.of(), List.of(unit)));
    IndexSites.merge(
        scenario,
        glaze,
        IndexSites.claiming(
            glazePlan, new ReceiptStore(scenario).request(glaze), "paint", "core:glaze"));

    String basePlan = "p-1123456789abcdef";
    StoredReceipt base =
        IndexSites.done(
            scenario,
            basePlan,
            id ->
                new TransactionRequest(
                    basePlan + ":" + id, DIMENSION, 1728602, Map.of(), List.of(unit)));
    IndexSites.merge(
        scenario,
        base,
        IndexSites.plan(basePlan, new ReceiptStore(scenario).request(base), "wall"));

    String railPlan = "p-2123456789abcdef";
    StoredReceipt rail =
        IndexSites.done(
            scenario,
            railPlan,
            id ->
                new TransactionRequest(
                    railPlan + ":" + id, DIMENSION, 1728603, Map.of(), List.of(unit)));
    IndexSites.merge(
        scenario,
        rail,
        IndexSites.claiming(
            railPlan, new ReceiptStore(scenario).request(rail), "paint", "core:rail"));

    var records =
        List.of(
            new IndexRecord(0, 0, 0, 1, 1, 1, 2, List.of()),
            new IndexRecord(0, 0, 0, 2, 2, 2, 0, List.of()),
            new IndexRecord(0, 0, 0, 3, 1, 3, 0, List.of()));

    var current =
        ((Reading.Accepted<List<StoredReceipt>>) new ReceiptStore(scenario).read()).value();
    var wholeRead = IndexReader.whole(scenario, current);

    assertEquals("accepted", outcome(wholeRead));

    var whole = ((Reading.Accepted<IndexView>) wholeRead).value();

    var partRead = IndexReader.part(scenario, current, List.of(HOME));

    assertEquals("accepted", outcome(partRead));
    var part = ((Reading.Accepted<IndexView>) partRead).value();

    assertEquals(records, whole.chunks().get(HOME.path()));
    assertEquals(records, part.chunks().get(HOME.path()));
  }
}
