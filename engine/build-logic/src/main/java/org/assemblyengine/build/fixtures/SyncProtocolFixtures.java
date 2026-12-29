package org.assemblyengine.build.fixtures;

import com.networknt.schema.Schema;
import com.networknt.schema.SchemaLocation;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SchemaRegistryConfig;
import com.networknt.schema.dialect.Dialect;
import com.networknt.schema.dialect.Dialects;
import com.networknt.schema.keyword.NonValidationKeyword;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.assemblyengine.build.findings.Finding;
import org.assemblyengine.build.reference.Markdown;
import org.assemblyengine.build.reference.ReferenceJson;
import org.assemblyengine.build.reference.SnapshotChunks;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.dataformat.yaml.YAMLMapper;

/// The check that every sync protocol fixture agrees with the sync protocol's OpenAPI contract.
/// Each case is a request and the mod's answer: the answer must be canonical JSON that validates
/// against the schema of its operation and status, and the status must follow from the request (a
/// body that is not canonical gets `invalid_json`, a request its schemas refuse gets
/// `invalid_members`, and a valid one gets neither). It also checks the rules of the contract a
/// schema cannot state that the fixture README lists, some of them against the server the `info`
/// and `registry` cases describe, that every operation and status and every refusal and failure
/// code has a case, and the fixture index against the case directories and the contract's
/// requirement ids. Canonical JSON is read with `ReferenceJson`, never with an implementation.
public final class SyncProtocolFixtures {
  public static final String CONTRACT = "contracts/sync-protocol.openapi.yaml";
  static final String FIXTURES = "engine/conformance/fixtures/sync-protocol";

  private static final String INDEX = "README.md";
  private static final String REQUEST = "request.json";
  static final String RESPONSE = "response.json";
  // The cases that describe the one server every case is answered by.
  private static final String SERVER_INFO = "info";
  private static final String SERVER_REGISTRY = "registry";
  // The one site the server holds a protection list for, at the version the `info` case reports.
  private static final String HELD_SITE = "harbor";
  private static final String MEDIA = "/content/application~1json/schema";
  // The document is registered under an address of its own, so that its local references resolve.
  private static final String BASE = "https://assembly.invalid/sync-protocol.openapi.yaml";
  private static final Pattern MARKER = Pattern.compile("\\[(R-[^\\]\\s]*)\\]");
  private static final Pattern ID = Pattern.compile("R-SYNC-[1-9]\\d*");
  private static final Pattern CITED = Pattern.compile("`(R-[A-Z]+-[1-9]\\d*)`");
  private static final Pattern REQUEST_LINE = Pattern.compile("([A-Z]+) (/[^?\\s]*)(?:\\?(\\S*))?");
  private static final Pattern INTEGER = Pattern.compile("-?(0|[1-9]\\d*)");
  private static final Pattern STATUS = Pattern.compile("[1-5]\\d\\d");
  private static final Pattern VARIABLE = Pattern.compile("\\{([^}]+)\\}");
  private static final Pattern NUMBER = Pattern.compile("-?\\d+");
  // Two numbers apart by only whitespace, commas, semicolons or brackets, as a coordinate is
  // written.
  private static final Pattern NUMBERS = Pattern.compile("-?\\d+[\\s,;()\\[\\]{}<>]+-?\\d+");
  private static final List<String> METHODS = List.of("get", "put", "post", "delete", "patch");
  // The faces of a cell in the protocol's direction order.
  private static final List<String> FACES = List.of("down", "up", "north", "south", "west", "east");
  // The fields of the OpenAPI object, which the validator meets as the keywords of the document's
  // root.
  private static final Set<String> ROOT_FIELDS =
      Set.of(
          "openapi",
          "info",
          "jsonSchemaDialect",
          "servers",
          "paths",
          "webhooks",
          "components",
          "security",
          "tags");
  private static final Set<String> TOP_LEVEL =
      Set.of(INDEX, ".gitattributes", RegionStorageFixtures.FILE);
  private static final Set<String> FILES = Set.of(REQUEST, RESPONSE);
  private static final ObjectMapper JSON = new ObjectMapper();

  private final JsonNode document;
  private final SchemaRegistry registry;
  private final Map<String, Schema> schemas = new TreeMap<>();
  private final Set<String> unknownKeywords = new TreeSet<>();
  private final List<Finding> findings = new ArrayList<>();
  private CheckedServer server = new ServerUnavailable();
  // Whether a case refuses a unit for its reach alone: counting only the chunks a unit's cells lie
  // in passes every other case, so without one the reach limit goes unshown.
  private boolean reachRefused;

  /// An operation of the document: its method and path template, and its JSON pointer.
  private record Operation(
      String method,
      String path,
      Pattern template,
      List<String> variables,
      String pointer,
      JsonNode node) {
    String label() {
      return method.toUpperCase(Locale.ROOT) + " " + path;
    }

    String id() {
      return node.path("operationId").asString();
    }

    String bodySchema() {
      return pointer + "/requestBody" + MEDIA;
    }
  }

  /// One case as the index lists it: the row, and its request and status cells.
  private record Listed(Markdown.Row row, String request, String status) {}

  /// A request a case makes, as its index row names it: the operation, the parameters by name, and
  /// what is wrong with the query beyond its values.
  private record Request(
      Operation operation,
      Map<String, String> query,
      Map<String, String> path,
      List<String> malformed) {}

  /// The server the `info` and `registry` cases describe: each dimension's lowest y and height, by
  /// id, the registry's blocks, the version of the protection list it holds and its scratch box,
  /// which is a JSON null when it has none.
  private record Server(
      Map<String, List<Long>> heights,
      JsonNode blocks,
      long protectionVersion,
      JsonNode scratchBox) {}

  /// The result of checking the server descriptions.
  private sealed interface CheckedServer permits ServerAvailable, ServerUnavailable {}

  /// A valid server description.
  private record ServerAvailable(Server value) implements CheckedServer {}

  /// A server whose description could not be checked.
  private record ServerUnavailable() implements CheckedServer {}

  /// The files and index information for a fixture case.
  private record CaseInput(
      Markdown index, Listed entry, List<Operation> operations, Path directory, String path) {}

  /// The coverage gathered while checking cases.
  private record Coverage(Set<String> answered, Set<String> codes) {}

  /// The members a refusal must name and their description.
  private record NamedMembers(List<String> members, String what, String requirement) {}

  /// A canonical response may still fail its schema. Its status and refusal code are used to check
  /// request precedence either way, but only a schema-valid response can earn code coverage.
  private record FixtureResponse(String status, JsonNode body, boolean schemaValid, String file) {
    boolean isRefusal() {
      return Integer.parseInt(status) >= 400;
    }

    boolean isAccepted() {
      return status.equals("202");
    }

    String refusalCode() {
      return body.path("code").isString() ? body.path("code").stringValue() : "";
    }

    boolean refusesAs(String expectedStatus, String expectedCode) {
      return status.equals(expectedStatus) && refusalCode().equals(expectedCode);
    }
  }

  /// An omitted body (for an allowed omission or a bodiless operation) does not fail the
  /// canonical-byte check. A present body that fails that check cannot be validated further.
  private record RequestBody(Optional<JsonNode> value, boolean canonical) {
    private static final RequestBody OMITTED = new RequestBody(Optional.empty(), true);
    private static final RequestBody NON_CANONICAL = new RequestBody(Optional.empty(), false);
  }

  /// A block family and the trait rules to check.
  private record RuleInput(
      String id,
      JsonNode family,
      String trait,
      String given,
      String names,
      String order,
      String file) {}

  private SyncProtocolFixtures(JsonNode document) {
    this.document = document;
    var config = SchemaRegistryConfig.builder().locale(Locale.ROOT).build();
    String text = JSON.writeValueAsString(document);
    // A keyword the dialect does not know validates nothing, so each one is recorded and reported
    // instead of logged: a misspelled `minimum` would otherwise pass every fixture.
    Dialect dialect =
        Dialect.builder(Dialects.getOpenApi31())
            .unknownKeywordFactory((name, context) -> {
              unknownKeywords.add(name);
              return new NonValidationKeyword(name);
            })
            .build();
    this.registry =
        SchemaRegistry.withDialect(
            dialect, b -> b.schemas(Map.of(BASE, text)).schemaRegistryConfig(config));
  }

  /// Checks the fixtures against the contract.
  ///
  /// @param contract the contract file
  /// @param fixtures the contract's fixture directory
  static List<Finding> check(Path contract, Path fixtures) throws IOException {
    if (!Files.isRegularFile(contract)) {
      return List.of(new Finding(CONTRACT, 0, "the contract is missing"));
    }
    if (!Files.isRegularFile(fixtures.resolve(INDEX))) {
      return List.of(
          new Finding(FIXTURES, 0, "there are no fixtures: the directory has no " + INDEX));
    }
    String text = Files.readString(contract, StandardCharsets.UTF_8);
    JsonNode document;
    try {
      document = YAMLMapper.builder().build().readTree(text);
    } catch (JacksonException e) {
      return List.of(
          new Finding(
              CONTRACT,
              e.getLocation() == null ? 0 : e.getLocation().getLineNr(),
              "is not YAML: " + e.getOriginalMessage()));
    }
    var run = new SyncProtocolFixtures(document);
    Set<String> defined = run.checkDocument(text);
    if (run.findings.isEmpty()) {
      run.checkFixtures(fixtures, defined);
    }
    return List.copyOf(run.findings);
  }

  // Checks the document's version, references and requirement ids, and returns the ids it defines.
  private Set<String> checkDocument(String text) {
    if (!document.path("openapi").isString()
        || !document.path("openapi").stringValue().startsWith("3.1.")) {
      findings.add(new Finding(CONTRACT, 0, "the document must declare `openapi` 3.1"));
    }
    checkReferences(document, "");

    var defined = new TreeSet<String>();
    var cited = new ArrayList<Map.Entry<Integer, String>>();
    String[] lines = text.split("\n", -1);
    for (int i = 0; i < lines.length; i++) {
      Matcher marker = MARKER.matcher(lines[i]);
      while (marker.find()) {
        String id = marker.group(1);
        if (!ID.matcher(id).matches()) {
          findings.add(
              new Finding(
                  CONTRACT, i + 1, "`" + id + "` is not a requirement id of the form R-SYNC-n"));
        } else if (!defined.add(id)) {
          findings.add(new Finding(CONTRACT, i + 1, "`" + id + "` is defined twice"));
        }
      }
      Matcher citation = CITED.matcher(lines[i]);
      while (citation.find()) {
        cited.add(Map.entry(i + 1, citation.group(1)));
      }
    }

    for (Map.Entry<Integer, String> citation : cited) {
      if (!defined.contains(citation.getValue())) {
        findings.add(
            new Finding(
                CONTRACT,
                citation.getKey(),
                "`" + citation.getValue() + "` is cited but not defined"));
      }
    }
    if (defined.isEmpty()) {
      findings.add(new Finding(CONTRACT, 0, "the document defines no requirement ids"));
    }
    return defined;
  }

  // Every `$ref` must be a local JSON pointer to a node of the document.
  private void checkReferences(JsonNode node, String pointer) {
    if (node.isObject()) {
      for (Map.Entry<String, JsonNode> member : node.properties()) {
        String at = pointer + "/" + escape(member.getKey());
        if (member.getKey().equals("$ref") && member.getValue().isString()) {
          String ref = member.getValue().stringValue();
          if (!ref.startsWith("#/") || document.at(ref.substring(1)).isMissingNode()) {
            findings.add(
                new Finding(
                    CONTRACT,
                    0,
                    "the reference `" + ref + "` at " + at + " is not a node of the document"));
          }
        } else {
          checkReferences(member.getValue(), at);
        }
      }
    } else if (node.isArray()) {
      for (int i = 0; i < node.size(); i++) {
        checkReferences(node.get(i), pointer + "/" + i);
      }
    }
  }

  private void checkFixtures(Path fixtures, Set<String> defined) throws IOException {
    List<Operation> operations = operations();
    var index =
        new Markdown(
            FIXTURES + "/" + INDEX,
            Files.readString(fixtures.resolve(INDEX), StandardCharsets.UTF_8));
    Map<String, Listed> listed = listed(index, defined);
    List<String> cases = caseDirectories(fixtures);
    checkListedDirectories(index, listed, cases);
    if (!cases.isEmpty()) {
      server =
          server(fixtures)
              .<CheckedServer>map(ServerAvailable::new)
              .orElseGet(ServerUnavailable::new);
    }
    // Coverage depends on the status rows, validated reports and schemas visited during case
    // checks.
    var coverage = new Coverage(new TreeSet<>(), new TreeSet<>());
    checkCases(fixtures, index, listed, cases, operations, coverage);
    RegionStorageFixtures.check(fixtures, findings);
    checkCoverage(operations, coverage);
  }

  private List<String> caseDirectories(Path fixtures) throws IOException {
    var directories = new ArrayList<String>();
    for (String name : list(fixtures)) {
      if (TOP_LEVEL.contains(name)) {
        continue;
      }
      if (Files.isDirectory(fixtures.resolve(name))) {
        directories.add(name);
      } else {
        findings.add(new Finding(FIXTURES + "/" + name, 0, "is not part of the fixture layout"));
      }
    }
    return directories;
  }

  private void checkListedDirectories(
      Markdown index, Map<String, Listed> listed, List<String> cases) {
    if (cases.isEmpty()) {
      findings.add(new Finding(FIXTURES, 0, "there are no cases"));
    }
    for (Map.Entry<String, Listed> entry : listed.entrySet()) {
      if (!cases.contains(entry.getKey())) {
        findings.add(
            index.finding(
                entry.getValue().row().line(),
                "`" + entry.getKey() + "` is listed but has no directory"));
      }
    }
  }

  private void checkCases(
      Path fixtures,
      Markdown index,
      Map<String, Listed> listed,
      List<String> cases,
      List<Operation> operations,
      Coverage coverage)
      throws IOException {
    for (String name : cases) {
      String path = FIXTURES + "/" + name;
      Listed entry = listed.get(name);
      if (entry == null) {
        findings.add(new Finding(path, 0, "has no row under `## Cases` in " + INDEX));
      } else {
        checkCase(new CaseInput(index, entry, operations, fixtures.resolve(name), path), coverage);
      }
    }
  }

  private void checkCoverage(List<Operation> operations, Coverage coverage) {
    for (Operation operation : operations) {
      for (String status : operation.node().path("responses").propertyNames()) {
        if (!coverage.answered().contains(operation.label() + " " + status)) {
          findings.add(
              new Finding(FIXTURES, 0, "no case answers " + operation.label() + " with " + status));
        }
      }
    }
    for (String keyword : unknownKeywords) {
      if (!ROOT_FIELDS.contains(keyword)) {
        findings.add(
            new Finding(
                CONTRACT,
                0,
                "a schema uses `"
                    + keyword
                    + "`, which is not a JSON Schema 2020-12 or OpenAPI 3.1 keyword"));
      }
    }
    for (String schema : List.of("RefusalCode", "FailureCode")) {
      for (JsonNode code : document.at("/components/schemas/" + schema + "/enum")) {
        if (!coverage.codes().contains(schema + " " + code.asString())) {
          findings.add(
              new Finding(
                  FIXTURES,
                  0,
                  "no case answers with the " + schema + " `" + code.asString() + "`"));
        }
      }
    }
    if (!reachRefused) {
      findings.add(
          new Finding(
              FIXTURES,
              0,
              "no case answers `too_many_chunks` for a unit whose cells lie in at most "
                  + TransactionUnitReach.CHUNK_LIMIT
                  + " chunks but whose reach holds more (`R-SYNC-89`)"));
    }
  }

  // The server the `info` and `registry` cases describe, reporting either when it is not a valid
  // answer, since the checks that need the server cannot run without it.
  private Optional<Server> server(Path fixtures) throws IOException {
    Optional<JsonNode> info = described(fixtures, SERVER_INFO, "/components/schemas/Info");
    Optional<JsonNode> registry =
        described(fixtures, SERVER_REGISTRY, "/components/schemas/Registry");
    if (info.isEmpty() || registry.isEmpty()) {
      return Optional.empty();
    }
    var heights = new TreeMap<String, List<Long>>();
    for (JsonNode dimension : info.get().path("dimensions")) {
      heights.put(
          dimension.path("id").asString(),
          List.of(dimension.path("min_y").asLong(), dimension.path("height").asLong()));
    }
    return Optional.of(
        new Server(
            heights,
            registry.get().path("blocks"),
            info.get().path("protection_version").asLong(),
            info.get().path("scratch_box")));
  }

  private Optional<JsonNode> described(Path fixtures, String name, String schema)
      throws IOException {
    Path file = fixtures.resolve(name).resolve(RESPONSE);
    if (Files.isRegularFile(file)) {
      byte[] bytes = Files.readAllBytes(file);
      try {
        ReferenceJson.read(bytes);
        JsonNode node = JSON.readTree(bytes);
        if (errors(schema, node).isEmpty()) {
          return Optional.of(node);
        }
      } catch (ReferenceJson.Refused refused) {
        // The case reports its own bytes; this finding says what else it stops.
      }
    }
    findings.add(
        new Finding(
            FIXTURES + "/" + name,
            0,
            "describes the server every case is answered by, so it needs a valid " + RESPONSE));
    return Optional.empty();
  }

  // The operations of the document, in its order.
  private List<Operation> operations() {
    var operations = new ArrayList<Operation>();
    for (Map.Entry<String, JsonNode> path : document.path("paths").properties()) {
      var variables = new ArrayList<String>();
      var template = new StringBuilder();
      Matcher variable = VARIABLE.matcher(path.getKey());
      int last = 0;
      while (variable.find()) {
        template
            .append(Pattern.quote(path.getKey().substring(last, variable.start())))
            .append("([^/]+)");
        variables.add(variable.group(1));
        last = variable.end();
      }
      template.append(Pattern.quote(path.getKey().substring(last)));

      for (String method : METHODS) {
        JsonNode node = path.getValue().path(method);
        if (node.isObject()) {
          String pointer = "/paths/" + escape(path.getKey()) + "/" + method;
          operations.add(
              new Operation(
                  method,
                  path.getKey(),
                  Pattern.compile(template.toString()),
                  List.copyOf(variables),
                  pointer,
                  node));
        }
      }
    }
    return operations;
  }

  // The rows of the cases table, by case name, reporting each malformed row.
  private Map<String, Listed> listed(Markdown index, Set<String> defined) {
    var listed = new TreeMap<String, Listed>();
    List<String> columns = List.of("Case", "Request", "Status", "Requirements");
    Optional<Markdown.Table> table =
        index
            .heading(2, "Cases")
            .flatMap(h ->
                index.tables(index.section(h)).stream()
                    .filter(t -> columns.stream().allMatch(c -> t.column(c).isPresent()))
                    .findFirst());
    if (table.isEmpty()) {
      findings.add(
          index.finding(
              0, "needs a table with " + String.join(", ", columns) + " columns under `## Cases`"));
      return listed;
    }
    for (Markdown.Row row : table.get().rows()) {
      String cell = row.cell(table.get().column("Case").orElseThrow());
      Optional<String> name = Markdown.codeSpan(cell);
      if (name.isEmpty()) {
        findings.add(index.finding(row.line(), "the case must be one code span, not " + cell));
        continue;
      }
      String requirements = row.cell(table.get().column("Requirements").orElseThrow());
      if (requirements.isBlank()) {
        findings.add(index.finding(row.line(), "a case must cite at least one requirement"));
      }
      for (String part : requirements.isBlank() ? new String[0] : requirements.split(",")) {
        Optional<String> id = Markdown.codeSpan(part).filter(defined::contains);
        if (id.isEmpty()) {
          findings.add(
              index.finding(
                  row.line(),
                  part.strip() + " is not a requirement id that " + CONTRACT + " defines"));
        }
      }

      var entry =
          new Listed(
              row,
              row.cell(table.get().column("Request").orElseThrow()),
              row.cell(table.get().column("Status").orElseThrow()).strip());
      if (listed.putIfAbsent(name.get(), entry) != null) {
        findings.add(index.finding(row.line(), "`" + name.get() + "` is listed twice"));
      }
    }
    return listed;
  }

  private void checkCase(CaseInput input, Coverage coverage) throws IOException {
    Listed entry = input.entry();
    String status = entry.status();
    Optional<Request> request =
        request(input.index(), entry.row(), entry.request(), input.operations());
    boolean statusValid = STATUS.matcher(status).matches();
    if (!statusValid) {
      findings.add(
          input
              .index()
              .finding(
                  entry.row().line(),
                  "the status must be a three-digit HTTP status, not " + status));
    }

    List<String> files = caseFiles(input);
    if (request.isEmpty() || !statusValid) {
      return;
    }
    Optional<FixtureResponse> response =
        checkResponse(input, request.get().operation(), files, coverage);
    if (response.isPresent()) {
      checkRequest(input, request.get(), files, response.get());
    }
  }

  private List<String> caseFiles(CaseInput input) throws IOException {
    List<String> files = list(input.directory());
    for (String file : files) {
      if (!FILES.contains(file)) {
        findings.add(new Finding(input.path() + "/" + file, 0, "is not a file a case holds"));
      }
    }
    return files;
  }

  private Optional<FixtureResponse> checkResponse(
      CaseInput input, Operation operation, List<String> files, Coverage coverage)
      throws IOException {
    String status = input.entry().status();
    JsonNode declared = operation.node().path("responses").path(status);
    if (declared.isMissingNode()) {
      findings.add(
          input
              .index()
              .finding(
                  input.entry().row().line(),
                  operation.label() + " has no " + status + " response"));
      return Optional.empty();
    }
    // A row that names a declared status covers it even if its response file is broken.
    coverage.answered().add(operation.label() + " " + status);
    if (!files.contains(RESPONSE)) {
      findings.add(new Finding(input.path(), 0, "has no " + RESPONSE));
      return Optional.empty();
    }
    String file = input.path() + "/" + RESPONSE;
    Optional<JsonNode> answer = canonical(input.directory().resolve(RESPONSE), file);
    if (answer.isEmpty()) {
      return Optional.empty();
    }
    String pointer =
        declared.has("$ref")
            ? declared.get("$ref").stringValue().substring(1)
            : operation.pointer() + "/responses/" + status;
    var response =
        new FixtureResponse(
            status, answer.get(), validate(pointer + MEDIA, answer.get(), file), file);
    if (response.schemaValid()) {
      checkResponseReports(response, coverage);
    }
    return Optional.of(response);
  }

  private void checkResponseReports(FixtureResponse response, Coverage coverage) {
    boolean refused = response.isRefusal();
    if (refused) {
      coverage.codes().add("RefusalCode " + response.refusalCode());
    }
    JsonNode failure = response.body().path("failure");
    if (failure.isObject()) {
      String code = failure.path("code").asString();
      coverage.codes().add("FailureCode " + code);
      checkReport(failure, "/failure", response.file());
      switch (code) {
        case "neighbor_unavailable" -> checkNeighborPlaces(failure, response.file());
        case "support_removed" -> checkSupportPlaces(failure, response.file());
        default -> {}
      }
    }
    if (refused) {
      checkReport(response.body(), "", response.file());
    }
  }

  private void checkRequest(
      CaseInput input, Request request, List<String> files, FixtureResponse response)
      throws IOException {
    // Parameter errors precede body errors in the invalid_members diagnostic.
    var invalid = new ArrayList<>(parameters(request));
    Operation operation = request.operation();
    Optional<RequestBody> checked =
        checkRequestBody(input, operation, files.contains(REQUEST), response);
    if (checked.isEmpty()) {
      return;
    }
    RequestBody body = checked.get();
    if (body.value().isPresent()) {
      collectBodyErrors(operation, body.value().get(), invalid);
    }
    if (response.schemaValid()) {
      checkResponsePlaces(operation, body.value(), response);
    }
    // Authentication takes precedence over request validity, but a 401 still names real places.
    if (response.status().equals("401")) {
      return;
    }
    checkRequestRefusal(input.path(), body.canonical(), invalid, response);
    if (response.schemaValid() && invalid.isEmpty() && body.canonical()) {
      checkAnswer(request, body.value(), response);
    }
  }

  // A missing required file stops the case. An allowed omission still leaves parameter checks.
  private Optional<RequestBody> checkRequestBody(
      CaseInput input, Operation operation, boolean hasFile, FixtureResponse response)
      throws IOException {
    if (!operation.node().has("requestBody")) {
      if (hasFile) {
        findings.add(
            new Finding(input.path() + "/" + REQUEST, 0, operation.label() + " takes no body"));
      }
      return Optional.of(RequestBody.OMITTED);
    }
    if (!hasFile) {
      if (response.status().equals("413") || response.refusesAs("422", "too_many_cells")) {
        return Optional.of(RequestBody.OMITTED);
      }
      findings.add(
          new Finding(
              input.path(),
              0,
              "has no " + REQUEST + "; only a body too large to keep may be left out"));
      return Optional.empty();
    }

    byte[] bytes = Files.readAllBytes(input.directory().resolve(REQUEST));
    RequestBody body;
    try {
      ReferenceJson.read(bytes);
      body = new RequestBody(Optional.of(JSON.readTree(bytes)), true);
    } catch (ReferenceJson.Refused refused) {
      body = RequestBody.NON_CANONICAL;
    }
    checkRequestFingerprint(bytes, response);
    return Optional.of(body);
  }

  private void checkRequestFingerprint(byte[] bytes, FixtureResponse response) {
    if (response.schemaValid() && response.isAccepted() && response.body().has("request")) {
      // The fingerprint describes the submitted bytes independently of their validity.
      String fingerprint = ReferenceJson.fingerprint(bytes);
      if (!response.body().get("request").stringValue().equals(fingerprint)) {
        findings.add(
            new Finding(
                response.file(),
                0,
                "`request` must be "
                    + fingerprint
                    + ", the fingerprint of the request's body (`R-SYNC-86`)"));
      }
    }
  }

  private void collectBodyErrors(Operation operation, JsonNode body, List<String> invalid) {
    invalid.addAll(errors(operation.bodySchema(), body));
    if (invalid.isEmpty()) {
      invalid.addAll(asymmetricMasks(body));
      invalid.addAll(predictedAndKept(body));
      for (String box : invertedBoxes(body)) {
        invalid.add("the box " + box + " has a `min` above its `max`");
      }
    }
  }

  private void checkResponsePlaces(
      Operation operation, Optional<JsonNode> body, FixtureResponse response) {
    JsonNode answer = response.body();
    String file = response.file();
    if (!operation.node().has("requestBody")) {
      checkBodilessPlaces(answer, file);
    } else if (body.isPresent()) {
      checkPlaces(body.get(), answer, file);
      if (response.refusesAs("400", "invalid_members")) {
        checkMissingMembers(operation.bodySchema(), body.get(), answer, file);
        List<String> inverted = invertedBoxes(body.get());
        if (!inverted.isEmpty() && errors(operation.bodySchema(), body.get()).isEmpty()) {
          checkNamedMembers(
              new NamedMembers(inverted, "the inverted boxes", "R-SYNC-110"), answer, file);
        }
      }
    }
  }

  private void checkRequestRefusal(
      String path, boolean canonical, List<String> invalid, FixtureResponse response) {
    if (!canonical) {
      if (!response.refusesAs("400", "invalid_json")) {
        findings.add(
            new Finding(
                path,
                0,
                "the request body is not canonical JSON, so the answer is 400 `invalid_json` (`R-SYNC-6`)"));
      }
    } else if (!invalid.isEmpty()) {
      if (!response.refusesAs("400", "invalid_members")) {
        findings.add(
            new Finding(
                path,
                0,
                "the request is invalid, so the answer is 400 `invalid_members` (`R-SYNC-7`): "
                    + invalid.getFirst()));
      }
    } else if (response.status().equals("400")) {
      findings.add(
          new Finding(path, 0, "the request is canonical and valid, so it is not answered 400"));
    }
  }

  // The request a row names, reporting a request line that names no operation.
  private Optional<Request> request(
      Markdown index, Markdown.Row row, String cell, List<Operation> operations) {
    Optional<String> line = Markdown.codeSpan(cell);
    Matcher matcher = REQUEST_LINE.matcher(line.orElse(""));
    if (line.isEmpty() || !matcher.matches()) {
      findings.add(
          index.finding(
              row.line(), "the request must be one code span of a method and a path, not " + cell));
      return Optional.empty();
    }
    for (Operation operation : operations) {
      Matcher path = operation.template().matcher(matcher.group(2));
      if (operation.method().equals(matcher.group(1).toLowerCase(Locale.ROOT)) && path.matches()) {
        var values = new LinkedHashMap<String, String>();
        for (int i = 0; i < operation.variables().size(); i++) {
          values.put(operation.variables().get(i), path.group(i + 1));
        }
        // Values are taken as written: a fixture's request line holds no percent-encoding.
        var query = new LinkedHashMap<String, String>();
        var malformed = new ArrayList<String>();
        String raw = matcher.group(3) == null ? "" : matcher.group(3);
        for (String pair : raw.isEmpty() ? new String[0] : raw.split("&", -1)) {
          int equals = pair.indexOf('=');
          String name = equals < 0 ? pair : pair.substring(0, equals);
          if (equals < 0) {
            malformed.add("the parameter `" + name + "` has no value");
          } else if (query.putIfAbsent(name, pair.substring(equals + 1)) != null) {
            malformed.add("the parameter `" + name + "` is repeated");
          }
        }
        return Optional.of(new Request(operation, query, values, List.copyOf(malformed)));
      }
    }
    findings.add(
        index.finding(row.line(), "`" + line.get() + "` is not an operation of " + CONTRACT));
    return Optional.empty();
  }

  // The reasons a request's parameters do not match their schemas.
  private List<String> parameters(Request request) {
    var invalid = new ArrayList<>(request.malformed());
    JsonNode parameters = request.operation().node().path("parameters");
    var known = new TreeSet<String>();
    for (int i = 0; i < parameters.size(); i++) {
      JsonNode parameter = resolve(parameters.get(i));
      String name = parameter.path("name").asString();
      String in = parameter.path("in").asString();
      known.add(name);
      Map<String, String> values = in.equals("path") ? request.path() : request.query();
      String value = values.get(name);
      if (value == null) {
        if (parameter.path("required").asBoolean(false)) {
          invalid.add("the parameter `" + name + "` is missing");
        }
        continue;
      }
      String pointer = request.operation().pointer() + "/parameters/" + i + "/schema";
      JsonNode node;
      if (resolve(parameter.path("schema")).path("type").asString().equals("integer")) {
        if (!INTEGER.matcher(value).matches()) {
          invalid.add("the parameter `" + name + "` is not an integer");
          continue;
        }
        node = JsonNodeFactory.instance.numberNode(new BigInteger(value));
      } else {
        node = JsonNodeFactory.instance.stringNode(value);
      }
      for (String error : errors(pointer, node)) {
        invalid.add("the parameter `" + name + "`: " + error);
      }
    }
    for (String name : request.query().keySet()) {
      if (!known.contains(name)) {
        invalid.add("`" + name + "` is not a parameter of " + request.operation().label());
      }
    }
    return invalid;
  }

  // A mask that lists a transition to a block whose mask does not list one back.
  private static List<String> asymmetricMasks(JsonNode body) {
    var invalid = new ArrayList<String>();
    JsonNode masks = body.path("masks");
    for (Map.Entry<String, JsonNode> mask : masks.properties()) {
      for (JsonNode target : mask.getValue().path("transition")) {
        boolean back = false;
        for (JsonNode source : masks.path(target.asString()).path("transition")) {
          back |= source.asString().equals(mask.getKey());
        }
        if (!back) {
          invalid.add(
              "the mask of `"
                  + mask.getKey()
                  + "` lists a transition to `"
                  + target.asString()
                  + "`, whose mask lists none back");
        }
      }
    }
    return invalid;
  }

  // A property a mask names under both `properties` and `predicted`, which would have a write both
  // keep the cell's value and not.
  private static List<String> predictedAndKept(JsonNode body) {
    var invalid = new ArrayList<String>();
    for (Map.Entry<String, JsonNode> mask : body.path("masks").properties()) {
      for (JsonNode name : mask.getValue().path("predicted")) {
        for (JsonNode kept : mask.getValue().path("properties")) {
          if (kept.asString().equals(name.asString())) {
            invalid.add(
                "the mask of `"
                    + mask.getKey()
                    + "` names `"
                    + name.asString()
                    + "` under both `properties` and `predicted`");
          }
        }
      }
    }
    return invalid;
  }

  // The member of each protection whose `min` exceeds its `max` on an axis.
  private static List<String> invertedBoxes(JsonNode body) {
    var inverted = new ArrayList<String>();
    JsonNode boxes = body.path("protections");
    for (int i = 0; i < boxes.size(); i++) {
      JsonNode min = boxes.get(i).path("min");
      JsonNode max = boxes.get(i).path("max");
      for (int axis = 0; axis < min.size() && axis < max.size(); axis++) {
        if (min.get(axis).isIntegralNumber()
            && max.get(axis).isIntegralNumber()
            && min.get(axis).bigIntegerValue().compareTo(max.get(axis).bigIntegerValue()) > 0) {
          inverted.add("/protections/" + i);
          break;
        }
      }
    }
    return inverted;
  }

  // That a refusal names exactly the members it should, in their order, the listed ones first.
  private void checkNamedMembers(NamedMembers expected, JsonNode answer, String file) {
    List<String> members = expected.members();
    String what = expected.what();
    String requirement = expected.requirement();

    var named = new ArrayList<String>();
    for (JsonNode place : answer.path("places")) {
      named.add(place.has("member") ? place.get("member").asString() : place.toString());
    }
    int listed =
        Math.min(
            members.size(),
            document.at("/components/schemas/Refusal/properties/places/maxItems").asInt());
    if (!named.equals(members.subList(0, listed))
        || answer.path("unlisted").asLong() != members.size() - listed) {
      findings.add(
          new Finding(
              file,
              0,
              "the places must name "
                  + what
                  + ", "
                  + String.join(", ", members)
                  + ", and nothing else (`"
                  + requirement
                  + "`)"));
    }
  }

  // The rules of an answer to a valid protection list that its schema cannot state: the dimension
  // rule against the `info` case, the version rule against the version the list's site holds, and
  // the echo of a held list.
  private void checkProtections(String status, JsonNode body, JsonNode answer, String file) {
    if (!(server instanceof ServerAvailable available)) {
      return;
    }
    String code = answer.path("code").asString();
    var unknown = new ArrayList<String>();
    JsonNode boxes = body.path("protections");
    for (int i = 0; i < boxes.size(); i++) {
      if (!available.value().heights().containsKey(boxes.get(i).path("dimension").asString())) {
        unknown.add("/protections/" + i + "/dimension");
      }
    }
    if (code.equals("unknown_dimension") || !unknown.isEmpty()) {
      if (!code.equals("unknown_dimension")) {
        findings.add(
            new Finding(
                file,
                0,
                "a box is in a dimension the `info` case does not list, so the answer is 422 `unknown_dimension` (`R-SYNC-111`)"));
      } else {
        checkNamedMembers(
            new NamedMembers(unknown, "the members of each unknown dimension", "R-SYNC-111"),
            answer,
            file);
      }
      return;
    }
    long held =
        body.path("site").asString().equals(HELD_SITE) ? available.value().protectionVersion() : 0;
    boolean stale = body.path("version").asLong() <= held;
    if (code.equals("stale_version") != stale) {
      findings.add(
          new Finding(
              file,
              0,
              "the version is "
                  + (stale ? "not " : "")
                  + "greater than the version its site holds, which is the `info` case's `protection_version` for `"
                  + HELD_SITE
                  + "` and 0 for any other site, so the answer is "
                  + (stale ? "" : "not ")
                  + "409 `stale_version` (`R-SYNC-113`)"));
    }
    if (status.equals("200") && !answer.equals(body)) {
      findings.add(
          new Finding(
              file,
              0,
              "a held list is answered with the list and version of the request (`R-SYNC-107`)"));
    }
  }

  // Report transaction state consistency before checking the rules of the operation.
  private void checkAnswer(Request request, Optional<JsonNode> body, FixtureResponse response) {
    String operation = request.operation().id();
    JsonNode answer = response.body();
    String file = response.file();
    checkTransactionIdentity(operation, request, answer, file);
    checkAcceptance(operation, body, response);
    checkTransactionProgress(answer, file);

    String code = answer.path("code").asString();
    switch (operation) {
      case "getSnapshot" -> checkSnapshotAnswer(request, code, response);
      case "createTransaction" -> {
        if (body.isPresent()) {
          checkTransactionRules(body.get(), code, response);
        }
      }
      case "getInfo" -> {
        if (response.status().equals("200")) {
          checkInfo(answer, file);
        }
      }
      case "putProtections" -> {
        if (body.isPresent()
            && !response.status().equals("401")
            && !response.status().equals("500")) {
          checkProtections(response.status(), body.get(), answer, file);
        }
      }
      case "getRegistry" -> {
        if (response.status().equals("200")) {
          checkRegistry(answer, file);
        }
      }
      default -> {}
    }
  }

  private void checkTransactionIdentity(
      String operation, Request request, JsonNode answer, String file) {
    if (!answer.has("state") || !answer.has("key")) {
      return;
    }
    String key = answer.get("key").stringValue();
    String given = answer.get("id").stringValue();
    String id = transactionId(key);
    if (!given.equals(id)) {
      findings.add(
          new Finding(file, 0, "the id of the key `" + key + "` is " + id + " (`R-SYNC-28`)"));
    }
    boolean byId = operation.equals("getTransaction") || operation.equals("restoreTransaction");
    if (byId && !given.equals(request.path().get("id"))) {
      findings.add(new Finding(file, 0, "the id is not the one the request names"));
    }
    // The schema leaves `request` optional so that a stored result from before it still reads.
    if (!answer.has("request")) {
      findings.add(new Finding(file, 0, "a transaction state must hold `request` (`R-SYNC-86`)"));
    }
  }

  private void checkAcceptance(
      String operation, Optional<JsonNode> body, FixtureResponse response) {
    if (!response.isAccepted()) {
      return;
    }
    JsonNode answer = response.body();
    if (operation.equals("createTransaction") && body.isPresent()) {
      checkAcceptedTransaction(body.get(), answer, response.file());
    } else if (operation.equals("restoreTransaction")
        && !(answer.path("state").asString().equals("done")
            && answer.has("purpose")
            && answer.path("cleanup").path("state").asString().equals("restoring"))) {
      findings.add(
          new Finding(
              response.file(),
              0,
              "a restored transaction is a fidelity run that is `done` with cleanup `restoring` (`R-SYNC-125`)"));
    }
  }

  private void checkAcceptedTransaction(JsonNode body, JsonNode answer, String file) {
    long cells = 0;
    for (JsonNode unit : body.path("units")) {
      cells += unit.size();
    }
    if (!answer.path("key").equals(body.path("key"))) {
      findings.add(new Finding(file, 0, "the key is not the request's key"));
    }
    if (!answer.path("state").asString().equals("queued") || answer.path("written").asLong() != 0) {
      findings.add(new Finding(file, 0, "an accepted transaction is queued with nothing written"));
    }
    if (answer.path("cells").asLong() != cells) {
      findings.add(
          new Finding(
              file,
              0,
              "`cells` must be " + cells + ", the count of the request's cells (`R-SYNC-49`)"));
    }
    if (answer.has("purpose") != body.has("purpose")) {
      findings.add(
          new Finding(
              file,
              0,
              "an accepted transaction holds `purpose` exactly when the request does (`R-SYNC-121`)"));
    }
  }

  private void checkTransactionProgress(JsonNode answer, String file) {
    checkPositionOrder(
        answer.path("cleanup").path("differing"), "/cleanup/differing", "R-SYNC-124", file);
    if (answer.has("written") && answer.path("written").asLong() > answer.path("cells").asLong()) {
      findings.add(new Finding(file, 0, "`written` exceeds `cells`"));
    }
    checkPositionOrder(answer.path("skipped"), "/skipped", "R-SYNC-70", file);
  }

  private void checkPositionOrder(
      JsonNode positions, String pointer, String requirement, String file) {
    for (int i = 1; i < positions.size(); i++) {
      if (compareYzx(positions.get(i - 1), positions.get(i)) >= 0) {
        findings.add(
            new Finding(
                file,
                0,
                pointer
                    + "/"
                    + i
                    + " is not after the one before it by y, z and x (`"
                    + requirement
                    + "`)"));
      }
    }
  }

  private void checkSnapshotAnswer(Request request, String code, FixtureResponse response) {
    long chunks =
        Long.parseLong(request.query().get("count_x"))
            * Long.parseLong(request.query().get("count_z"));
    long limit = document.at("/components/schemas/Snapshot/properties/chunks/maxItems").asLong();
    // A box over the limit is answered `too_many_chunks` independently of the dimension.
    if (code.equals("too_many_chunks") != (chunks > limit)) {
      findings.add(
          new Finding(
              response.file(),
              0,
              "the box has "
                  + chunks
                  + " chunks, so it is answered `too_many_chunks` exactly when that is more than "
                  + limit
                  + " (`R-SYNC-21`, `R-SYNC-73`)"));
    }
    if (response.status().equals("200")) {
      checkSnapshot(request, response.body(), response.file());
    }
  }

  private void checkTransactionRules(JsonNode body, String code, FixtureResponse response) {
    // The reach is checked even when the server descriptions cannot be used.
    if (server instanceof ServerAvailable available) {
      checkInvalidCellAnswer(body, code, available.value(), response);
    }
    checkUnitChunks(body, code, response);
    if (server instanceof ServerAvailable available) {
      checkScratchBox(body, code, available.value().scratchBox(), response);
    }
  }

  private void checkInvalidCellAnswer(
      JsonNode body, String code, Server server, FixtureResponse response) {
    long farthest = document.at("/components/schemas/ChunkCoordinate/maximum").asLong();
    Map<String, String> invalid = invalidCells(body, server, farthest);
    String file = response.file();
    if (code.equals("invalid_cells")) {
      if (invalid.isEmpty()) {
        findings.add(
            new Finding(
                file,
                0,
                "every cell of the request is valid, so it is not answered `invalid_cells` (`R-SYNC-39`)"));
      }
      JsonNode places = response.body().path("places");
      for (int i = 0; i < places.size(); i++) {
        if (places.get(i).has("cell")
            && !invalid.containsKey(places.get(i).get("cell").toString())) {
          findings.add(
              new Finding(file, 0, "/places/" + i + " names a cell that is valid (`R-SYNC-39`)"));
        }
      }
    } else if (response.isAccepted() && !invalid.isEmpty()) {
      Map.Entry<String, String> first = invalid.entrySet().iterator().next();
      findings.add(
          new Finding(
              file,
              0,
              "the request is accepted, but its cell "
                  + first.getKey()
                  + " "
                  + first.getValue()
                  + " (`R-SYNC-39`)"));
    }
  }

  private void checkSnapshot(Request request, JsonNode answer, String file) {
    Map<String, String> query = request.query();
    if (!answer.path("dimension").asString().equals(query.get("dimension"))) {
      findings.add(new Finding(file, 0, "the dimension is not the one the request reads"));
    }
    for (String name : List.of("cx", "cz", "count_x", "count_z")) {
      if (!answer.path("box").path(name).asString().equals(query.get(name))) {
        findings.add(
            new Finding(file, 0, "`box." + name + "` is not the request's " + query.get(name)));
      }
    }

    List<String> problems =
        SnapshotChunks.problems(
            answer.path("chunks"),
            Long.parseLong(query.get("cx")),
            Long.parseLong(query.get("cz")),
            Long.parseLong(query.get("count_x")),
            Long.parseLong(query.get("count_z")),
            answer.path("height").bigIntegerValue());
    for (String problem : problems) {
      findings.add(new Finding(file, 0, problem));
    }
  }

  // A plan transaction keeps out of the scratch box and a fidelity run keeps inside it, judged
  // against the `info` case's box. A server with no box answers a fidelity run `no_scratch_box`, by
  // its member `/purpose`.
  private void checkScratchBox(JsonNode body, String code, JsonNode box, FixtureResponse response) {
    ScratchRestriction restriction =
        body.has("purpose") ? ScratchRestriction.FIDELITY : ScratchRestriction.PLAN;
    if (code.equals("no_scratch_box")) {
      checkNoScratchBox(restriction, response);
      return;
    }
    ScratchRestriction opposite = restriction.opposite();
    if (code.equals(opposite.refusal)) {
      findings.add(
          new Finding(
              response.file(), 0, "only a " + opposite.purpose + " is answered `" + code + "`"));
      return;
    }
    List<JsonNode> barred = restriction.barredCells(body, box);
    if (code.equals(restriction.refusal)) {
      checkScratchRefusal(restriction, barred, response);
    } else if (response.isAccepted() && !barred.isEmpty()) {
      findings.add(
          new Finding(
              response.file(),
              0,
              "the request is accepted, but its cell "
                  + barred.getFirst()
                  + " lies "
                  + restriction.where
                  + " the scratch box (`"
                  + restriction.requirement
                  + "`)"));
    }
  }

  private void checkNoScratchBox(ScratchRestriction restriction, FixtureResponse response) {
    if (restriction == ScratchRestriction.PLAN) {
      findings.add(
          new Finding(
              response.file(),
              0,
              "only a fidelity run is answered `no_scratch_box` (`R-SYNC-118`)"));
    }
    JsonNode places = response.body().path("places");
    if (places.size() != 1
        || !places.get(0).path("member").asString().equals("/purpose")
        || response.body().path("unlisted").asLong() != 0) {
      findings.add(
          new Finding(
              response.file(),
              0,
              "`no_scratch_box` names the member `/purpose` and nothing else (`R-SYNC-118`)"));
    }
  }

  private void checkScratchRefusal(
      ScratchRestriction restriction, List<JsonNode> barred, FixtureResponse response) {
    int listed =
        Math.min(
            barred.size(),
            document.at("/components/schemas/Refusal/properties/places/maxItems").asInt());
    var expected = JSON.createArrayNode();
    for (JsonNode at : barred.subList(0, listed)) {
      expected.addObject().set("cell", at);
    }
    if (barred.isEmpty()) {
      findings.add(
          new Finding(
              response.file(),
              0,
              "no cell lies "
                  + restriction.where
                  + " the scratch box, so the request is not answered `"
                  + restriction.refusal
                  + "` (`"
                  + restriction.requirement
                  + "`)"));
    } else if (!response.body().path("places").equals(expected)
        || response.body().path("unlisted").asLong() != barred.size() - listed) {
      findings.add(
          new Finding(
              response.file(),
              0,
              "`"
                  + restriction.refusal
                  + "` names each cell "
                  + restriction.where
                  + " the scratch box and nothing else (`"
                  + restriction.requirement
                  + "`)"));
    }
  }

  private enum ScratchRestriction {
    PLAN("plan transaction", "scratch_region", "in", "R-SYNC-133"),
    FIDELITY("fidelity run", "outside_scratch_box", "outside", "R-SYNC-119");

    private final String purpose;
    private final String refusal;
    private final String where;
    private final String requirement;

    ScratchRestriction(String purpose, String refusal, String where, String requirement) {
      this.purpose = purpose;
      this.refusal = refusal;
      this.where = where;
      this.requirement = requirement;
    }

    ScratchRestriction opposite() {
      return this == PLAN ? FIDELITY : PLAN;
    }

    // The refusal lists barred cells in request order, including across unit boundaries.
    List<JsonNode> barredCells(JsonNode body, JsonNode box) {
      var barred = new ArrayList<JsonNode>();
      String dimension = body.path("dimension").asString();
      for (JsonNode unit : body.path("units")) {
        for (JsonNode cell : unit) {
          JsonNode at = cell.path("at");
          if (inBox(box, dimension, at) == (this == PLAN)) {
            barred.add(at);
          }
        }
      }
      return barred;
    }
  }

  // Whether a cell lies in a box of `Info.scratch_box`, which is null when the server has none.
  private static boolean inBox(JsonNode box, String dimension, JsonNode at) {
    if (!box.isObject() || !box.path("dimension").asString().equals(dimension)) {
      return false;
    }
    for (int axis = 0; axis < 3; axis++) {
      long value = at.get(axis).asLong();
      if (value < box.path("min").get(axis).asLong()
          || value > box.path("max").get(axis).asLong()) {
        return false;
      }
    }
    return true;
  }

  private void checkInfo(JsonNode answer, String file) {
    JsonNode dimensions = answer.path("dimensions");
    for (int i = 1; i < dimensions.size(); i++) {
      if (ReferenceJson.compareCodePoints(
              dimensions.get(i - 1).path("id").asString(), dimensions.get(i).path("id").asString())
          >= 0) {
        findings.add(
            new Finding(
                file,
                0,
                "/dimensions/" + i + " is not after the one before it by id (`R-SYNC-16`)"));
      }
    }

    for (Map.Entry<String, JsonNode> dimension :
        answer.path("settings").path("forceloaded").properties()) {
      JsonNode chunks = dimension.getValue();
      for (int i = 1; i < chunks.size(); i++) {
        long[] before = {chunks.get(i - 1).get(1).asLong(), chunks.get(i - 1).get(0).asLong()};
        long[] after = {chunks.get(i).get(1).asLong(), chunks.get(i).get(0).asLong()};
        if (before[0] > after[0] || (before[0] == after[0] && before[1] >= after[1])) {
          findings.add(
              new Finding(
                  file,
                  0,
                  "the forceloaded chunks of `"
                      + dimension.getKey()
                      + "` are not ascending by cz and then cx"));
        }
      }
    }
  }

  private void checkRegistry(JsonNode answer, String file) {
    for (Map.Entry<String, JsonNode> block : answer.path("blocks").properties()) {
      JsonNode states = block.getValue().path("states");
      var properties = new TreeSet<>(states.path("properties").propertyNames());
      if (!properties.equals(new TreeSet<>(states.path("default").propertyNames()))) {
        findings.add(
            new Finding(
                file,
                0,
                "the default of `" + block.getKey() + "` does not name exactly its properties"));
        continue;
      }
      for (String property : properties) {
        boolean listed = false;
        for (JsonNode value : states.path("properties").path(property)) {
          listed |= value.equals(states.path("default").path(property));
        }
        if (!listed) {
          findings.add(
              new Finding(
                  file,
                  0,
                  "the default `"
                      + property
                      + "` of `"
                      + block.getKey()
                      + "` is not one of its values"));
        }
      }

      checkRules(
          new RuleInput(
              block.getKey(),
              block.getValue(),
              "support",
              "direction",
              "R-SYNC-95",
              "R-SYNC-96",
              file));
      checkRules(
          new RuleInput(
              block.getKey(),
              block.getValue(),
              "partner",
              "direction",
              "R-SYNC-135",
              "R-SYNC-136",
              file));
      checkRules(
          new RuleInput(
              block.getKey(),
              block.getValue(),
              "sturdy",
              "faces",
              "R-SYNC-222",
              "R-SYNC-223",
              file));
    }
  }

  /// Every rule must name the same properties in strictly increasing product order. Once the table
  /// is valid we can check whether each property affects the result.
  private void checkRules(RuleInput input) {
    String id = input.id();
    JsonNode family = input.family();
    String trait = input.trait();
    String given = input.given();
    String names = input.names();
    String order = input.order();
    String file = input.file();

    JsonNode rules = family.path("traits").path(trait);
    if (rules.isEmpty()) {
      return;
    }
    JsonNode values = family.path("states").path("properties");
    var named = new ArrayList<>(rules.get(0).path("when").propertyNames());
    named.sort(ReferenceJson::compareCodePoints);
    var directions = new LinkedHashMap<List<Integer>, String>();
    var properties = Set.copyOf(named);
    for (int i = 0; i < rules.size(); i++) {
      String rule = "/blocks/" + id + "/traits/" + trait + "/" + i;
      JsonNode when = rules.get(i).path("when");
      if (!Set.copyOf(when.propertyNames()).equals(properties)) {
        findings.add(
            new Finding(
                file,
                0,
                rule + " does not name the properties the first rule names (`" + names + "`)"));
        return;
      }
      var position = new ArrayList<Integer>();
      for (String property : named) {
        int index = indexOf(values.path(property), when.path(property));
        if (index < 0) {
          findings.add(
              new Finding(
                  file,
                  0,
                  rule
                      + " gives `"
                      + property
                      + "` a value that is not one of the block's (`"
                      + names
                      + "`)"));
          return;
        }
        position.add(index);
      }
      if (!directions.isEmpty() && compareInOrder(directions.lastEntry().getKey(), position) >= 0) {
        findings.add(
            new Finding(
                file,
                0,
                rule + " is not after the rule before it in product order (`" + order + "`)"));
        return;
      }
      JsonNode value = rules.get(i).path(given);
      if (given.equals("faces") && !facesInOrder(value)) {
        findings.add(
            new Finding(
                file,
                0,
                rule
                    + " lists its faces out of the order down, up, north, south, west, east (`R-SYNC-221`)"));
        return;
      }
      directions.put(List.copyOf(position), value.toString());
    }

    checkRelevantProperties(input, named, directions);
  }

  private void checkRelevantProperties(
      RuleInput input, List<String> named, Map<List<Integer>, String> directions) {
    JsonNode values = input.family().path("states").path("properties");
    for (int p = 0; p < named.size(); p++) {
      if (!changesOutcome(directions, p, values.path(named.get(p)).size())) {
        findings.add(
            new Finding(
                input.file(),
                0,
                "the "
                    + input.trait()
                    + " of `"
                    + input.id()
                    + "` names `"
                    + named.get(p)
                    + "`, which changes no state's "
                    + input.trait()
                    + " (`"
                    + input.names()
                    + "`)"));
      }
    }
  }

  /// Schema validation checks membership and uniqueness but leaves the order unspecified.
  private static boolean facesInOrder(JsonNode faces) {
    int previous = -1;
    for (var face : faces) {
      int index = FACES.indexOf(face.asString());
      if (index <= previous) return false;
      previous = index;
    }
    return true;
  }

  /// A pair with different outcomes must include at least one explicit rule. Varying one coordinate
  /// at a time also finds transitions into an unlisted state.
  private static boolean changesOutcome(
      Map<List<Integer>, String> rules, int property, int alternatives) {
    for (var rule : rules.entrySet()) {
      var other = new ArrayList<>(rule.getKey());
      for (int value = 0; value < alternatives; value++) {
        other.set(property, value);
        if (!rule.getValue().equals(rules.get(other))) return true;
      }
    }
    return false;
  }

  private static int indexOf(JsonNode values, JsonNode value) {
    for (int i = 0; i < values.size(); i++) {
      if (values.get(i).equals(value)) {
        return i;
      }
    }
    return -1;
  }

  private static int compareInOrder(List<Integer> a, List<Integer> b) {
    for (int i = 0; i < a.size(); i++) {
      int order = Integer.compare(a.get(i), b.get(i));
      if (order != 0) {
        return order;
      }
    }
    return 0;
  }

  // Each member a refusal names is in the request body, each cell is one the request writes, and
  // the cells, chunks and members come in the order the request names them. A
  // place's rank is where the request names it first: a member's node, or the first cell at a
  // position or in a chunk, in the order of the body's canonical bytes.
  private void checkPlaces(JsonNode body, JsonNode answer, String file) {
    var ranks = new RequestPlaceRanks(body);
    JsonNode places = answer.path("places");
    int previous = -1;
    for (int i = 0; i < places.size(); i++) {
      JsonNode place = places.get(i);
      if (place.has("member") && !ranks.hasMember(place.get("member").stringValue())) {
        findings.add(
            new Finding(file, 0, "/places/" + i + " names a member the request does not have"));
      }
      if (place.has("cell") && !ranks.hasCell(place.get("cell"))) {
        findings.add(
            new Finding(file, 0, "/places/" + i + " names a cell the request does not write"));
      }
      Integer rank = ranks.rankOf(place);
      if (rank != null) {
        if (rank < previous) {
          findings.add(
              new Finding(
                  file,
                  0,
                  "/places/"
                      + i
                      + " comes before a place the request names after it (`R-SYNC-11`)"));
        }
        previous = rank;
      }
    }
  }

  // A request to an operation that takes no body has no member to name (the `Place` schema makes
  // a member a pointer into the request body). Its cells and chunks are not checked: no rule says
  // which a snapshot or lookup refusal may name, or in what order.
  private void checkBodilessPlaces(JsonNode answer, String file) {
    JsonNode places = answer.path("places");
    for (int i = 0; i < places.size(); i++) {
      if (places.get(i).has("member")) {
        findings.add(
            new Finding(file, 0, "/places/" + i + " names a member the request does not have"));
      }
    }
  }

  // An `invalid_members` refusal names each object of the body that lacks a required member by
  // that object's pointer. Only a refusal that lists every place can be held to naming each one;
  // with `unlisted` above 0 the check is skipped.
  private void checkMissingMembers(String pointer, JsonNode body, JsonNode answer, String file) {
    // A missing schema is reported where the body is validated.
    if (answer.path("unlisted").asLong() > 0 || document.at(pointer).isMissingNode()) {
      return;
    }
    var named = new TreeSet<String>();
    for (JsonNode place : answer.path("places")) {
      if (place.path("member").isString()) {
        named.add(place.path("member").stringValue());
      }
    }

    var lacking = new TreeSet<String>();
    for (com.networknt.schema.Error error : schema(pointer).validate(body)) {
      if (error.getKeyword().equals("required")) {
        var at = new StringBuilder();
        for (int i = 0; i < error.getInstanceLocation().getNameCount(); i++) {
          at.append('/').append(escape(String.valueOf(error.getInstanceLocation().getElement(i))));
        }
        lacking.add(at.toString());
      }
    }

    for (String object : lacking) {
      if (!named.contains(object)) {
        findings.add(
            new Finding(
                file,
                0,
                "`"
                    + object
                    + "` lacks a member, so the refusal names it by that pointer (`R-SYNC-74`)"));
      }
    }
  }

  // A transaction request is refused `too_many_chunks` only for a unit whose reach holds more
  // chunks than the limit, the refusal names each such unit and nothing else, and an accepted
  // request has none. A unit's reach is every chunk, within the range of
  // `ChunkCoordinate`, that holds a column within 8 of one of its cells in x and in z.
  private void checkUnitChunks(JsonNode body, String code, FixtureResponse response) {
    long farthest = document.at("/components/schemas/ChunkCoordinate/maximum").asLong();
    TransactionUnitReach reach = TransactionUnitReach.classify(body.path("units"), farthest);
    if (code.equals("too_many_chunks")) {
      checkUnitChunkRefusal(reach, response);
    } else if (response.isAccepted() && !reach.overLimit().isEmpty()) {
      findings.add(
          new Finding(
              response.file(),
              0,
              "the request is accepted, but the reach of its unit "
                  + reach.overLimit().getFirst()
                  + " holds more than "
                  + TransactionUnitReach.CHUNK_LIMIT
                  + " chunks (`R-SYNC-89`)"));
    }
  }

  private void checkUnitChunkRefusal(TransactionUnitReach reach, FixtureResponse response) {
    List<String> over = reach.overLimit();
    int limit = TransactionUnitReach.CHUNK_LIMIT;
    String file = response.file();
    if (over.isEmpty()) {
      findings.add(
          new Finding(
              file,
              0,
              "no unit's reach holds more than "
                  + limit
                  + " chunks, so the request is not answered `too_many_chunks` (`R-SYNC-89`)"));
    }
    JsonNode places = response.body().path("places");
    for (int i = 0; i < places.size(); i++) {
      String member = places.get(i).path("member").asString();
      if (!over.contains(member)) {
        findings.add(
            new Finding(
                file,
                0,
                "/places/"
                    + i
                    + " is not the member of a unit whose reach holds more than "
                    + limit
                    + " chunks (`R-SYNC-89`)"));
      }
      if (reach.reachOnly().contains(member)) {
        reachRefused = true;
      }
    }
    long named = places.size() + response.body().path("unlisted").asLong();
    if (named != over.size()) {
      findings.add(
          new Finding(
              file,
              0,
              "the refusal names "
                  + named
                  + " units, but the reach of "
                  + over.size()
                  + " holds more than "
                  + limit
                  + " chunks (`R-SYNC-89`)"));
    }
  }

  // A `neighbor_unavailable` failure names chunks only, ascending by cz and then by cx, since the
  // request does not name them.
  private void checkNeighborPlaces(JsonNode failure, String file) {
    JsonNode places = failure.path("places");
    for (int i = 0; i < places.size(); i++) {
      if (!places.get(i).has("chunk")) {
        findings.add(
            new Finding(
                file,
                0,
                "/failure/places/"
                    + i
                    + " is not a chunk, which a `neighbor_unavailable` failure names (`R-SYNC-90`)"));
      } else if (i > 0 && places.get(i - 1).has("chunk")) {
        JsonNode before = places.get(i - 1).get("chunk");
        JsonNode after = places.get(i).get("chunk");
        int byZ = Long.compare(before.get(1).asLong(), after.get(1).asLong());
        if (byZ > 0 || (byZ == 0 && before.get(0).asLong() >= after.get(0).asLong())) {
          findings.add(
              new Finding(
                  file,
                  0,
                  "/failure/places/"
                      + i
                      + " is not after the chunk before it by cz and then cx (`R-SYNC-90`)"));
        }
      }
    }
  }

  // A `support_removed` failure names cells only, ascending by y, then by z and then by x, since
  // the
  // request does not name them.
  private void checkSupportPlaces(JsonNode failure, String file) {
    JsonNode places = failure.path("places");
    for (int i = 0; i < places.size(); i++) {
      if (!places.get(i).has("cell")) {
        findings.add(
            new Finding(
                file,
                0,
                "/failure/places/"
                    + i
                    + " is not a cell, which a `support_removed` failure names (`R-SYNC-181`)"));
      } else if (i > 0 && places.get(i - 1).has("cell")) {
        JsonNode before = places.get(i - 1).get("cell");
        JsonNode after = places.get(i).get("cell");
        int order = 0;
        for (int axis : new int[] {1, 2, 0}) {
          order = Long.compare(before.get(axis).asLong(), after.get(axis).asLong());
          if (order != 0) {
            break;
          }
        }
        if (order >= 0) {
          findings.add(
              new Finding(
                  file,
                  0,
                  "/failure/places/"
                      + i
                      + " is not after the cell before it by y, z and x (`R-SYNC-181`)"));
        }
      }
    }
  }

  // The cells of a transaction request that the server answers `invalid_cells` for, by position in
  // request order, each with the reason. A chunk lies in the range of `ChunkCoordinate` when its cx
  // and cz are each at most `farthest` from 0.
  private static Map<String, String> invalidCells(JsonNode body, Server server, long farthest) {
    var invalid = new LinkedHashMap<String, String>();
    var seen = new TreeSet<String>();
    List<Long> range = server.heights().getOrDefault(body.path("dimension").asString(), List.of());
    for (JsonNode unit : body.path("units")) {
      for (JsonNode cell : unit) {
        String at = cell.path("at").toString();
        long x = cell.path("at").get(0).asLong();
        long y = cell.path("at").get(1).asLong();
        long z = cell.path("at").get(2).asLong();
        if (!seen.add(at)) {
          invalid.putIfAbsent(at, "appears twice");
        } else if (!range.isEmpty() && (y < range.get(0) || y >= range.get(0) + range.get(1))) {
          invalid.put(at, "is outside the dimension's height");
        } else if (!FixtureChunk.containing(x, z).withinRange(farthest)) {
          invalid.put(at, "lies in a chunk outside the range of `ChunkCoordinate`");
        }

        for (String member : List.of("expect", "write")) {
          String problem = contentProblem(cell.path(member), server.blocks());
          if (!problem.isEmpty()) {
            invalid.putIfAbsent(at, "has a `" + member + "` that " + problem);
          }
        }
        // The transaction fixtures start without a completed plan to reverse.
        if (cell.has("running_water_of")) {
          invalid.putIfAbsent(at, "names a transaction the server has not completed (R-SYNC-313)");
        }
      }
    }
    return invalid;
  }

  // Why a content does not hold for the registry, or "" when it does.
  private static String contentProblem(JsonNode content, JsonNode blocks) {
    JsonNode family = blocks.path(content.path("block").asString());
    if (!family.isObject()) {
      return "names a block the registry does not have";
    }
    JsonNode properties = family.path("states").path("properties");
    if (!new TreeSet<>(properties.propertyNames())
        .equals(new TreeSet<>(content.path("properties").propertyNames()))) {
      return "does not name exactly its block's properties";
    }
    for (Map.Entry<String, JsonNode> property : content.path("properties").properties()) {
      boolean listed = false;
      for (JsonNode value : properties.path(property.getKey())) {
        listed |= value.equals(property.getValue());
      }
      if (!listed) {
        return "gives `" + property.getKey() + "` a value the registry does not list";
      }
    }
    if (content.has("payload") != family.path("traits").path("block_entity").asBoolean(false)) {
      return "has a payload where its block has no block entity, or none where it has one";
    }
    return "";
  }

  // The message and place count of a refusal or a failure.
  private void checkReport(JsonNode report, String at, String file) {
    JsonNode places = report.path("places");
    long limit = document.at("/components/schemas/Refusal/properties/places/maxItems").asLong();
    if (report.path("unlisted").asLong() > 0 && places.size() < limit) {
      findings.add(
          new Finding(
              file,
              0,
              at
                  + "/unlisted is "
                  + report.path("unlisted").asLong()
                  + " though fewer than "
                  + limit
                  + " places are listed (`R-SYNC-11`)"));
    }

    var coordinates = new TreeSet<String>();
    for (JsonNode place : places) {
      for (JsonNode coordinate : place.path("cell")) {
        coordinates.add(coordinate.asString());
      }
      for (JsonNode coordinate : place.path("chunk")) {
        coordinates.add(coordinate.asString());
      }
    }

    String message = report.path("message").asString();
    Matcher number = NUMBER.matcher(message);
    while (number.find()) {
      if (coordinates.contains(number.group())) {
        findings.add(
            new Finding(
                file,
                0,
                at
                    + "/message holds "
                    + number.group()
                    + ", a coordinate of a place it lists (`R-SYNC-10`)"));
      }
    }
    if (NUMBERS.matcher(message).find()) {
      findings.add(
          new Finding(
              file,
              0,
              at + "/message holds a run of numbers, as a coordinate is written (`R-SYNC-10`)"));
    }
  }

  // A file read as canonical JSON, reporting bytes a reader refuses.
  private Optional<JsonNode> canonical(Path file, String path) throws IOException {
    byte[] bytes = Files.readAllBytes(file);
    try {
      ReferenceJson.read(bytes);
    } catch (ReferenceJson.Refused refused) {
      findings.add(
          new Finding(
              path,
              0,
              "is not canonical JSON: refused at " + refused.getMessage() + " (`R-SYNC-5`)"));
      return Optional.empty();
    }
    return Optional.of(JSON.readTree(bytes));
  }

  // Validates a value against the schema at a pointer, reporting each error; true when it is valid.
  private boolean validate(String pointer, JsonNode value, String path) {
    List<String> errors = errors(pointer, value);
    for (String error : errors) {
      findings.add(new Finding(path, 0, error));
    }
    return errors.isEmpty();
  }

  private List<String> errors(String pointer, JsonNode value) {
    if (document.at(pointer).isMissingNode()) {
      return List.of(CONTRACT + " has no schema at " + pointer);
    }
    return schema(pointer).validate(value).stream().map(Object::toString).toList();
  }

  // The schema at a pointer of the document, which must hold one.
  private Schema schema(String pointer) {
    return schemas.computeIfAbsent(
        pointer,
        p -> {
          Schema loaded = registry.getSchema(SchemaLocation.of(BASE + "#" + p));
          loaded.initializeValidators();
          return loaded;
        });
  }

  // A parameter or schema with its `$ref` followed.
  private JsonNode resolve(JsonNode node) {
    JsonNode resolved = node;
    while (resolved.has("$ref")) {
      resolved = document.at(resolved.get("$ref").stringValue().substring(1));
    }
    return resolved;
  }

  // Orders two positions `[x, y, z]` by y, then z, then x.
  private static int compareYzx(JsonNode a, JsonNode b) {
    for (int axis : new int[] {1, 2, 0}) {
      int order = Long.compare(a.get(axis).asLong(), b.get(axis).asLong());
      if (order != 0) {
        return order;
      }
    }
    return 0;
  }

  // `tx-` and the SHA-256 digest of the key's UTF-8 bytes.
  private static String transactionId(String key) {
    try {
      return "tx-"
          + HexFormat.of()
              .formatHex(
                  MessageDigest.getInstance("SHA-256")
                      .digest(key.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("every Java platform has SHA-256", e);
    }
  }

  // A JSON pointer reference token (RFC 6901).
  static String escape(String token) {
    return token.replace("~", "~0").replace("/", "~1");
  }

  // The names in a directory, sorted.
  private static List<String> list(Path directory) throws IOException {
    try (Stream<Path> entries = Files.list(directory)) {
      return entries.map(p -> p.getFileName().toString()).sorted().toList();
    }
  }
}
