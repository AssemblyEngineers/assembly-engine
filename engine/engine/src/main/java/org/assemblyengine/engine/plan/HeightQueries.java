package org.assemblyengine.engine.plan;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.command.KitHeights;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.kit.Kit;
import org.assemblyengine.engine.kit.KitJson;
import org.assemblyengine.engine.kit.KitReader;
import org.assemblyengine.engine.language.SiteDirectory;
import org.assemblyengine.engine.language.syntax.Numbers;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.plan.StoredInputs.RegistryInput;
import org.assemblyengine.engine.plan.lower.KitView;
import org.assemblyengine.engine.registry.ComponentRegistry;
import org.assemblyengine.engine.registry.Families;
import org.assemblyengine.engine.registry.LockedLibraries;
import org.assemblyengine.engine.store.SnapshotStore;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.kit.Surface;
import org.assemblyengine.extension.api.space.BlockState;
import org.jspecify.annotations.Nullable;

/// Both interfaces use the kit reader and the same surface lookup as an element.
public final class HeightQueries {
  private static final Pattern NUMBER =
      Pattern.compile("-?(?:0|[1-9][0-9]*)(?:\\.[0-9]+|/(?:0|[1-9][0-9]*))?");
  private static final Pattern NAME = Pattern.compile("[a-z][a-z0-9_]*");

  private HeightQueries() {}

  /// Captures the selected dump and the kit, with open text taking precedence as in a compile.
  public static Outcome<KitHeights> read(
      Path site, @Nullable WorldView layout, KitHeights.Query query) throws EngineIoException {
    String path = query.path();
    var libraries =
        (layout == null ? LockedLibraries.paths(site) : LockedLibraries.paths(layout))
            .orElse(List.of());
    if (path.indexOf('\0') >= 0
        || !OpenKits.isKit(site, layout, libraries, path)
        || (query.text().isEmpty() && !SiteDirectory.isDataFile(site, libraries, path))) {
      return refusal(path, Code.KIT_SURFACE, Cause.INVALID_REQUEST, path);
    }
    byte[] bytes =
        query.text().isPresent()
            ? SiteDirectory.openKitText(
                site, path, query.text().orElseThrow().getBytes(StandardCharsets.UTF_8))
            : SiteDirectory.read(site, path);
    if (query.registry().isEmpty()) {
      return resolve(query, KitReader.read(path, bytes, null, null), null);
    }
    var store = layout == null ? new SnapshotStore(site) : new SnapshotStore(layout);
    var stored = new StoredInputs(store).registry(query.registry().orElseThrow());
    if (stored instanceof Outcome.Refused<RegistryInput> refused) return refused.refusedAs();
    var dump = ((Outcome.Done<RegistryInput>) stored).value();
    var packs = layout == null ? ComponentRegistry.read(site) : ComponentRegistry.read(layout);
    if (packs instanceof Outcome.Refused<?> refused) return refused.refusedAs();
    var families = Planner.declarationsOf(((Outcome.Done<Families>) packs).value().families());
    var kit = KitReader.read(path, bytes, dump.registry(), families);
    return resolve(query, kit, dump);
  }

  /// Resolve only after all written values are checked. An absent dump leaves a written preview.
  private static Outcome<KitHeights> resolve(
      KitHeights.Query query, Outcome<Kit> read, @Nullable RegistryInput dump) {
    if (read instanceof Outcome.Refused<Kit> refused) return refused.refusedAs();
    Kit kit = ((Outcome.Done<Kit>) read).value();
    var view = new KitView(kit, dump == null ? null : dump.registry(), _ -> {});
    JsonValue registry =
        dump == null ? JsonNull.NULL : new JsonString(Fingerprint.of(dump.file().bytes()).text());
    var display = new Display(query.path(), kit, registry);
    if (registry != JsonNull.NULL) {
      view.surfaces().forEach(name -> display.add(name, view.surface(name)));
    }
    if (query.request().isPresent()) {
      var request = query.request().orElseThrow();
      if (!NAME.matcher(request.role()).matches()) {
        return refusal(query.path(), Code.KIT_SURFACE, Cause.INVALID_REQUEST, request.role());
      }
      var role = new Name(request.role());
      if (!view.hasRole(role))
        return refusal(query.path(), Code.KIT_NAME, Cause.UNDECLARED_ROLE, role.text());
      var height = number(request.height());
      if (height.isEmpty())
        return refusal(query.path(), Code.KIT_SURFACE, Cause.INVALID_REQUEST, role.text());
      if (registry != JsonNull.NULL) {
        try {
          var surface =
              view.surfaces().contains(role) ? view.surface(role) : view.wholeSurface(role);
          if (!view.surfaces().contains(role)) display.add(role, surface);
          display.answer(role, surface.nearest(height.orElseThrow()));
        } catch (IllegalArgumentException invalid) {
          return refusal(query.path(), Code.KIT_SURFACE, Cause.INVALID_REQUEST, role.text());
        }
      }
    }
    return new Outcome.Done<>(display.result());
  }

  /// A command argument has the same exact number syntax and range as a design member.
  private static Optional<Rational> number(String spelling) {
    if (spelling.length() > 514 || !NUMBER.matcher(spelling).matches()) return Optional.empty();
    return Numbers.reduced(spelling)
        .filter(value -> value.fits() && value.numerator().signum() > 0)
        .map(value ->
            new Rational(value.numerator().longValueExact(), value.denominator().longValueExact()));
  }

  private static Outcome<KitHeights> refusal(String path, Code code, Cause cause, String name) {
    return new Outcome.Refused<>(
        List.of(new Finding.Named(code, cause, new Place.Position(path, 1, 1), name)));
  }

  /// Keeps the command text and the workspace result in the same order.
  private static final class Display {
    private final String path;
    private final Kit kit;
    private final JsonValue registry;
    private final List<JsonValue> surfaces = new ArrayList<>();
    private final StringBuilder text = new StringBuilder();
    private JsonValue answer = JsonNull.NULL;

    /// Show the written blocks even without a registry to check them against.
    private Display(String path, Kit kit, JsonValue registry) {
      this.path = path;
      this.kit = kit;
      this.registry = registry;
      text.append(path).append('\n');
      if (registry == JsonNull.NULL) text.append("unverified, no registry selected\n");
      kit.roles()
          .forEach(role ->
              text.append(role.name()).append(" ").append(block(role.block())).append('\n'));
      if (registry == JsonNull.NULL) {
        kit.surfaces()
            .forEach(surface ->
                surface
                    .variants()
                    .forEach(variant ->
                        text.append("  ")
                            .append(surface.name())
                            .append(" ")
                            .append(fraction(variant.height()))
                            .append(" ")
                            .append(block(variant.block()))
                            .append(" unverified\n")));
      }
    }

    /// The last variant is always the repeating full block.
    private void add(Name role, Surface surface) {
      var variants = new ArrayList<JsonValue>();
      for (var variant : surface.variants()) {
        variants.add(variant(variant));
        text.append("  ")
            .append(role.text())
            .append(" ")
            .append(fraction(variant.height()))
            .append(" ")
            .append(block(variant.block()))
            .append(" ")
            .append(variant.source())
            .append('\n');
      }
      surfaces.add(
          new JsonObject(
              Map.of("name", new JsonString(role.text()), "variants", new JsonArray(variants))));
    }

    /// The signed difference is positive when the realized surface is higher.
    private void answer(Name role, Surface.Answer result) {
      var difference = result.difference();
      text.append(role.text())
          .append(" requested ")
          .append(fraction(result.requested()))
          .append(" actual ")
          .append(fraction(result.actual()))
          .append(" difference ");
      if (!difference.startsWith("-") && !difference.equals("0/1")) text.append('+');
      text.append(difference).append('\n');
      for (var block : result.stack()) text.append("  ").append(block(block)).append('\n');
      answer =
          new JsonObject(
              Map.of(
                  "role", new JsonString(role.text()),
                  "requested", new JsonString(fraction(result.requested())),
                  "actual", new JsonString(fraction(result.actual())),
                  "difference", new JsonString(difference),
                  "fullCount", new JsonInteger(result.fullCount()),
                  "fullBlock", KitJson.block(result.fullBlock()),
                  "top", result.top().map(Display::variant).orElse(JsonNull.NULL),
                  "stack", new JsonArray(result.stack().stream().map(KitJson::block).toList())));
    }

    /// The written kit remains separate from the sorted, checked variants.
    private KitHeights result() {
      return new KitHeights(
          new JsonObject(
              Map.of(
                  "path",
                  new JsonString(path),
                  "kit",
                  KitJson.of(kit),
                  "registry",
                  registry,
                  "surfaces",
                  new JsonArray(surfaces),
                  "answer",
                  answer)),
          text.toString());
    }

    /// A top has the same representation in the list and in the answer.
    private static JsonValue variant(Surface.Variant variant) {
      return new JsonObject(
          Map.of(
              "height",
              new JsonString(fraction(variant.height())),
              "block",
              KitJson.block(variant.block()),
              "source",
              new JsonString(variant.source())));
    }

    private static String fraction(Rational height) {
      return height.numerator() + "/" + height.denominator();
    }

    private static String block(BlockState block) {
      return block.properties().isEmpty() ? block.block() : block.block() + block.properties();
    }
  }
}
