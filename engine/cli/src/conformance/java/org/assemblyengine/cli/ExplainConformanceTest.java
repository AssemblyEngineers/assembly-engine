package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.Socket;
import java.net.SocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

/// Runs every case of `engine/conformance/fixtures/explain` through the `ae` command twice: in an
/// empty directory, and in a directory of files that an explain must neither read nor change. For
/// each run it holds standard output, standard error, the exit status and the findings a text run
/// prints to the case, the directory to the files it started with, and the run to no request to any
/// address. It enumerates the directory, so a new case is run without being listed, and it fails
/// when the directory holds none.
class ExplainConformanceTest {
  private static final Path CASES = Path.of(System.getProperty("assembly.fixtureRoot"), "explain");

  // A run that read one of these would print something else or end in a finding, and one that wrote
  // to the directory would change the files it holds. The two catalogs are where a site would keep
  // one and where the tool carries its own; the lock and the servers file name a component and a
  // server that do not exist, which a run that loaded or reached them could not pass over.
  private static final Map<String, byte[]> DECOYS =
      Map.of(
          "findings.json", bytes("{\"AE4170\": {\"name\": \"decoy\"}}\n"),
          "org/assemblyengine/cli/findings.json", bytes("[]\n"),
          "site.ae", bytes("site broken {\n  uses = [\"decoy.component\"]\n"),
          "ae.lock", bytes("decoy.component sha256:00\n"),
          "servers.json",
              bytes(
                  "{\"decoy\": {\"port\": 1, \"key\": \"k\", \"sandbox\": true, \"sites\": []}}\n"));

  @TestFactory
  Stream<DynamicTest> everyCase() throws IOException {
    List<Path> cases;
    try (Stream<Path> entries = Files.list(CASES)) {
      cases = entries.filter(Files::isDirectory).sorted().toList();
    }

    assertFalse(cases.isEmpty(), "the explain fixtures hold no case");
    return cases.stream()
        .flatMap(directory -> {
          String name = directory.getFileName().toString();
          return Stream.of(
              dynamicTest(name + " in an empty directory", () -> run(directory, Map.of())),
              dynamicTest(name + " among files it must not read", () -> run(directory, DECOYS)));
        });
  }

  @Test
  void theWatchSeesARequestMadeOverASocket() throws IOException {
    var watch = new Watch();
    ProxySelector before = ProxySelector.getDefault();
    ProxySelector.setDefault(watch);
    try (var socket = new Socket()) {
      var closedPort = new InetSocketAddress(InetAddress.getLoopbackAddress(), 1);
      assertThrows(IOException.class, () -> socket.connect(closedPort, 200));
    } finally {
      ProxySelector.setDefault(before);
    }

    assertFalse(watch.requests.isEmpty(), "a socket that connects goes through the proxy selector");
  }

  private void run(Path directory, Map<String, byte[]> files) throws IOException {
    Path work = Files.createTempDirectory("explain-case");
    try {
      for (Map.Entry<String, byte[]> file : files.entrySet()) {
        Path target = work.resolve(file.getKey());
        Files.createDirectories(target.getParent());
        Files.write(target, file.getValue());
      }

      List<String> arguments = CaseFiles.lines(directory.resolve("command.txt"));
      var watch = new Watch();
      CaseFiles.Run run = watched(watch, arguments, work);

      CaseFiles.assertOutputs(directory, arguments, run);
      assertTrue(watch.requests.isEmpty(), "requests sent: " + watch.requests);
      CaseFiles.assertSameFiles(files, CaseFiles.read(work));
    } finally {
      CaseFiles.delete(work);
    }
  }

  // Runs the command with a proxy selector that records the address of every connection the run
  // opens, since a connection of any kind asks the selector for a route first.
  private static CaseFiles.Run watched(Watch watch, List<String> arguments, Path work) {
    ProxySelector before = ProxySelector.getDefault();
    ProxySelector.setDefault(watch);
    try {
      return CaseFiles.run(arguments, work);
    } finally {
      ProxySelector.setDefault(before);
    }
  }

  private static byte[] bytes(String text) {
    return text.getBytes(StandardCharsets.UTF_8);
  }

  /// A proxy selector that goes direct and remembers where each connection was meant to go.
  private static final class Watch extends ProxySelector {
    private final List<URI> requests = new CopyOnWriteArrayList<>();

    @Override
    public List<Proxy> select(URI uri) {
      requests.add(uri);
      return List.of(Proxy.NO_PROXY);
    }

    @Override
    public void connectFailed(URI uri, SocketAddress address, IOException failure) {}
  }
}
