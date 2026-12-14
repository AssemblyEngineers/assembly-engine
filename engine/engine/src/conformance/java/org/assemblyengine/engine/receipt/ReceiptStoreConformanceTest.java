package org.assemblyengine.engine.receipt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.reader.Refusal;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/// Runs every case under `engine/conformance/fixtures/receipt` through the receipt store's reader,
/// as the module that implements the receipt contract must: the reader refuses each case that
/// breaks a requirement in the list below, naming the requirement its row gives, and accepts every
/// other case, those that break `none` and those that break a requirement the list leaves out. The
/// cases are found by listing the directory and the requirement each breaks by its row in the
/// fixture index, so a new case runs without a change here, and a missing row or an empty directory
/// fails. What a run of `ae apply` writes into a store is checked by the conformance tests of
/// `cli`.
class ReceiptStoreConformanceTest {
  private static final Path FIXTURES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "receipt");
  // The requirements a reader refuses a store for. A store that breaks another, such as a done
  // rollback stopped before the receipt it names moved, is one a reader accepts.
  private static final Set<String> REFUSED =
      Set.of(
          "R-RCPT-2",
          "R-RCPT-3",
          "R-RCPT-5",
          "R-RCPT-6",
          "R-RCPT-7",
          "R-RCPT-8",
          "R-RCPT-9",
          "R-RCPT-10",
          "R-RCPT-11",
          "R-RCPT-12",
          "R-RCPT-23",
          "R-RCPT-24",
          "R-RCPT-25",
          "R-RCPT-28",
          "R-RCPT-29",
          "R-RCPT-30",
          "R-RCPT-31",
          "R-RCPT-32",
          "R-RCPT-35",
          "R-RCPT-36",
          "R-RCPT-38",
          "R-RCPT-39",
          "R-RCPT-47",
          "R-RCPT-175",
          "R-RCPT-197",
          "R-RCPT-200",
          "R-RCPT-201",
          "R-RCPT-202",
          "R-RCPT-203");

  @TestFactory
  Stream<DynamicTest> everyCase() throws IOException {
    Map<String, String> breaks = indexedBreaks();
    List<Path> cases;
    try (Stream<Path> entries = Files.list(FIXTURES)) {
      cases = entries.filter(Files::isDirectory).sorted().toList();
    }

    assertFalse(cases.isEmpty(), "the receipt fixtures hold no case");
    assertEquals(
        breaks.keySet().stream().sorted().toList(),
        cases.stream().map(directory -> directory.getFileName().toString()).toList(),
        "the cases of the index and the case directories");

    return cases.stream()
        .map(directory -> {
          String name = directory.getFileName().toString();
          return dynamicTest(name, () -> read(directory, breaks.get(name)));
        });
  }

  private void read(Path directory, String breaks) throws IOException {
    Reading<List<StoredReceipt>> reading = new ReceiptStore(directory).read();

    if (!REFUSED.contains(breaks)) {
      assertInstanceOf(Reading.Accepted.class, reading);
    } else {
      var refused = assertInstanceOf(Reading.Refused.class, reading).refusal();
      Optional<Rule> rule = ruleOf(refused);

      assertEquals(breaks, rule.map(Rule::id).orElse(refused.reason()), refused.reason());
      assertEquals(rule.orElseThrow().cause(), refused.cause(), refused.reason());
    }
  }

  // The rule a refusal reports, with the cause it is refused for, by the words of its reason, in
  // the order the reader checks them. A rule between receipts is found at a receipt and names the
  // others it involves.
  private static final String AT_RECEIPT = "receipts/r-[0-9]{12}: ";
  private static final String RECEIPT = "r-[0-9]{12}";
  private static final String ROLLS_BACK = AT_RECEIPT + "rolls_back names " + RECEIPT + ", which ";
  private static final String ROLLED_BACK = RECEIPT + ", the receipt it rolls back";
  private static final String REQUEST_OF = "the request of " + RECEIPT;
  private static final List<Rule> RULES =
      List.of(
          rule("receipts/.* is not a receipt directory", "R-RCPT-2", Cause.WRONG_FILES),
          rule("receipts/.* is not the id r-[0-9]{12}", "R-RCPT-3", Cause.MISNAMED),
          rule("receipts/[^ :]* does not hold receipt\\.json, .*", "R-RCPT-5", Cause.WRONG_FILES),
          rule(
              ".*receipt\\.json names a request, but the directory holds no request\\.json",
              "R-RCPT-5",
              Cause.WRONG_FILES),
          rule(
              ".*the directory holds a request\\.json, but receipt\\.json names no request",
              "R-RCPT-5",
              Cause.WRONG_FILES),
          rule(".*: receipt\\.json is not canonical JSON", "R-RCPT-6", Cause.NOT_CANONICAL),
          rule(".*: request\\.json is not canonical JSON", "R-RCPT-10", Cause.NOT_CANONICAL),
          rule(
              ".*: request\\.json is not a transaction request",
              "R-RCPT-11",
              Cause.INVALID_MEMBERS),
          rule(".*: receipt_id is not the name of the directory", "R-RCPT-8", Cause.MISNAMED),
          rule(
              ".*: request is not the fingerprint of request\\.json",
              "R-RCPT-9",
              Cause.INCONSISTENT),
          rule(
              ".*: key is not the plan id, a colon and the receipt id",
              "R-RCPT-12",
              Cause.INCONSISTENT),
          rule(".*: result\\.key is not the key of the request", "R-RCPT-23", Cause.INCONSISTENT),
          rule(
              ".*: result\\.cells is not the count of cells of the request",
              "R-RCPT-25",
              Cause.INCONSISTENT),
          rule(
              ".*: result\\.request is not the receipt's request", "R-RCPT-47", Cause.INCONSISTENT),
          rule(".*: receipt\\.json .*", "R-RCPT-7", Cause.INVALID_MEMBERS),
          rule(
              ROLLS_BACK + "(is not a receipt of the store|does not have a lower id)",
              "R-RCPT-28",
              Cause.INCONSISTENT),
          rule(ROLLS_BACK + "is not an apply receipt", "R-RCPT-29", Cause.INCONSISTENT),
          rule(ROLLS_BACK + "is not done or rolled_back", "R-RCPT-30", Cause.INCONSISTENT),
          rule(
              AT_RECEIPT + "plan_id is not the plan id of " + ROLLED_BACK,
              "R-RCPT-31",
              Cause.INCONSISTENT),
          rule(
              AT_RECEIPT + "dimension is not the dimension of " + ROLLED_BACK,
              "R-RCPT-32",
              Cause.INCONSISTENT),
          rule(
              AT_RECEIPT + "masks are not the masks of " + REQUEST_OF,
              "R-RCPT-175",
              Cause.INCONSISTENT),
          rule(
              AT_RECEIPT
                  + "units are not the units of "
                  + REQUEST_OF
                  + " in the order a rollback sends",
              "R-RCPT-200",
              Cause.INCONSISTENT),
          rule(
              AT_RECEIPT + "a cell's expect is not the write of its cell in " + REQUEST_OF,
              "R-RCPT-35",
              Cause.INCONSISTENT),
          rule(
              AT_RECEIPT + "a cell's write is not the expect of its cell in " + REQUEST_OF,
              "R-RCPT-36",
              Cause.INCONSISTENT),
          rule(
              AT_RECEIPT + "its status is rolled_back, but no done rollback receipt names it",
              "R-RCPT-38",
              Cause.INCONSISTENT),
          rule(
              ROLLS_BACK + RECEIPT + ", a rollback receipt that has not failed, already names",
              "R-RCPT-39",
              Cause.INCONSISTENT),
          rule(
              AT_RECEIPT + "sends a transaction, but " + ROLLED_BACK + ", sends none",
              "R-RCPT-197",
              Cause.INCONSISTENT),
          rule(
              AT_RECEIPT
                  + "(left is not in ascending order of y, then z, then x"
                  + "|left holds a position that is no cell of "
                  + REQUEST_OF
                  + "|left holds a position, but "
                  + ROLLED_BACK
                  + ", has no request)",
              "R-RCPT-201",
              Cause.INCONSISTENT),
          rule(
              AT_RECEIPT
                  + "it has (a request, and left holds every cell of "
                  + REQUEST_OF
                  + "|no request, and left does not hold every cell of "
                  + REQUEST_OF
                  + ")",
              "R-RCPT-202",
              Cause.INCONSISTENT),
          rule(
              AT_RECEIPT + "left holds part of a unit of " + REQUEST_OF,
              "R-RCPT-203",
              Cause.INCONSISTENT));

  /// A requirement of the receipt reader, the cause it is refused for, and the words of the reason
  /// it gives.
  private record Rule(Pattern reason, String id, Cause cause) {}

  private static Rule rule(String reason, String id, Cause cause) {
    return new Rule(Pattern.compile(reason), id, cause);
  }

  private static Optional<Rule> ruleOf(Refusal refusal) {
    return RULES.stream()
        .filter(rule -> rule.reason().matcher(refusal.reason()).matches())
        .findFirst();
  }

  // The requirement each case breaks, by case name, from the rows of the index table, whose
  // columns are the case, what it breaks, the plan, the case it follows, its requirements and what
  // it shows.
  private Map<String, String> indexedBreaks() throws IOException {
    var breaks = new LinkedHashMap<String, String>();
    List<String> lines = Files.readAllLines(FIXTURES.resolve("README.md"), StandardCharsets.UTF_8);
    var rows = new ArrayList<String[]>();
    boolean inCases = false;
    for (String line : lines) {
      inCases = inCases ? true : line.equals("## Cases");
      if (inCases && line.startsWith("| `")) {
        rows.add(line.split("\\|"));
      }
    }

    for (String[] row : rows) {
      breaks.put(strip(row[1]), strip(row[2]));
    }
    return breaks;
  }

  private static String strip(String cell) {
    return cell.strip().replace("`", "");
  }
}
