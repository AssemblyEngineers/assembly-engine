package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// `ae lsp` and `ae serve` as real processes when a compile or the reading of requests ends in an
/// error: the process that had it ends with the status of an engine fault and one line that names
/// the error, where it would otherwise go on and say nothing. The errors come from the lowerers of
/// a test component, so that each happens at once and in the same way every time.
class MachineFailureProcessTest {
  private static final Path BASE =
      Path.of(System.getProperty("assembly.fixtureRoot"), "plan-time-limits", "base", "site");
  // Far longer than a process takes to start, compile and end.
  private static final long ENDS_WITHIN_SECONDS = 60;
  private static final String COMPONENT = "fixture.faults";
  // The kinds `recurse`, `huge`, `broken` and `wordy` each end their lowerer in an error, the last
  // with a message of 256 KiB, and `spin` never returns from it. No component may name an error of
  // the virtual machine, so each is made by doing what brings it about: an array of that length is
  // past what any heap holds. The lowerer of `refusing` throws an unchecked exception.
  private static final String SOURCE =
      """
      package fixture.faults;

      import java.util.List;
      import org.assemblyengine.extension.api.Component;
      import org.assemblyengine.extension.api.Element;
      import org.assemblyengine.extension.api.ElementKind;
      import org.assemblyengine.extension.api.Member;
      import org.assemblyengine.extension.api.Name;
      import org.assemblyengine.extension.api.Registry;
      import org.assemblyengine.extension.api.lowering.Form;
      import org.assemblyengine.extension.api.lowering.Lowerer;

      public final class Entry implements Component {
        @Override
        public void register(Registry registry) {
          List<Member> at = List.of(new Member(new Name("at"), Member.Type.BOX));
          registry.elementKind(
              new ElementKind(new Name("recurse"), at, List.of(), List.of(), new Recurse()));
          registry.elementKind(
              new ElementKind(new Name("huge"), at, List.of(), List.of(), new Huge()));
          registry.elementKind(
              new ElementKind(new Name("broken"), at, List.of(), List.of(), new Broken()));
          registry.elementKind(
              new ElementKind(new Name("spin"), at, List.of(), List.of(), new Spin()));
          registry.elementKind(
              new ElementKind(new Name("wordy"), at, List.of(), List.of(), new Wordy()));
          registry.elementKind(
              new ElementKind(new Name("refusing"), at, List.of(), List.of(), new Refusing()));
        }

        static final class Refusing implements Lowerer {
          @Override
          public List<Form> lower(Element element) {
            throw new IllegalStateException("a broken invariant");
          }
        }

        static final class Recurse implements Lowerer {
          @Override
          public List<Form> lower(Element element) {
            deeper(0);
            return List.of();
          }

          private static int deeper(int depth) {
            return deeper(depth + 1) + 1;
          }
        }

        static final class Huge implements Lowerer {
          @Override
          public List<Form> lower(Element element) {
            long[] cells = new long[2147483647];
            cells[0] = 1;
            return List.of();
          }
        }

        static final class Broken implements Lowerer {
          @Override
          public List<Form> lower(Element element) {
            throw new AssertionError("a broken invariant");
          }
        }

        static final class Spin implements Lowerer {
          @Override
          public List<Form> lower(Element element) {
            while (true) {}
          }
        }

        static final class Wordy implements Lowerer {
          @Override
          public List<Form> lower(Element element) {
            String text = "x";
            for (int doubled = 0; doubled < 18; doubled++) {
              text = text + text;
            }
            throw new AssertionError(text);
          }
        }
      }
      """;

  private static byte[] jar;

  @TempDir Path site;

  private final List<Process> started = new ArrayList<>();

  @BeforeAll
  static void buildTheComponent(@TempDir Path classes) throws IOException {
    jar = jar(classes);
  }

  @AfterEach
  void endWhatIsLeft() {
    for (Process process : started) {
      process.descendants().forEach(ProcessHandle::destroyForcibly);
      process.destroyForcibly();
    }
  }

  @Test
  void aStackOverflowInACompileEndsTheLanguageServer() throws Exception {
    Server server = server("recurse", "lsp");

    server.initialize();

    server.endsWithAnEngineFault("StackOverflowError");
  }

  @Test
  void anOutOfMemoryErrorInACompileEndsTheLanguageServerWhileARequestWaits() throws Exception {
    Server server = server("huge", "lsp");

    server.initialize();
    server.send("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"ae/status\"}");

    server.endsWithAnEngineFault("OutOfMemoryError");
  }

  @Test
  void anyOtherErrorInACompileEndsTheLanguageServer() throws Exception {
    Server server = server("broken", "lsp");

    server.initialize();

    server.endsWithAnEngineFault("AssertionError: a broken invariant");
  }

  @Test
  void anErrorWhileReadingEndsTheLanguageServerWithoutWaitingForACompile() throws Exception {
    Server server = server("spin", "lsp", "-Xmx64m");

    server.initialize();
    // The compile starts after its debounce and then never returns.
    Thread.sleep(3000);
    server.sendMoreThanTheHeapHolds();

    server.endsWithAnEngineFault("OutOfMemoryError");
  }

  @Test
  void aStackOverflowInACompileEndsTheCompileProcessAndAnswersItsRequests() throws Exception {
    aFailedCompileProcessAnswers("recurse", "StackOverflowError");
  }

  @Test
  void anOutOfMemoryErrorInACompileEndsTheCompileProcessAndAnswersItsRequests() throws Exception {
    aFailedCompileProcessAnswers("huge", "OutOfMemoryError");
  }

  @Test
  void anyOtherErrorInACompileEndsTheCompileProcessAndAnswersItsRequests() throws Exception {
    aFailedCompileProcessAnswers("broken", "AssertionError: a broken invariant");
  }

  @Test
  void anErrorWhileReadingEndsServe() throws Exception {
    Server server = server("spin", "serve", "-Xmx64m");

    server.initialize();
    Thread.sleep(3000);
    server.sendMoreThanTheHeapHolds();

    server.endsWithAnEngineFault("OutOfMemoryError");
  }

  /// Sends a request that waits for the compile and reads its answer: the compile process reports
  /// its error and ends, and `ae serve` answers as for any compile process that ended, and goes on.
  private void aFailedCompileProcessAnswers(String kind, String error) throws Exception {
    Server server = server(kind, "serve");

    server.initialize();
    server.send("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"ae/status\"}");
    String answer = server.answer(2);
    server.send("{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"shutdown\"}");
    server.answer(3);
    server.send("{\"jsonrpc\":\"2.0\",\"method\":\"exit\"}");

    assertTrue(answer.contains("\"code\":-32803"), answer);
    assertTrue(answer.contains("\"reason\":\"exited\""), answer);
    assertTrue(server.ended(), "ae serve is still running after exit");
    assertEquals(0, server.process.exitValue());
    // A request that arrives after the first compile process has ended starts another, which fails
    // in the same way, so each of the two lines may be there more than once.
    List<String> lines = Files.readAllLines(server.errors);
    Predicate<String> named = line -> line.startsWith("engine fault " + error);
    Predicate<String> ended = line -> line.matches(".*compile process \\d+ ended with status 3");
    assertTrue(lines.stream().anyMatch(named), lines.toString());
    assertTrue(lines.stream().anyMatch(ended), lines.toString());
    assertTrue(lines.stream().allMatch(named.or(ended)), lines.toString());
  }

  @Test
  void aLongMessageOnAStandardErrorNobodyReadsIsCutAndTheServerEnds() throws Exception {
    Server server = server(ProcessBuilder.Redirect.PIPE, "wordy", "lsp");

    server.initialize();

    assertTrue(server.ended(), "the server is still running");
    assertEquals(3, server.process.exitValue());
    // The pipe still holds what the server wrote into it.
    String written =
        new String(server.process.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
    assertTrue(written.startsWith("engine fault AssertionError: xxxx"), written);
    assertEquals(1001, written.length());
  }

  @Test
  void aStandardErrorThatTakesNothingDoesNotHoldUpTheHalt() throws Exception {
    Process process = failingChild("full-error", ProcessBuilder.Redirect.PIPE);

    assertTrue(
        process.waitFor(ENDS_WITHIN_SECONDS, TimeUnit.SECONDS), "the process is still running");
    assertEquals(3, process.exitValue());
  }

  @Test
  void theChildOfOneSolveRunsItsShutdownHooksWhenItFails() throws Exception {
    Process process = failingChild("standalone", ProcessBuilder.Redirect.DISCARD);

    assertTrue(
        process.waitFor(ENDS_WITHIN_SECONDS, TimeUnit.SECONDS), "the process is still running");
    assertEquals(3, process.exitValue());
    assertTrue(Files.exists(site.resolve(FailingChild.HOOK_RAN)), "the shutdown hook did not run");
  }

  /// Starts [FailingChild] in the test's directory, with its standard input left open.
  private Process failingChild(String state, ProcessBuilder.Redirect error) throws IOException {
    Process process =
        new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp",
                System.getProperty("java.class.path"),
                FailingChild.class.getName(),
                state)
            .directory(site.toFile())
            .redirectError(error)
            .start();
    started.add(process);
    return process;
  }

  /// Starts `ae lsp` or `ae serve` on a site with one element of the kind, with its standard error
  /// to a file.
  private Server server(String kind, String command, String... javaOptions) throws IOException {
    return server(
        ProcessBuilder.Redirect.to(site.resolve("err").toFile()), kind, command, javaOptions);
  }

  private Server server(
      ProcessBuilder.Redirect error, String kind, String command, String... javaOptions)
      throws IOException {
    Path design = Files.createDirectory(site.resolve("site")).toRealPath();
    writeSite(design, kind, jar);
    var line = new ArrayList<String>();
    line.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
    line.addAll(List.of(javaOptions));
    line.addAll(List.of("-cp", System.getProperty("java.class.path"), Main.class.getName()));
    line.addAll(List.of(command, "--snapshot", "bda5", "--registry", "505d"));
    Path errors = Files.writeString(site.resolve("err"), "");
    Process process =
        new ProcessBuilder(line).directory(design.toFile()).redirectError(error).start();
    started.add(process);
    return new Server(process, new BufferedInputStream(process.getInputStream()), design, errors);
  }

  /// The stored files of the time limit fixtures, this component under its digest, and a design
  /// with one element of the kind.
  static void writeSite(Path design, String kind, byte[] jar) throws IOException {
    PlanHashTest.emptyWorld(design);
    for (String store : List.of("snapshots", "registry")) {
      Path target = Files.createDirectories(design.resolve(".ae-world").resolve(store));
      try (var files = Files.list(BASE.resolve(".ae").resolve(store))) {
        for (Path file : files.toList()) Files.copy(file, target.resolve(file.getFileName()));
      }
    }
    String digest = sha256(jar);
    Files.write(
        Files.createDirectories(design.resolve(".ae-world/components")).resolve(digest + ".jar"),
        jar);
    Files.writeString(
        design.resolve("world.lock"),
        "{\"components\":{\"" + COMPONENT + "\":\"sha256:" + digest + "\"},\"libraries\":{}}");
    Files.writeString(
        design.resolve("world.ae"),
        "world hall { language = 1 format = 2 uses = [\"" + COMPONENT + "\"] }");
    Files.writeString(
        design.resolve("bay/fault.ae"),
        kind + " only {\n  at = {\n    min = [2, 0, 2]\n    max = [3, 0, 2]\n  }\n}\n");
  }

  /// One running server, its output and the file its standard error goes to.
  private record Server(Process process, InputStream output, Path design, Path errors) {
    void initialize() throws IOException {
      send(
          "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"rootUri\":\""
              + design.toUri()
              + "\",\"initializationOptions\":{\"ae\":{\"worldFormat\":2,\"world\":\"hall\",\"assembly\":\"bay\"}}}}");
      String reply = answer(1);
      assertTrue(reply.contains("\"result\""), reply);
      send("{\"jsonrpc\":\"2.0\",\"method\":\"initialized\",\"params\":{}}");
    }

    void send(String body) throws IOException {
      byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
      OutputStream input = process.getOutputStream();
      input.write(header(bytes.length));
      input.write(bytes);
      input.flush();
    }

    /// Sends the start of a message of 200 million bytes, as far as the server takes it. The
    /// writing goes on aside, for a server that stops reading and stays would hold it for good.
    void sendMoreThanTheHeapHolds() {
      CompletableFuture<Void> _ =
          CompletableFuture.runAsync(() -> {
            var part = new byte[1 << 20];
            try {
              OutputStream input = process.getOutputStream();
              input.write(header(200_000_000));
              for (int sent = 0; sent < 100; sent++) {
                input.write(part);
              }
              input.flush();
            } catch (IOException _) {
              // The process ended while the message was on its way.
            }
          });
    }

    private static byte[] header(int length) {
      return ("Content-Length: " + length + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII);
    }

    /// Reads until the response with the id, and returns its body.
    String answer(int id) throws IOException {
      CompletableFuture<String> answer =
          CompletableFuture.supplyAsync(() -> {
            try {
              String body = next();
              while (body != null && !body.contains("\"id\":" + id + ",")) {
                body = next();
              }
              return body;
            } catch (IOException failure) {
              throw new IllegalStateException(failure);
            }
          });
      String body = answer.completeOnTimeout(null, ENDS_WITHIN_SECONDS, TimeUnit.SECONDS).join();
      assertTrue(body != null, "no response " + id + ": " + Files.readString(errors));
      return body;
    }

    /// The next message's body, or null at the end of the stream.
    private String next() throws IOException {
      var header = new ByteArrayOutputStream();
      while (!header.toString(StandardCharsets.US_ASCII).endsWith("\r\n\r\n")) {
        int next = output.read();
        if (next < 0) return null;
        header.write(next);
      }
      String text = header.toString(StandardCharsets.US_ASCII);
      int length = Integer.parseInt(text.substring(16, text.length() - 4));
      return new String(output.readNBytes(length), StandardCharsets.UTF_8);
    }

    boolean ended() throws InterruptedException {
      return process.waitFor(ENDS_WITHIN_SECONDS, TimeUnit.SECONDS);
    }

    /// The process ends by itself, its stream closes, and one line names the error.
    void endsWithAnEngineFault(String error) throws Exception {
      // Read aside, so that a server that stays open fails the wait below instead of hanging here.
      CompletableFuture<Void> closed =
          CompletableFuture.runAsync(() -> {
            try {
              output.transferTo(OutputStream.nullOutputStream());
            } catch (IOException failure) {
              throw new IllegalStateException(failure);
            }
          });

      assertTrue(ended(), "the server is still running");
      closed.get(10, TimeUnit.SECONDS);
      assertEquals(3, process.exitValue(), Files.readString(errors));
      List<String> lines = Files.readAllLines(errors);
      assertEquals(1, lines.size(), lines.toString());
      assertTrue(lines.getFirst().startsWith("engine fault " + error), lines.toString());
    }
  }

  /// The component's jar: its descriptor and the classes of its source.
  static byte[] jar(Path classes) throws IOException {
    JavaFileObject unit =
        new SimpleJavaFileObject(
            URI.create("string:///fixture/faults/Entry.java"), JavaFileObject.Kind.SOURCE) {
          @Override
          public CharSequence getCharContent(boolean ignoreEncodingErrors) {
            return SOURCE;
          }
        };
    var options =
        List.of(
            "--release",
            "25",
            "-proc:none",
            "-classpath",
            System.getProperty("java.class.path"),
            "-d",
            classes.toString());
    assertTrue(
        ToolProvider.getSystemJavaCompiler()
            .getTask(null, null, null, options, null, List.of(unit))
            .call(),
        "the test component does not compile");

    var out = new ByteArrayOutputStream();
    try (var zip = new ZipOutputStream(out);
        Stream<Path> files = Files.walk(classes)) {
      zip.putNextEntry(new ZipEntry("component.json"));
      zip.write(
          ("{\"id\":\""
                  + COMPONENT
                  + "\",\"api\":\"0.5.17\",\"requires\":[],\"exports\":[],"
                  + "\"entry\":\"fixture.faults.Entry\"}")
              .getBytes(StandardCharsets.UTF_8));
      for (Path file : files.filter(Files::isRegularFile).sorted().toList()) {
        zip.putNextEntry(new ZipEntry(classes.relativize(file).toString().replace('\\', '/')));
        zip.write(Files.readAllBytes(file));
      }
    }
    return out.toByteArray();
  }

  private static String sha256(byte[] bytes) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    } catch (NoSuchAlgorithmException missing) {
      throw new IllegalStateException(missing);
    }
  }
}
