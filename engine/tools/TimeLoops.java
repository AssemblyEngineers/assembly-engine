import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;

/// Times the two edit loops on a sandbox server and prints the stage times as JSON. It is a
/// measuring tool and no part of `check`: run it from `engine/` with the same Java 25 that runs
/// `ae`, as `java -cp canonical-json/build/libs/canonical-json.jar tools/TimeLoops.java <options>`,
/// after building the jars of the modules it runs `ae` from. The jar on the class path is what the
/// tool reads the JSON it gets back with. The options are `--name value` pairs. `--site` (the
/// directory of the tool's site), `--servers` (the `servers.json`), `--assets` (the asset archive)
/// and `--machine` (a label for the report) are required. `--engine` (the `engine/` directory, by
/// default the working directory), `--cx` and `--cz` (the first chunk of the box, 0 and 0), `--y`
/// (the layer to edit, -61) and `--sandbox` (the entry of `servers.json` to use, `sandbox`) are
/// optional.
///
/// Each run saves one design edit and then runs the stages as the user would, each as its own `ae`
/// process, so the start of the JVM counts, since someone waits for it. The edit swaps the block of
/// one layer of the box to a block that the layer does not hold, which a snapshot fetched before
/// the clock starts shows, so every run finds cells to write whatever an earlier run left in the
/// world and the tool keeps no state of its own. The default `y` is the grass layer of the default
/// flat world, which rests on blocks below it: an edit of a layer over air builds a floating
/// component, which the plan reports and the loops are not meant to time. The first loop (reported
/// as `qs7`) saves the first such block, then runs `ae fetch registry`, `ae fetch snapshot`, `ae
/// plan` and `ae apply`. The second loop (`qs8`) saves the second such block, which also differs in
/// every cell from the snapshot the first loop stored, then runs `ae plan` against that snapshot
/// and `ae render`. The tool reports times beside the limit of each loop and gives no verdict: the
/// person judges them, on the machine the report names.
///
/// Which server is a sandbox is the person's to say, in their own `servers.json`, which every `ae`
/// command here reads. The tool never writes a `servers.json` or a sandbox marker, and it stops
/// when the entry it was told to use is not marked as a sandbox. It reads that entry's port and key
/// only to show how the apply divides, and `ae apply` still refuses a sandbox that shares a port
/// with any entry that is not marked as one.
///
/// The only writes to the world are `ae apply` of a plan compiled from the design. Besides the `ae`
/// commands, the tool sends two kinds of GET to the sandbox: `/v1/info` once before the apply, for
/// the tick, and the apply's transaction state while it runs.
///
/// A `site.ae` of the tool opens with a comment that holds an id of the site. It is there so that
/// two sites on one sandbox never send the same idempotency key to the mod.
///
/// `--scenario qs6` runs the scenario of `QS-6` in place of the two loops, and needs no `--assets`.
/// It fetches the one region of 100 by 100 chunks as tiles with `ae fetch snapshot --region`, then
/// plans a design that has one small element in every chunk of it, and prints the time of each
/// stage and the peak resident memory of the plan, beside the limits of the scenario, 10 minutes
/// and 8 GiB. The elements stand on the lowest layer of the dimension, which is the ground whatever
/// terrain the game generated, so the plan never blocks for want of support. The terrain of the
/// whole region, and of the chunks around it, must have been generated before the run, as for the
/// loops, and the memory is read from `/usr/bin/time`, which must be the BSD or GNU one.
public final class TimeLoops {
  private static final int SIDE_CHUNKS = 16;
  private static final int QS6_SIDE_CHUNKS = 100;
  private static final int QS6_ELEMENT_SIDE = 4;
  private static final long QS6_LIMIT_MILLIS = 600_000;
  private static final long QS6_LIMIT_BYTES = 8L << 30;
  private static final int TILE_SIDE = 32;
  private static final int MAX_CELLS = 100_000;
  private static final List<String> MODULES =
      List.of(
          "cli",
          "lsp",
          "serve",
          "workspace",
          "engine",
          "sync-protocol",
          "canonical-json",
          "authoring",
          "authoring-api",
          "extension-api",
          "logging",
          "world");
  // The blocks an edit may use, in the order they are tried: the first two that the layer does not
  // hold anywhere are the edits of the first and the second loop.
  private static final List<String> EDITS =
      List.of(
          "minecraft:glass",
          "minecraft:gold_block",
          "minecraft:iron_block",
          "minecraft:lapis_block",
          "minecraft:stone");
  private static final long SAMPLE_MILLIS = 250;
  private static final List<String> OPTIONS =
      List.of(
          "site", "servers", "assets", "machine", "engine", "cx", "cz", "y", "sandbox", "scenario");
  private static final String QS6 = "qs6";

  // The first line of the `site.ae` the tool writes, which is how a later run knows the directory
  // is its own. The rest of the line is the id of the site.
  private static final String MARK = "# timing site ";

  private final Map<String, String> options;
  private final Path site;
  private final Path servers;
  private final String sandboxPort;
  private final String sandboxKey;
  private final String modulePath;
  private final Path launcher;

  private TimeLoops(Map<String, String> options) throws IOException {
    this.options = options;
    this.site = Path.of(options.get("site")).toAbsolutePath();
    this.servers = Path.of(options.get("servers")).toAbsolutePath();
    String text = Files.readString(servers, StandardCharsets.UTF_8);
    JsonObject entry = entry(text, options.get("sandbox"));
    if (entry.members().get("sandbox") != JsonBoolean.TRUE) {
      throw new IllegalArgumentException(
          "the entry " + options.get("sandbox") + " of " + servers + " is not marked as a sandbox");
    }
    this.sandboxPort = Long.toString(integer(entry, "port"));
    this.sandboxKey = string(entry, "key");
    Path engine = Path.of(options.get("engine")).toAbsolutePath();
    this.launcher = engine.toRealPath().resolveSibling("bin").resolve("ae-java");
    var entries = new ArrayList<String>();
    for (String module : MODULES) {
      entries.add(engine.resolve(module + "/build/libs/" + module + ".jar").toString());
    }
    // The libraries cli runs on, such as picocli, which `:cli:libraryJars` copies out of the Gradle
    // cache. Sorted, so the module path, and so `engine.build`, is the same on every run.
    try (Stream<Path> libraries = Files.list(engine.resolve("cli/build/library-jars"))) {
      entries.addAll(libraries.map(Path::toString).sorted().toList());
    }
    this.modulePath = String.join(":", entries);
  }

  /// Runs the tool; the options are `--name value` pairs.
  public static void main(String[] arguments) throws Exception {
    Map<String, String> options = new LinkedHashMap<>();
    options.put("engine", Path.of(System.getProperty("user.dir")).toString());
    options.put("cx", "0");
    options.put("cz", "0");
    options.put("sandbox", "sandbox");
    options.put("scenario", "loops");
    for (int i = 0; i < arguments.length; i += 2) {
      if (!arguments[i].startsWith("--") || i + 1 == arguments.length) {
        throw new IllegalArgumentException("expected --name value pairs, found " + arguments[i]);
      }
      String name = arguments[i].substring(2);
      if (!OPTIONS.contains(name)) {
        throw new IllegalArgumentException("unknown option --" + name);
      }
      options.put(name, arguments[i + 1]);
    }
    boolean qs6 = options.get("scenario").equals(QS6);
    if (!qs6 && !options.get("scenario").equals("loops")) {
      throw new IllegalArgumentException("--scenario is loops or " + QS6);
    }
    List<String> required =
        qs6
            ? List.of("site", "servers", "machine")
            : List.of("site", "servers", "assets", "machine");
    for (String name : required) {
      if (!options.containsKey(name)) {
        throw new IllegalArgumentException("missing --" + name);
      }
    }
    // The loops edit the grass layer of the default flat world, which rests on dirt: a layer with
    // air below it is a floating component, which the plan reports. QS-6 stands on the lowest
    // layer instead, which is ground in every terrain.
    options.putIfAbsent("y", qs6 ? "-64" : "-61");
    var timer = new TimeLoops(options);
    System.out.println(qs6 ? timer.runQs6() : timer.run());
  }

  /// The entry of `servers.json` named `name`.
  private static JsonObject entry(String servers, String name) {
    // The file holds keys, so neither it nor the entry goes into a message.
    if (object(servers).members().get(name) instanceof JsonObject entry) {
      return entry;
    }
    throw new IllegalArgumentException("servers.json has no entry " + name);
  }

  /// The JSON object that the text holds, in any layout.
  private static JsonObject object(String text) {
    return switch (CanonicalJson.readValue(text.getBytes(StandardCharsets.UTF_8))) {
      case ReadResult.Accepted(JsonObject object) -> object;
      case ReadResult.Accepted(JsonValue other) ->
          throw new IllegalStateException("expected a JSON object, found a " + other.getClass());
      case ReadResult.Refused(String reason) ->
          throw new IllegalStateException("not JSON: " + reason);
    };
  }

  private static long integer(JsonObject object, String name) {
    if (object.members().get(name) instanceof JsonInteger integer) {
      return integer.value();
    }
    throw new IllegalStateException("no integer member " + name);
  }

  private static String string(JsonObject object, String name) {
    if (object.members().get(name) instanceof JsonString string) {
      return string.value();
    }
    throw new IllegalStateException("no string member " + name);
  }

  private static JsonObject object(JsonObject object, String name) {
    if (object.members().get(name) instanceof JsonObject member) {
      return member;
    }
    throw new IllegalStateException("no object member " + name);
  }

  private static JsonArray array(JsonObject object, String name) {
    if (object.members().get(name) instanceof JsonArray member) {
      return member;
    }
    throw new IllegalStateException("no array member " + name);
  }

  /// One stage: how long its `ae` process took and what it wrote to standard output.
  private record Stage(String name, long nanos, String output) {
    long millis() {
      return nanos / 1_000_000;
    }

    /// The `finished` event among the lines of the output, which `--json` writes one event to a
    /// line.
    JsonObject finished() {
      for (String line : output.split("\n")) {
        JsonObject event = object(line);
        if ("finished".equals(string(event, "event"))) {
          return event;
        }
      }
      throw new IllegalStateException("no finished event in the output of ae " + name);
    }
  }

  private record PlanInputs(String registryDigest, String snapshotDigest) {}

  private record AppliedLoop(
      PlanInputs inputs, Stage registry, Stage snapshot, Stage plan, ApplyRun apply, long nanos) {}

  private record RenderedLoop(Stage plan, Stage render, long nanos, long pngBytes) {}

  private String run() throws Exception {
    prepareSite(SIDE_CHUNKS);
    int cx = Integer.parseInt(options.get("cx"));
    int cz = Integer.parseInt(options.get("cz"));

    // Before the clock starts, read what the layer holds now and take the two edits from it, so the
    // run needs nothing from an earlier run.
    List<String> edits = chooseEdits(cx, cz);
    String firstBlock = edits.get(0);
    String secondBlock = edits.get(1);

    // Saving the design is outside the measured interval of each loop.
    save(firstBlock);
    AppliedLoop first = measureApplyLoop(cx, cz);

    // Both edits differ from the pre-apply snapshot in every cell, so the render loop can reuse it.
    save(secondBlock);
    RenderedLoop second = measureRenderLoop(first.inputs());
    return loopReport(firstBlock, secondBlock, first, second);
  }

  private AppliedLoop measureApplyLoop(int cx, int cz) throws Exception {
    long begun = System.nanoTime();
    Stage registry = fetchRegistry();
    Stage snapshot = fetchSnapshot("fetch snapshot", cx, cz);
    var inputs = new PlanInputs(digest(registry), digest(snapshot));
    Stage plan = plan(inputs);
    String planId = string(plan.finished(), "plan_id");
    ApplyRun apply = apply(planId);
    long nanos = System.nanoTime() - begun;
    return new AppliedLoop(inputs, registry, snapshot, plan, apply, nanos);
  }

  private RenderedLoop measureRenderLoop(PlanInputs inputs)
      throws IOException, InterruptedException {
    long begun = System.nanoTime();
    Stage plan = plan(inputs);
    String planId = string(plan.finished(), "plan_id");
    Stage render =
        ae(
            "render",
            "render",
            planId,
            "--assets",
            options.get("assets"),
            "--view",
            "iso",
            "--image",
            "change");
    long nanos = System.nanoTime() - begun;
    long png = Files.size(site.resolve(string(render.finished(), "path")));
    return new RenderedLoop(plan, render, nanos, png);
  }

  private Stage plan(PlanInputs inputs) throws IOException, InterruptedException {
    return ae(
        "plan",
        "plan",
        "--snapshot",
        inputs.snapshotDigest().substring(0, 16),
        "--registry",
        inputs.registryDigest().substring(0, 16));
  }

  private String loopReport(
      String firstBlock, String secondBlock, AppliedLoop first, RenderedLoop second) {
    ApplyRun apply = first.apply();
    var json = new StringBuilder("{\n");
    json.append("  \"machine\": ").append(quote(options.get("machine"))).append(",\n");
    json.append("  \"java\": ").append(quote(System.getProperty("java.version"))).append(",\n");
    json.append("  \"box_chunks\": ").append(SIDE_CHUNKS * SIDE_CHUNKS).append(",\n");
    json.append("  \"layer_y\": ").append(options.get("y")).append(",\n");
    json.append("  \"edit_qs7\": ").append(quote(firstBlock)).append(",\n");
    json.append("  \"edit_qs8\": ").append(quote(secondBlock)).append(",\n");
    json.append("  \"qs7\": {\n");
    json.append("    \"cells\": ").append(apply.cells()).append(",\n");
    json.append("    \"cells_within_limit\": ").append(apply.cells() <= MAX_CELLS).append(",\n");
    json.append("    \"limit_ms\": 30000,\n");
    json.append("    \"total_ms\": ").append(first.nanos() / 1_000_000).append(",\n");
    json.append("    \"stages_ms\": {");
    json.append("\"fetch_registry\": ").append(first.registry().millis());
    json.append(", \"fetch_snapshot\": ").append(first.snapshot().millis());
    json.append(", \"plan\": ").append(first.plan().millis());
    json.append(", \"apply\": ").append(apply.stage().millis()).append("},\n");
    json.append("    \"apply_detail\": ").append(apply.detail()).append("\n  },\n");
    json.append("  \"qs8\": {\n");
    json.append("    \"limit_ms\": 20000,\n");
    json.append("    \"total_ms\": ").append(second.nanos() / 1_000_000).append(",\n");
    json.append("    \"stages_ms\": {");
    json.append("\"plan\": ").append(second.plan().millis());
    json.append(", \"render\": ").append(second.render().millis()).append("},\n");
    json.append("    \"png_bytes\": ").append(second.pngBytes()).append("\n  }\n}");
    return json.toString();
  }

  /// The scenario of `QS-6`: the region of 100 by 100 chunks at `--cx`, `--cz` is fetched as tiles,
  /// and a design with an element in every chunk of it is planned against the manifest. The plan is
  /// what the scenario times and weighs, so its stage is run behind `time` for its peak memory; the
  /// fetches are reported beside it.
  private String runQs6() throws Exception {
    prepareSite(QS6_SIDE_CHUNKS);
    int cx = Integer.parseInt(options.get("cx"));
    int cz = Integer.parseInt(options.get("cz"));
    write("design.ae", qs6Design(cx, cz));

    Stage registry = fetchRegistry();
    Stage snapshot =
        ae(
            "fetch snapshot",
            "fetch",
            "snapshot",
            "--servers",
            servers.toString(),
            "--server",
            options.get("sandbox"),
            "--dimension",
            "minecraft:overworld",
            "--region",
            cx + "," + cz + "," + QS6_SIDE_CHUNKS + "," + QS6_SIDE_CHUNKS);
    String registryDigest = digest(registry);
    String snapshotDigest = digest(snapshot);
    Stage plan =
        ae(
            peakMemoryWrapper(),
            "plan",
            "plan",
            "--snapshot",
            snapshotDigest.substring(0, 16),
            "--registry",
            registryDigest.substring(0, 16));
    long peak = peakBytes();

    // The tiles the region crosses on the grid of 32 chunks, as many as the manifest lists.
    long tiles =
        (Math.floorDiv(cx + QS6_SIDE_CHUNKS - 1, TILE_SIDE) - Math.floorDiv(cx, TILE_SIDE) + 1)
            * (Math.floorDiv(cz + QS6_SIDE_CHUNKS - 1, TILE_SIDE)
                - Math.floorDiv(cz, TILE_SIDE)
                + 1);
    var json = new StringBuilder("{\n");
    json.append("  \"machine\": ").append(quote(options.get("machine"))).append(",\n");
    json.append("  \"java\": ").append(quote(System.getProperty("java.version"))).append(",\n");
    json.append("  \"box_chunks\": ").append(QS6_SIDE_CHUNKS * QS6_SIDE_CHUNKS).append(",\n");
    json.append("  \"tiles\": ").append(tiles).append(",\n");
    json.append("  \"layer_y\": ").append(options.get("y")).append(",\n");
    json.append("  \"qs6\": {\n");
    json.append("    \"limit_ms\": ").append(QS6_LIMIT_MILLIS).append(",\n");
    json.append("    \"limit_bytes\": ").append(QS6_LIMIT_BYTES).append(",\n");
    json.append("    \"plan_ms\": ").append(plan.millis()).append(",\n");
    json.append("    \"plan_peak_bytes\": ").append(peak).append(",\n");
    // A plan with findings is a different run from the scenario: chunks left ungenerated or
    // elements outside the bounds of an old site.ae give some, and a faster plan.
    json.append("    \"plan_findings\": ")
        .append(array(plan.finished(), "findings").elements().size())
        .append(",\n");
    json.append("    \"fetch_registry_ms\": ").append(registry.millis()).append(",\n");
    json.append("    \"fetch_snapshot_ms\": ").append(snapshot.millis()).append("\n  }\n}");
    return json.toString();
  }

  /// A design with a `cells` element of four by four cells in the middle of every chunk of the
  /// region, on the layer `--y`.
  private String qs6Design(int cx, int cz) {
    String y = options.get("y");
    var design = new StringBuilder();
    for (int i = 0; i < QS6_SIDE_CHUNKS; i++) {
      for (int j = 0; j < QS6_SIDE_CHUNKS; j++) {
        int x = (cx + i) * 16 + 6;
        int z = (cz + j) * 16 + 6;
        design.append(
            "cells chunk_%d_%d {\n  box = {\n    min = [%d, %s, %d]\n    max = [%d, %s, %d]\n  }\n  block = \"minecraft:stone\"\n}\n"
                .formatted(i, j, x, y, z, x + QS6_ELEMENT_SIDE - 1, y, z + QS6_ELEMENT_SIDE - 1));
      }
    }
    return design.toString();
  }

  /// The words that make `time` write the peak resident memory of the command behind it to the file
  /// the tool reads afterwards: `-l` of BSD `time` on macOS, `-v` of GNU `time` elsewhere.
  private List<String> peakMemoryWrapper() {
    boolean mac = System.getProperty("os.name").startsWith("Mac");
    return List.of("/usr/bin/time", mac ? "-l" : "-v", "-o", memoryReport().toString());
  }

  private Path memoryReport() {
    return site.resolve(".peak-memory.txt");
  }

  /// The peak resident memory in bytes that `time` wrote: BSD `time` prints bytes, GNU `time`
  /// kilobytes.
  private long peakBytes() throws IOException {
    for (String line : Files.readAllLines(memoryReport(), StandardCharsets.UTF_8)) {
      String bsd = line.strip();
      if (bsd.endsWith("maximum resident set size")) {
        return Long.parseLong(bsd.split("\\s+")[0]);
      }
      if (bsd.startsWith("Maximum resident set size (kbytes):")) {
        return Long.parseLong(bsd.substring(bsd.lastIndexOf(' ') + 1)) * 1024;
      }
    }
    throw new IllegalStateException("time wrote no peak memory to " + memoryReport());
  }

  /// The apply stage with what the sandbox reported while it ran.
  private record ApplyRun(
      Stage stage,
      long cells,
      long ticksBefore,
      long ticksAfter,
      long acceptedMillis,
      long firstWrittenMillis,
      long lastChangeMillis) {
    String detail() {
      long ticks = ticksAfter - ticksBefore;
      double seconds = stage.nanos() / 1e9;
      return "{\"accepted_ms\": "
          + acceptedMillis
          + ", \"first_cell_written_ms\": "
          + firstWrittenMillis
          + ", \"last_progress_ms\": "
          + lastChangeMillis
          + ", \"sandbox_ticks\": "
          + ticks
          + ", \"sandbox_ticks_per_second\": "
          + String.format(java.util.Locale.ROOT, "%.1f", ticks / seconds)
          + "}";
    }
  }

  /// Runs `ae apply` for the plan, and polls the sandbox's transaction state until it ends.
  private ApplyRun apply(String planId) throws Exception {
    String receipt = String.format(java.util.Locale.ROOT, "r-%012d", receiptCount() + 1);
    String id = "tx-" + sha256(planId + ":" + receipt);
    HttpClient client = HttpClient.newHttpClient();
    String base = "http://127.0.0.1:" + sandboxPort + "/v1/";
    long ticksBefore = tick(client, base);
    // Milliseconds since the apply began, or -1 until it happens: the sandbox first knows the
    // transaction, its first cell is written, and its count of written cells last changes.
    long[] marks = {-1, -1, -1};
    long started = System.nanoTime();
    Thread poller =
        new Thread(() -> {
          long written = -1;
          while (!Thread.currentThread().isInterrupted()) {
            try {
              HttpResponse<String> answer =
                  client.send(
                      get(base + "transactions/" + id), HttpResponse.BodyHandlers.ofString());
              long at = (System.nanoTime() - started) / 1_000_000;
              if (answer.statusCode() == 200) {
                long now = integer(object(answer.body()), "written");
                if (marks[0] < 0) {
                  marks[0] = at;
                }
                if (now > 0 && marks[1] < 0) {
                  marks[1] = at;
                }
                if (now != written) {
                  marks[2] = at;
                  written = now;
                }
              }
              Thread.sleep(SAMPLE_MILLIS);
            } catch (InterruptedException e) {
              return;
            } catch (IOException e) {
              // A sample that fails is missing from the marks; the apply itself is unaffected.
              try {
                Thread.sleep(SAMPLE_MILLIS);
              } catch (InterruptedException interrupted) {
                return;
              }
            }
          }
        });
    poller.start();
    Stage stage;
    try {
      stage =
          ae(
              "apply",
              "apply",
              planId,
              "--servers",
              servers.toString(),
              "--server",
              options.get("sandbox"));
    } finally {
      poller.interrupt();
      poller.join();
    }
    long cells = integer(stage.finished(), "cells");
    JsonObject stored =
        object(Files.readString(site.resolve("receipts/" + receipt + "/receipt.json")));
    long ticksAfter = integer(object(stored, "result"), "finished_tick");
    return new ApplyRun(stage, cells, ticksBefore, ticksAfter, marks[0], marks[1], marks[2]);
  }

  private long tick(HttpClient client, String base) throws IOException, InterruptedException {
    String info = client.send(get(base + "info"), HttpResponse.BodyHandlers.ofString()).body();
    return integer(object(info), "tick");
  }

  private HttpRequest get(String uri) {
    return HttpRequest.newBuilder(URI.create(uri))
        .header("Authorization", "Bearer " + sandboxKey)
        .timeout(Duration.ofSeconds(30))
        .GET()
        .build();
  }

  private long receiptCount() throws IOException {
    Path receipts = site.resolve("receipts");
    if (!Files.isDirectory(receipts)) {
      return 0;
    }
    try (Stream<Path> entries = Files.list(receipts)) {
      return entries.filter(p -> p.getFileName().toString().startsWith("r-")).count();
    }
  }

  /// Runs one `ae` command in the site and times it. A status other than 0 ends the run.
  private Stage ae(String name, String... arguments) throws IOException, InterruptedException {
    return ae(List.of(), name, arguments);
  }

  /// Runs one `ae` command as `ae` does, behind the words of `wrapper` when there are any.
  private Stage ae(List<String> wrapper, String name, String... arguments)
      throws IOException, InterruptedException {
    List<String> command = new ArrayList<>(wrapper);
    String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
    command.addAll(List.of(launcher.toString(), java, modulePath, "--json"));
    command.addAll(List.of(arguments));
    ProcessBuilder builder = new ProcessBuilder(command).directory(site.toFile());
    builder.redirectError(ProcessBuilder.Redirect.INHERIT);
    // Many timed runs would fill the log that holds the person's own.
    builder.environment().put("AE_LOG", "off");
    long begun = System.nanoTime();
    Process process = builder.start();
    String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    int status = process.waitFor();
    long nanos = System.nanoTime() - begun;
    if (status != 0) {
      throw new IllegalStateException(
          "ae " + name + " ended with status " + status + ":\n" + output);
    }
    return new Stage(name, nanos, output);
  }

  /// Makes the site: a directory that is empty gets a `site.ae` that opens with a comment holding
  /// an id of this site, and a directory whose `site.ae` opens with that comment is a site of an
  /// earlier run, which is left as it is. Any other directory is refused, so a site of the person's
  /// is never overwritten.
  ///
  /// The id is there for the idempotency key of `ae apply`, the plan id and the receipt id joined
  /// by a colon. Receipt ids start again at `r-000000000001` in every site, and the plan id comes
  /// from the design alone (a comment changes it), so without the id two sites on one sandbox that
  /// plan the same edit send the same key, and the mod refuses the second with `key_used`.
  private void prepareSite(int sideChunks) throws IOException {
    Files.createDirectories(site);
    Path siteFile = site.resolve("site.ae");
    if (Files.exists(siteFile)) {
      if (!Files.readString(siteFile, StandardCharsets.UTF_8).startsWith(MARK)) {
        throw new IllegalArgumentException(site + " holds a site.ae that is not this tool's");
      }
      return;
    }
    try (Stream<Path> entries = Files.list(site)) {
      if (entries.findAny().isPresent()) {
        throw new IllegalArgumentException(site + " holds files and no site.ae of this tool");
      }
    }
    int minX = Integer.parseInt(options.get("cx")) * 16;
    int minZ = Integer.parseInt(options.get("cz")) * 16;
    int side = sideChunks * 16;
    String id = sha256(System.currentTimeMillis() + "|" + site).substring(0, 16);
    write(
        "site.ae",
        (MARK
                + id
                + "\n"
                + "site timing {\n"
                + "  language = 1\n"
                + "  dimension = \"minecraft:overworld\"\n"
                + "  bounds = {\n"
                + "    min = [%d, -64, %d]\n"
                + "    max = [%d, 319, %d]\n"
                + "  }\n"
                + "}\n")
            .formatted(minX, minZ, minX + side - 1, minZ + side - 1));
  }

  private Stage fetchRegistry() throws IOException, InterruptedException {
    return ae(
        "fetch registry",
        "fetch",
        "registry",
        "--servers",
        servers.toString(),
        "--server",
        options.get("sandbox"));
  }

  private Stage fetchSnapshot(String stage, int cx, int cz)
      throws IOException, InterruptedException {
    return ae(
        stage,
        "fetch",
        "snapshot",
        "--servers",
        servers.toString(),
        "--server",
        options.get("sandbox"),
        "--dimension",
        "minecraft:overworld",
        "--cx",
        Integer.toString(cx),
        "--cz",
        Integer.toString(cz),
        "--count-x",
        Integer.toString(SIDE_CHUNKS),
        "--count-z",
        Integer.toString(SIDE_CHUNKS));
  }

  /// The two edits of a run: the first two of `EDITS` that the layer holds in no cell, read from a
  /// snapshot of the box fetched before the clock starts. A block the layer does not hold differs
  /// in every cell, so the plan has cells to write whatever the world holds and whatever an earlier
  /// run did, an interrupted one included.
  private List<String> chooseEdits(int cx, int cz) throws IOException, InterruptedException {
    Stage read = fetchSnapshot("read the layer", cx, cz);
    Path stored = site.resolve(string(read.finished(), "path"));
    JsonObject snapshot = object(Files.readString(stored, StandardCharsets.UTF_8));
    long first = (Long.parseLong(options.get("y")) - integer(snapshot, "min_y")) * 256;
    Set<String> held = new LinkedHashSet<>();
    int chunks = 0;
    for (JsonValue value : array(snapshot, "chunks").elements()) {
      // A chunk the mod could not read has no palette and holds no cells.
      if (value instanceof JsonObject chunk && chunk.members().containsKey("palette")) {
        chunks++;
        held.addAll(layerBlocks(chunk, first));
      }
    }
    if (chunks != SIDE_CHUNKS * SIDE_CHUNKS) {
      throw new IllegalStateException(
          "the snapshot holds " + chunks + " readable chunks, not " + SIDE_CHUNKS * SIDE_CHUNKS);
    }
    List<String> edits = EDITS.stream().filter(block -> !held.contains(block)).limit(2).toList();
    if (edits.size() < 2) {
      throw new IllegalStateException("the layer holds " + held + ", leaving fewer than two edits");
    }
    return edits;
  }

  /// The blocks that the runs of a readable chunk put in the layer of 256 cells that starts at the
  /// cell `first`.
  private static Set<String> layerBlocks(JsonObject chunk, long first) {
    List<String> palette = new ArrayList<>();
    for (JsonValue content : array(chunk, "palette").elements()) {
      palette.add(string((JsonObject) content, "block"));
    }

    // The runs are pairs of a palette index and a count of cells.
    List<JsonValue> runs = array(chunk, "runs").elements();
    Set<String> blocks = new LinkedHashSet<>();
    long at = 0;
    for (int i = 0; i + 1 < runs.size(); i += 2) {
      long count = ((JsonInteger) runs.get(i + 1)).value();
      if (at < first + 256 && at + count > first) {
        blocks.add(palette.get((int) ((JsonInteger) runs.get(i)).value()));
      }
      at += count;
    }
    return blocks;
  }

  private String design(String block) {
    int minX = Integer.parseInt(options.get("cx")) * 16;
    int minZ = Integer.parseInt(options.get("cz")) * 16;
    int side = SIDE_CHUNKS * 16;
    String y = options.get("y");
    return "cells slab {\n  box = {\n    min = [%d, %s, %d]\n    max = [%d, %s, %d]\n  }\n  block = \"%s\"\n}\n"
        .formatted(minX, y, minZ, minX + side - 1, y, minZ + side - 1, block);
  }

  private void save(String block) throws IOException {
    write("design.ae", design(block));
  }

  private void write(String name, String text) throws IOException {
    Files.writeString(site.resolve(name), text, StandardCharsets.UTF_8);
  }

  /// The hex digest in the name of the file the `finished` event names.
  private static String digest(Stage stage) {
    String path = string(stage.finished(), "path");
    String name = path.substring(path.lastIndexOf('/') + 1);
    return name.substring(0, name.length() - ".json".length());
  }

  private static String sha256(String text) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  private static String quote(String text) {
    return "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
  }
}
