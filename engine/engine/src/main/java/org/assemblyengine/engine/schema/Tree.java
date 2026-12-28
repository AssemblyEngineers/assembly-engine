package org.assemblyengine.engine.schema;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.command.ResourceLocation;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.reader.Abort;
import org.assemblyengine.engine.reader.Refusal;
import org.assemblyengine.sync.protocol.Position;
import org.jspecify.annotations.Nullable;

/// A JSON value being checked against the schema of one of the files the engine reads, with
/// accessors that refuse a value of the wrong shape. A mismatch names the member at fault by JSON
/// Pointer (RFC 6901) and throws [Abort] with the reader's refusal. Each reader checks a file
/// member by member, so the first wrong member ends the read and names itself. Readers share this
/// type in a package the module does not export.
public final class Tree {
  private static final Pattern NAME = Pattern.compile("[a-z0-9_]+");
  private static final int NAME_LENGTH = 64;
  private static final int POSITION_AXES = 3;
  private static final String RESOURCE_ID_RULE =
      "must be a resource location of at most 256 characters";
  private static final String NAME_RULE =
      "must be lowercase letters, digits and underscores, at most 64";

  private static String describe(String at, String rule) {
    return (at.isEmpty() ? "the file" : at) + " " + rule;
  }

  private final JsonValue value;
  private final String at;

  /// The cause and location the reader gives a refused value.
  private record Context(Cause cause, String file, Optional<String> path) {}

  private final Context context;

  private Tree(JsonValue value, String at, Context context) {
    this.value = value;
    this.at = at;
    this.context = context;
  }

  /// Opens a document with the refusal context its reader supplies.
  public static Tree of(JsonValue value, Cause cause, String file) {
    return new Tree(value, "", new Context(cause, file, Optional.empty()));
  }

  /// Opens a document whose finding is also placed at a path.
  public static Tree of(JsonValue value, Cause cause, String prefix, String path) {
    return new Tree(value, "", new Context(cause, prefix, Optional.of(path)));
  }

  /// The JSON value this node holds, for a checker that keeps a member whole once it has checked
  /// its shape.
  public JsonValue value() {
    return value;
  }

  /// Refuses a value that is not an object with exactly the required members and no member outside
  /// the required and the optional ones.
  public Tree object(List<String> required, List<String> optional) {
    Map<String, JsonValue> members = members();
    for (String name : required) {
      if (!members.containsKey(name)) {
        throw mismatch("must have the member " + name);
      }
    }

    for (String name : members.keySet()) {
      if (!required.contains(name) && !optional.contains(name)) {
        throw child(members.get(name), at + "/" + token(name))
            .mismatch("is not a member of its object");
      }
    }
    return this;
  }

  /// Whether an object has a member.
  public boolean has(String name) {
    return members().containsKey(name);
  }

  /// The value of a member the schema leaves optional, and nothing when the object lacks it. A
  /// member that is present with a null value is present.
  public Optional<Tree> optional(String name) {
    JsonValue member = members().get(name);
    if (member == null) {
      return Optional.empty();
    }

    return Optional.of(child(member, at + "/" + token(name)));
  }

  /// The value of a member that [#object] found present.
  public Tree member(String name) {
    JsonValue member = members().get(name);
    if (member == null) {
      throw mismatch("must have the member " + name);
    }
    return child(member, at + "/" + token(name));
  }

  /// The members of an object whose keys the schema leaves free, in code point order of the keys.
  public Map<String, Tree> entries() {
    var entries = new LinkedHashMap<String, Tree>();
    for (Map.Entry<String, JsonValue> member : members().entrySet()) {
      entries.put(member.getKey(), child(member.getValue(), at + "/" + token(member.getKey())));
    }
    return entries;
  }

  /// The members of an object whose keys must be resource locations.
  public Map<String, Tree> resourceIdEntries() {
    Map<String, Tree> entries = entries();

    for (Map.Entry<String, Tree> entry : entries.entrySet()) {
      if (!ResourceLocation.isValid(entry.getKey())) {
        throw entry.getValue().mismatch(RESOURCE_ID_RULE + " as a key");
      }
    }
    return entries;
  }

  /// The members of an object whose keys must be block state property names.
  public Map<String, Tree> nameEntries() {
    Map<String, Tree> entries = entries();

    for (Map.Entry<String, Tree> entry : entries.entrySet()) {
      if (!isName(entry.getKey())) {
        throw entry.getValue().mismatch(NAME_RULE + " as a key");
      }
    }
    return entries;
  }

  /// The elements of an array.
  public List<Tree> array() {
    if (!(value instanceof JsonArray array)) {
      throw mismatch("must be an array");
    }

    var elements = new ArrayList<Tree>(array.elements().size());
    for (int i = 0; i < array.elements().size(); i++) {
      elements.add(child(array.elements().get(i), at + "/" + i));
    }
    return elements;
  }

  /// The elements of an array that holds at least a count of them.
  public List<Tree> array(int minimum) {
    List<Tree> elements = array();
    if (elements.size() < minimum) {
      throw mismatch("must hold at least " + minimum + " elements");
    }
    return elements;
  }

  /// The text of a string.
  public String string() {
    if (!(value instanceof JsonString string)) {
      throw mismatch("must be a string");
    }
    return string.value();
  }

  /// A string that matches a pattern from its start to its end.
  public String string(Pattern pattern, String rule) {
    String text = string();

    if (!pattern.matcher(text).matches()) {
      throw mismatch(rule);
    }
    return text;
  }

  /// A non-empty string.
  public String nonEmptyString() {
    String text = string();

    if (text.isEmpty()) {
      throw mismatch("must not be empty");
    }
    return text;
  }

  /// A resource location of at most 256 characters, such as `minecraft:stone`.
  public String resourceId() {
    String text = string();

    if (!ResourceLocation.isValid(text)) {
      throw mismatch(RESOURCE_ID_RULE);
    }
    return text;
  }

  /// A block state property name or value.
  public String name() {
    String text = string();

    if (!isName(text)) {
      throw mismatch(NAME_RULE);
    }
    return text;
  }

  /// A 64-bit integer.
  public long integer() {
    if (!(value instanceof JsonInteger integer)) {
      throw mismatch("must be an integer");
    }
    return integer.value();
  }

  /// A cell position, an array of three integers: x, y and z.
  public Position position() {
    List<Tree> axes = array();
    if (axes.size() != POSITION_AXES) {
      throw mismatch("must be a position of three integers");
    }

    return new Position(axes.get(0).integer(), axes.get(1).integer(), axes.get(2).integer());
  }

  /// An integer from a minimum to a maximum.
  public long integerBetween(long minimum, long maximum) {
    long number = integer();

    if (!(number >= minimum && number <= maximum)) {
      throw mismatch("must be from " + minimum + " to " + maximum);
    }
    return number;
  }

  /// An integer that fits an `int`.
  public int intValue() {
    return (int) integerBetween(Integer.MIN_VALUE, Integer.MAX_VALUE);
  }

  /// A flag whose canonical representation omits false.
  public boolean flag(String name) {
    if (!has(name)) return false;
    Tree value = member(name);
    if (!value.bool()) throw value.mismatch("must be true when present");
    return true;
  }

  /// A boolean.
  public boolean bool() {
    if (!(value instanceof JsonBoolean flag)) {
      throw mismatch("must be a boolean");
    }
    return flag == JsonBoolean.TRUE;
  }

  /// The mismatch of this member with a rule, for a caller that throws it where the compiler needs
  /// a `throw`.
  public Abort mismatch(String rule) {
    return new Abort(refusal(rule));
  }

  /// Adds the reader's context to the first mismatch at this path.
  private Refusal refusal(String rule) {
    String prefix = context.file().isEmpty() ? "" : context.file() + " ";
    return new Refusal(context.cause(), prefix + describe(at, rule), context.path());
  }

  private Tree child(JsonValue member, String pointer) {
    return new Tree(member, pointer, context);
  }

  /// Builds a model value from what this node holds. A wire model refuses an argument it cannot
  /// hold with an [IllegalArgumentException], which here is a mismatch with the schema.
  public <T> T build(Supplier<T> model) {
    try {
      return model.get();
    } catch (IllegalArgumentException e) {
      throw new Abort(refusal("is not accepted: " + e.getMessage()), e);
    }
  }

  /// The members of this node, which must be an object.
  private Map<String, JsonValue> members() {
    if (!(value instanceof JsonObject object)) {
      throw mismatch("must be an object");
    }
    return object.members();
  }

  private static boolean isName(String text) {
    return text.length() <= NAME_LENGTH && NAME.matcher(text).matches();
  }

  /// A key as one pointer token, with `~` and `/` escaped (RFC 6901 section 3).
  private static String token(String name) {
    return name.replace("~", "~0").replace("/", "~1");
  }

  /// The order check of an array whose elements must each give a text that comes after the one
  /// before it in code point order. One instance checks one array, given its elements in order.
  public static final class Ascending {
    private @Nullable String previous;

    /// Refuses the element unless its text comes after the text of the element before it. The first
    /// element has none before it.
    ///
    /// @param element the element, which a refusal names
    /// @param text the text the element gives
    /// @param rule what the element breaks when it is refused
    public void accept(Tree element, String text, String rule) {
      String before = previous;
      if (before != null && CodePointOrder.INSTANCE.compare(before, text) >= 0) {
        throw element.mismatch(rule);
      }
      previous = text;
    }
  }
}
