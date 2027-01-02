package org.assemblyengine.build.fixtures;

import com.sun.jdi.ArrayReference;
import com.sun.jdi.ByteValue;
import com.sun.jdi.IntegerValue;
import com.sun.jdi.ObjectReference;
import com.sun.jdi.ReferenceType;
import com.sun.jdi.StringReference;
import com.sun.jdi.Value;
import com.sun.jdi.VirtualMachine;
import com.sun.jdi.event.BreakpointEvent;
import com.sun.jdi.request.EventRequest;
import java.io.IOException;
import java.lang.invoke.MethodType;
import java.lang.reflect.Modifier;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/// Resolves observed paths against the target's working directory before classifying effects.
final class SessionEffects {
  private static final Map<String, List<String>> TARGETS =
      Map.of(
          "sun.nio.fs.UnixNativeDispatcher",
              List.of(
                  "open(Lsun/nio/fs/UnixPath;II)I", "openat(I[BII)I",
                  "rename(Lsun/nio/fs/UnixPath;Lsun/nio/fs/UnixPath;)V", "renameat(I[BI[B)V",
                  "unlink(Lsun/nio/fs/UnixPath;)V", "unlinkat(I[BI)V",
                  "mkdir(Lsun/nio/fs/UnixPath;I)V", "rmdir(Lsun/nio/fs/UnixPath;)V",
                  "link(Lsun/nio/fs/UnixPath;Lsun/nio/fs/UnixPath;)V",
                      "symlink([BLsun/nio/fs/UnixPath;)V"),
          "java.io.FileInputStream", List.of("open(Ljava/lang/String;)V"),
          "java.io.FileOutputStream", List.of("open(Ljava/lang/String;Z)V"),
          "java.io.RandomAccessFile", List.of("open(Ljava/lang/String;I)V"),
          "sun.nio.ch.Net",
              List.of(
                  "connect(Ljava/io/FileDescriptor;Ljava/net/InetAddress;I)I",
                  "connect(Ljava/net/ProtocolFamily;Ljava/io/FileDescriptor;Ljava/net/InetAddress;I)I",
                  "connect(Ljava/net/ProtocolFamily;Ljava/io/FileDescriptor;Ljava/net/SocketAddress;)I"),
          "org.assemblyengine.cli.EventSink", List.of("emit(Lorg/assemblyengine/cli/Event;)V"));
  private final Path directory;
  private final Path site;

  SessionEffects(Path directory) throws IOException {
    this.directory = directory.toRealPath();
    site = this.directory;
  }

  /// Whether file and network effects can be observed on this system. The observed methods belong
  /// to the JDK's Unix file system, so a session on Windows is only compared with its transcript.
  /// Any other system must pass [#requireRuntime], so that a new JDK cannot silently end the
  /// observation.
  static boolean observable() {
    return !System.getProperty("os.name").startsWith("Windows");
  }

  static void requireRuntime(List<String> command) throws IOException {
    String provider = FileSystems.getDefault().provider().getClass().getName();
    if (Runtime.version().feature() != 25
        || !(provider.equals("sun.nio.fs.MacOSXFileSystemProvider")
            || provider.equals("sun.nio.fs.LinuxFileSystemProvider"))) {
      throw new IOException(
          "unsupported effect observation runtime: " + Runtime.version() + " " + provider);
    }
    Path expected = Path.of(System.getProperty("java.home"), "bin", "java").toRealPath();
    if (command.isEmpty() || !Path.of(command.getFirst()).toRealPath().equals(expected)) {
      throw new IOException("effect target uses a different Java runtime");
    }
    for (var target : TARGETS.entrySet()) {
      if (target.getKey().startsWith("org.assemblyengine.")) {
        continue;
      }
      try {
        var methods = Class.forName(target.getKey()).getDeclaredMethods();
        var available =
            java.util.Arrays.stream(methods)
                .filter(method ->
                    !Modifier.isNative(method.getModifiers())
                        && !Modifier.isAbstract(method.getModifiers()))
                .map(method ->
                    method.getName()
                        + MethodType.methodType(method.getReturnType(), method.getParameterTypes())
                            .descriptorString())
                .toList();
        requireTargets(target.getKey(), target.getValue(), available);
      } catch (ClassNotFoundException failure) {
        throw new IOException("effect runtime class is unavailable: " + target.getKey(), failure);
      }
    }
  }

  static Set<String> targetClasses() {
    return TARGETS.keySet();
  }

  static void requireTargets(String type, List<String> expected, List<String> available)
      throws IOException {
    for (String signature : expected) {
      if (!available.contains(signature)) {
        throw new IOException("effect target is unavailable: " + type + "#" + signature);
      }
    }
    for (String signature : available) {
      int descriptor = signature.indexOf('(');
      String name = signature.substring(0, descriptor + 1);
      if (expected.stream().anyMatch(target -> target.startsWith(name))
          && !expected.contains(signature)) {
        throw new IOException("unsupported effect target: " + type + "#" + signature);
      }
    }
  }

  static void verifyEngineEvent(Path engine, Path directory, Duration timeout) throws Exception {
    eventWorld(directory);
    var command = new ArrayList<>(LspRuntimeConformance.cli(engine));
    command.addAll(List.of("--json", "info", "--servers", "absent.json", "--server", "control"));
    try (var observer = new LspOperationObserver(command, directory, timeout, null, true)) {
      if (!observer.process().waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
        throw new IOException("engine event control timed out");
      }
      List<String> effects = observer.entries();
      if (effects.stream()
          .noneMatch(
              effect -> effect.contains("engine event org.assemblyengine.cli.Event$InfoStarted"))) {
        throw new IOException("engine event control was not observed: " + effects);
      }
    }
  }

  static void verifyChildEngineEvent(Path engine, Path directory, Duration timeout)
      throws Exception {
    eventWorld(directory);
    var child = new ArrayList<>(LspRuntimeConformance.cli(engine));
    child.addAll(List.of("--json", "info", "--servers", "absent.json", "--server", "control"));
    String classes =
        Path.of(EventFront.class.getProtectionDomain().getCodeSource().getLocation().toURI())
            .toString();
    var front =
        new ArrayList<>(List.of(child.getFirst(), "-cp", classes, EventFront.class.getName()));
    front.addAll(child);
    var descendants =
        new LspOperationObserver.DescendantLaunch(
            EventFront.class.getName() + "#main", "org.assemblyengine.cli.Main", List.of(child), 4);
    try (var observer = new LspOperationObserver(front, directory, timeout, descendants, true)) {
      observer.awaitChild().release();
      if (!observer.process().waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
        throw new IOException("child engine event control timed out");
      }
      List<String> effects = observer.entries();
      if (observer.process().exitValue() != 0
          || effects.stream()
              .noneMatch(effect ->
                  effect.contains(
                      "child: engine event org.assemblyengine.cli.Event$InfoStarted"))) {
        throw new IOException("child engine event control was not observed: " + effects);
      }
    }
  }

  private static void eventWorld(Path directory) throws IOException {
    Files.createDirectories(directory);
    Files.writeString(
        directory.resolve("site.ae"),
        "site hall {\n  language = 1\n  dimension = \"minecraft:overworld\"\n"
            + "  bounds = { min = [0, 0, 0] max = [15, 15, 15] }\n}\n");
    FixtureWorld.stage(directory);
  }

  public static final class EventFront {
    public static void main(String[] args) throws Exception {
      var command = new ArrayList<>(List.of(args));
      new ProcessBuilder(command)
          .redirectOutput(ProcessBuilder.Redirect.DISCARD)
          .redirectError(ProcessBuilder.Redirect.DISCARD)
          .start()
          .waitFor();
    }
  }

  static void arm(VirtualMachine vm, ReferenceType type) throws IOException {
    List<String> names = TARGETS.get(type.name());
    if (names == null) {
      return;
    }
    var available =
        type.methods().stream()
            .filter(method -> !method.isNative() && !method.isAbstract())
            .map(method -> method.name() + method.signature())
            .toList();
    requireTargets(type.name(), names, available);
    for (String signature : names) {
      int descriptor = signature.indexOf('(');
      var methods =
          type
              .methodsByName(signature.substring(0, descriptor), signature.substring(descriptor))
              .stream()
              .filter(method -> !method.isNative() && !method.isAbstract())
              .toList();
      if (methods.size() != 1) {
        throw new IOException(
            "effect target is absent or ambiguous: " + type.name() + "#" + signature);
      }
      for (var method : methods) {
        var request = vm.eventRequestManager().createBreakpointRequest(method.location());
        request.putProperty("session-effect", Boolean.TRUE);
        request.setSuspendPolicy(EventRequest.SUSPEND_ALL);
        request.enable();
      }
    }
  }

  String observe(BreakpointEvent event, long pid) throws IOException {
    try {
      String type = event.location().declaringType().name();
      String method = event.location().method().name();
      List<Value> args = event.thread().frame(0).getArgumentValues();
      if (type.equals("org.assemblyengine.cli.EventSink")) {
        return "engine event " + args.getFirst().type().name();
      }
      if (type.equals("sun.nio.ch.Net")) {
        return "network connection " + event.location().method();
      }
      if (type.equals("java.io.FileInputStream")) {
        Path path = stringPath(args.getFirst());
        return forbiddenRead(path) ? "servers read " + path : null;
      }
      if (type.equals("java.io.FileOutputStream") || type.equals("java.io.RandomAccessFile")) {
        Path path = stringPath(args.getFirst());
        boolean write =
            type.equals("java.io.FileOutputStream") || ((IntegerValue) args.get(1)).value() != 1;
        return effect(path, true, write);
      }
      return nativeEffect(method, args, pid);
    } catch (IOException failure) {
      throw failure;
    } catch (Exception failure) {
      throw new IOException("cannot classify effect entry", failure);
    }
  }

  private String nativeEffect(String method, List<Value> args, long pid) throws IOException {
    return switch (method) {
      case "open" -> open(path(args.get(0)), ((IntegerValue) args.get(1)).value());
      case "openat" ->
          open(relativePath(args.get(0), args.get(1), pid), ((IntegerValue) args.get(2)).value());
      case "unlink", "mkdir", "rmdir" -> entryEffect(path(args.getFirst()), method);
      case "unlinkat" -> entryEffect(relativePath(args.get(0), args.get(1), pid), method);
      case "rename" ->
          either(entryEffect(path(args.get(0)), method), entryEffect(path(args.get(1)), method));
      case "renameat" ->
          either(
              entryEffect(relativePath(args.get(0), args.get(1), pid), method),
              entryEffect(relativePath(args.get(2), args.get(3), pid), method));
      case "link", "symlink" -> entryEffect(path(args.get(1)), method);
      default -> throw new IOException("unexpected effect method: " + method);
    };
  }

  private String open(Path path, int flags) throws IOException {
    int writeFlags = System.getProperty("os.name").startsWith("Mac") ? 0x603 : 0x243;
    return effect(path, (flags & 3) != 1, (flags & writeFlags) != 0);
  }

  private String effect(Path path, boolean read, boolean write) throws IOException {
    if (read && forbiddenRead(path)) {
      return "servers read " + path;
    }
    return write && forbiddenWrite(path) ? "site write " + path : null;
  }

  private String entryEffect(Path path, String operation) throws IOException {
    Path absolute = path.isAbsolute() ? path : directory.resolve(path);
    Path name = absolute.getFileName();
    Path parent = absolute.getParent();
    if (name == null
        || parent == null
        || name.toString().equals(".")
        || name.toString().equals("..")) {
      throw new IOException("cannot classify directory entry: " + path);
    }
    Path entry = resolve(parent).resolve(name);
    return forbiddenResolvedWrite(entry) ? "site write " + operation + " " + path : null;
  }

  private static String either(String first, String second) {
    return first == null ? second : first;
  }

  private static Path stringPath(Value value) throws IOException {
    if (!(value instanceof StringReference text)) {
      throw new IOException("path is not a string");
    }
    return Path.of(text.value());
  }

  private static Path path(Value value) throws IOException {
    if (!(value instanceof ObjectReference object)
        || !object.referenceType().name().equals("sun.nio.fs.UnixPath")) {
      throw new IOException("path is not a UnixPath");
    }
    var field = object.referenceType().fieldByName("path");
    if (field == null) {
      throw new IOException("UnixPath bytes are unavailable");
    }
    return Path.of(bytes(object.getValue(field)));
  }

  private static Path relativePath(Value descriptor, Value name, long pid) throws IOException {
    if (!(descriptor instanceof IntegerValue number) || pid <= 0) {
      throw new IOException("directory descriptor is unavailable");
    }
    Path link = Path.of("/proc", Long.toString(pid), "fd", Integer.toString(number.value()));
    Path directory = Files.readSymbolicLink(link);
    if (!directory.isAbsolute()) {
      throw new IOException("directory descriptor has no absolute path: " + link);
    }
    return directory.resolve(bytes(name));
  }

  static String bytes(Value value) throws IOException {
    if (!(value instanceof ArrayReference array)) {
      throw new IOException("path bytes are unavailable");
    }
    byte[] result = new byte[array.length()];
    for (int i = 0; i < result.length; i++) {
      if (!(array.getValue(i) instanceof ByteValue element)) {
        throw new IOException("path contains a non-byte element");
      }
      result[i] = element.value();
    }
    try {
      return StandardCharsets.UTF_8
          .newDecoder()
          .onMalformedInput(CodingErrorAction.REPORT)
          .onUnmappableCharacter(CodingErrorAction.REPORT)
          .decode(ByteBuffer.wrap(result))
          .toString();
    } catch (CharacterCodingException failure) {
      throw new IOException("path bytes are not UTF-8", failure);
    }
  }

  boolean forbiddenRead(Path path) throws IOException {
    Path resolved = resolve(path);
    Path servers = resolve(site.resolve("servers.json"));
    if (resolved.equals(servers)) {
      return true;
    }
    return Files.exists(resolved) && Files.exists(servers) && Files.isSameFile(resolved, servers);
  }

  boolean forbiddenWrite(Path path) throws IOException {
    return forbiddenResolvedWrite(resolve(path));
  }

  private boolean forbiddenResolvedWrite(Path resolved) throws IOException {
    String store = Files.exists(site.resolve("world.ae")) ? ".ae-world" : ".ae";
    Path jobs = site.resolve(store).resolve("jobs");
    Path scene = site.resolve(store).resolve("scene");
    Path resolvedJobs = resolve(jobs);
    Path resolvedScene = resolve(scene);
    boolean allowedJobs = resolvedJobs.startsWith(jobs) && resolved.startsWith(resolvedJobs);
    boolean allowedScene = resolvedScene.startsWith(scene) && resolved.startsWith(resolvedScene);
    return resolved.startsWith(site) && !allowedJobs && !allowedScene;
  }

  Path resolve(Path path) throws IOException {
    Path absolute = path.isAbsolute() ? path : directory.resolve(path);
    return resolveComponents(absolute, 0);
  }

  private static Path resolveComponents(Path path, int links) throws IOException {
    if (links > 40 || !path.isAbsolute()) {
      throw new IOException("cannot resolve observed path: " + path);
    }
    Path current = path.getRoot();
    for (Path component : path) {
      String name = component.toString();
      if (name.equals(".")) {
        continue;
      }
      if (name.equals("..")) {
        Path parent = current.getParent();
        current = parent == null ? current : parent;
        continue;
      }
      Path next = current.resolve(component);
      BasicFileAttributes attributes;
      try {
        attributes =
            Files.readAttributes(next, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
      } catch (NoSuchFileException _) {
        current = next;
        continue;
      }
      if (attributes.isSymbolicLink()) {
        Path destination = Files.readSymbolicLink(next);
        current =
            resolveComponents(
                destination.isAbsolute() ? destination : current.resolve(destination), links + 1);
      } else {
        current = next.toRealPath();
      }
    }
    return current;
  }
}
