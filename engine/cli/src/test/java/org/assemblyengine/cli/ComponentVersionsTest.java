package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import javax.tools.ToolProvider;
import org.assemblyengine.canonical.json.Fingerprint;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Compile against the new class, then run the actual CLI with only the locked jars available.
class ComponentVersionsTest {
  private static final String MINIMUM = ",\"minimumVersions\":{\"sample.pulse\":\"2.0.0\"}";
  private static final String FLOOR = ",\"compatibleSince\":\"2.0.0\"";
  private static final String BOTH =
      "ae component add sample.chime sample.pulse --distribution <file> --replace";

  @TempDir Path work;

  @Test
  void allPairingsAndAnOfflineBatch() throws Exception {
    Path old = jar("pulse", "1.9.0", "", null, false);
    Path fresh = jar("pulse", "2.0.0", FLOOR, null, true);
    Path legacy = jar("chime", "1.0.0", "", old, false);
    Path current = jar("chime", "2.0.0", MINIMUM, fresh, false);
    Path unrelated = jar("alarm", "1.0.0", "", null, false);
    for (boolean json : List.of(false, true)) {
      Path site = site("batch" + json);
      add(site, json, 0, old, legacy);
      assertEquals(0, plan(site, json).exit());
      byte[] before = Files.readAllBytes(site.resolve("world.lock"));
      check(add(site, json, 1, current), "sample.chime", "sample.pulse", "2.0.0", "1.9.0", BOTH);
      check(add(site, json, 1, fresh), "sample.chime", "sample.pulse", "2.0.0", BOTH);
      assertArrayEquals(before, Files.readAllBytes(site.resolve("world.lock")));
      add(site, json, 0, fresh, current);
      assertEquals(0, plan(site, json).exit());
      for (boolean reverse : List.of(false, true)) {
        Path mismatch = site("open" + json + reverse);
        lock(mismatch, unrelated, reverse ? fresh : old, reverse ? legacy : current);
        Result refusal = plan(mismatch, json);
        check(
            refusal,
            "sample.chime",
            "sample.pulse",
            "2.0.0",
            reverse ? "Update sample.chime" : "Update sample.pulse",
            BOTH);
        assertFalse(refusal.output().contains("entry ran"), refusal.output());
        assertFalse(refusal.output().contains("NoClassDefFoundError"), refusal.output());
        if (!reverse) check(refusal, "1.9.0");
      }
    }
  }

  @Test
  void numericalOrderAndEvidence() throws Exception {
    Path fresh = jar("pulse", "2.0.0", "", null, true);
    Path consumer = jar("chime", "1.0.0", MINIMUM.replace("2.0.0", "1.10.0"), fresh, false);
    for (String version : List.of("1.10.0", "1.10.1", "2.0.0")) {
      add(site(version), false, 0, consumer, jar("pulse", version, "", null, true));
    }
    check(
        add(site("lower"), false, 1, consumer, jar("pulse", "1.9.0", "", null, false)),
        "1.10.0",
        "1.9.0");
    check(
        add(site("absent"), false, 1, consumer, jar("pulse", null, "", null, true)),
        "Implementation-Version",
        "no version");
    check(
        add(site("invalid"), false, 1, consumer, jar("pulse", "01.0.0", "", null, true)),
        "Implementation-Version",
        "01.0.0");
    check(
        add(site("floor"), false, 1, jar("pulse", "1.9.0", FLOOR, null, false)),
        "compatibleSince",
        "1.9.0",
        "2.0.0");
    assertTrue(add(site("missing"), true, 1, consumer).output().contains("unknown_requirement"));
  }

  private static void check(Result result, String... parts) {
    assertEquals(1, result.exit(), result.output());
    assertTrue(result.output().contains("AE8006"), result.output());
    for (String part : parts) assertTrue(result.output().contains(part), result.output());
  }

  private Path site(String name) throws IOException {
    Path site = work.resolve(name);
    PlanHashTest.oneBoxWorld(site);
    Files.writeString(
        site.resolve("world.ae"),
        "world hall { language = 1 format = 2 uses = [\"sample.chime\"] }");
    return site;
  }

  private static void lock(Path site, Path... jars) throws IOException {
    Path store = Files.createDirectory(site.resolve(".ae-world/components"));
    List<String> components = new ArrayList<>();
    for (Path jar : jars) {
      Fingerprint hash = Fingerprint.of(Files.readAllBytes(jar));
      Files.copy(jar, store.resolve(hash.digits() + ".jar"));
      components.add(
          "\"sample."
              + jar.getFileName().toString().replace(".jar", "")
              + "\":\""
              + hash.text()
              + "\"");
    }
    Files.writeString(
        site.resolve("world.lock"),
        "{\"components\":{" + String.join(",", components) + "},\"libraries\":{}}");
  }

  private static Result add(Path site, boolean json, int expected, Path... jars) throws Exception {
    var args = new ArrayList<>(List.of("component", "add"));
    if (Files.exists(site.resolve("world.lock"))) args.add("--replace");
    for (Path jar : jars) {
      args.add("--file");
      args.add(jar.toString());
    }
    Result result = run(site, json, args);
    assertEquals(expected, result.exit(), result.output());
    return result;
  }

  private static Result plan(Path site, boolean json) throws Exception {
    return run(
        site,
        json,
        List.of(
            "plan",
            "--assembly",
            "bay",
            "--snapshot",
            "bda553f67f242b910b86c6b2b82363ecbf609b26942769601719cf945125a3a7",
            "--registry",
            "0fd2c7aea8b8fe911e218e2fc73dfbda98a8421aa3bb9d315ae9e4d4804c40e0"));
  }

  /// The exit code and combined output of a fresh CLI process.
  private record Result(int exit, String output) {}

  private static Result run(Path site, boolean json, List<String> args) throws Exception {
    var command =
        new ArrayList<>(
            List.of(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp",
                System.getProperty("java.class.path"),
                Main.class.getName()));
    if (json) command.add("--json");
    command.addAll(args);
    Process process =
        new ProcessBuilder(command).directory(site.toFile()).redirectErrorStream(true).start();
    String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    return new Result(process.waitFor(), output);
  }

  private Path jar(String name, String version, String field, Path dependency, boolean extra)
      throws IOException {
    Path root = Files.createTempDirectory(work, name);
    Path classes = Files.createDirectory(root.resolve("classes"));
    String id = "sample." + name;
    String call = field.equals(MINIMUM) ? "sample.pulse.Bell.ring();" : "";
    if (name.equals("alarm")) call = "if (true) throw new Error(\"entry ran\");";
    Path entry =
        Files.writeString(
            root.resolve("Entry.java"),
            """
            package %s;
            import org.assemblyengine.extension.api.Component;
            import org.assemblyengine.extension.api.Registry;
            public final class Entry implements Component {
              public void register(Registry registry) { %s }
            }
            """
                .formatted(id, call));
    String classpath = System.getProperty("java.class.path");
    if (dependency != null) classpath += File.pathSeparator + dependency;
    var options =
        new ArrayList<>(
            List.of(
                "--release",
                "25",
                "-proc:none",
                "-classpath",
                classpath,
                "-d",
                classes.toString(),
                entry.toString()));
    if (extra) {
      options.add(
          Files.writeString(
                  root.resolve("Bell.java"),
                  "package sample.pulse; public final class Bell { public static void ring() {} }")
              .toString());
    }
    assertEquals(
        0,
        ToolProvider.getSystemJavaCompiler().run(null, null, null, options.toArray(String[]::new)));
    String requires = dependency == null ? "[]" : "[\"sample.pulse\"]";
    String exports = name.equals("pulse") ? "[\"sample.pulse\"]" : "[]";
    String descriptor =
        """
        {"id":"%s","api":"0.5.28","requires":%s,"exports":%s,"entry":"%s.Entry"%s}
        """
            .formatted(id, requires, exports, id, field);
    Manifest manifest = new Manifest();
    manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
    if (version != null)
      manifest.getMainAttributes().put(Attributes.Name.IMPLEMENTATION_VERSION, version);
    Path jar = root.resolve(name + ".jar");
    try (var zip = new JarOutputStream(Files.newOutputStream(jar), manifest);
        var files = Files.walk(classes)) {
      zip.putNextEntry(new JarEntry("component.json"));
      zip.write(descriptor.getBytes(StandardCharsets.UTF_8));
      for (Path file : files.filter(Files::isRegularFile).sorted().toList()) {
        zip.putNextEntry(new JarEntry(classes.relativize(file).toString().replace('\\', '/')));
        zip.write(Files.readAllBytes(file));
      }
    }
    return jar;
  }
}
