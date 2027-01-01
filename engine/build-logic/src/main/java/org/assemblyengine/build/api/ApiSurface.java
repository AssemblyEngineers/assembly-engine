package org.assemblyengine.build.api;

import java.io.IOException;
import java.lang.classfile.AccessFlags;
import java.lang.classfile.Annotation;
import java.lang.classfile.AttributedElement;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.ClassSignature;
import java.lang.classfile.FieldModel;
import java.lang.classfile.MethodModel;
import java.lang.classfile.MethodSignature;
import java.lang.classfile.attribute.InnerClassInfo;
import java.lang.classfile.attribute.ModuleAttribute;
import java.lang.classfile.constantpool.ClassEntry;
import java.lang.reflect.AccessFlag;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.BiFunction;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/// What a compiled module offers to the modules that use it, as sorted lines of text: one for each
/// type and member that code outside the module can use.
///
/// The lines come from the class files without loading them, so method bodies, comments and
/// whatever else a caller cannot see leave them as they are.
public final class ApiSurface {
  // The first class file version is 45, for Java 1.
  private static final int VERSION_BEFORE_JAVA_1 = 44;
  private static final List<AccessFlag> MODIFIERS =
      List.of(
          AccessFlag.PUBLIC,
          AccessFlag.PROTECTED,
          AccessFlag.ABSTRACT,
          AccessFlag.STATIC,
          AccessFlag.FINAL);

  private final Map<String, ClassModel> classes;
  private final Set<String> exported;
  private final Set<String> lines = new TreeSet<>();

  private ApiSurface(Map<String, ClassModel> classes, Set<String> exported) {
    this.classes = classes;
    this.exported = exported;
  }

  /// Reads the surface of the module whose classes, `module-info.class` included, are in a
  /// directory.
  public static List<String> read(Path directory) throws IOException {
    var classes = new TreeMap<String, ClassModel>();
    try (Stream<Path> files = Files.walk(directory)) {
      for (Path file : files.filter(path -> path.toString().endsWith(".class")).toList()) {
        ClassModel model = ClassFile.of().parse(file);
        classes.put(model.thisClass().asInternalName(), model);
      }
    }

    ClassModel descriptor = classes.remove("module-info");
    if (descriptor == null) {
      throw new IOException("There is no module-info.class in " + directory);
    }
    ModuleAttribute module = descriptor.findAttribute(Attributes.module()).orElseThrow();

    var exported = new HashSet<String>();
    for (var export : module.exports()) {
      if (export.exportsTo().isEmpty()) exported.add(export.exportedPackage().asSymbol().name());
    }

    var surface = new ApiSurface(classes, exported);
    surface.addModule(descriptor, module);
    surface.addPackages();
    for (String name : surface.openClasses()) {
      ClassModel open = classes.get(name);
      surface.addClass(open);
      surface.namedClasses(open).forEach(named -> surface.addDeclaration(classes.get(named)));
    }
    return List.copyOf(surface.lines);
  }

  private void addModule(ClassModel descriptor, ModuleAttribute module) {
    String declared = "module " + module.moduleName().asSymbol().name();
    String name = declared + ": ";
    lines.add(name + "Java " + (descriptor.majorVersion() - VERSION_BEFORE_JAVA_1));
    exported.forEach(opened -> lines.add(name + "exports " + opened));
    addAnnotations(declared, descriptor);

    for (var required : module.requires()) {
      boolean optional = required.requiresFlags().contains(AccessFlag.STATIC_PHASE);
      boolean passedOn = required.requiresFlags().contains(AccessFlag.TRANSITIVE);
      // Modules that use this one neither read such a module nor need it to run.
      if (optional && !passedOn) continue;

      lines.add(
          name
              + "requires "
              + (optional ? "static " : "")
              + (passedOn ? "transitive " : "")
              + required.requires().asSymbol().name());
    }
  }

  private void addPackages() {
    for (String opened : exported) {
      ClassModel described = classes.get(opened.replace('.', '/') + "/package-info");
      if (described != null) addAnnotations("package " + opened, described);
    }
  }

  // The types whose members code outside the module can use. A hidden type is one of them when an
  // open type extends it, because the open type inherits its members and nested types.
  //
  // A public type inside a hidden one is open when an open type names it. For a call on such a
  // value, the compiler looks only at the access of the type itself.
  private Set<String> openClasses() {
    var waiting = new ArrayDeque<String>();
    var nested = new TreeMap<String, List<String>>();
    classes.forEach((name, model) -> {
      Optional<InnerClassInfo> nesting = nesting(model);
      if (nesting.isEmpty()) {
        if (accessible(name)) waiting.add(name);
      } else if (offered(nesting.get().flags())) {
        nesting
            .get()
            .outerClass()
            .ifPresent(outer ->
                nested.computeIfAbsent(outer.asInternalName(), _ -> new ArrayList<>()).add(name));
      }
    });

    return closure(
        waiting,
        (name, model) ->
            Stream.of(
                    nested.getOrDefault(name, List.of()).stream(),
                    Stream.concat(model.superclass().stream(), model.interfaces().stream())
                        .map(ClassEntry::asInternalName),
                    namedClasses(model).stream().filter(this::accessible))
                .flatMap(names -> names));
  }

  // The types that the declarations of an open type and its members name, with the types those
  // extend. Code outside the module can pass a value of a hidden one to whatever takes one of its
  // supertypes, but the compiler refuses every use of its members.
  private Set<String> namedClasses(ClassModel open) {
    var waiting = new ArrayDeque<String>();
    ApiSignatures.classes(open).forEach(waiting::add);
    open.fields().stream()
        .filter(field -> offered(field.flags()))
        .flatMap(field -> ApiSignatures.classes(ApiSignatures.of(field)))
        .forEach(waiting::add);
    offeredMethods(open).stream().flatMap(ApiSignatures::classes).forEach(waiting::add);
    return closure(waiting, (_, model) -> ApiSignatures.classes(model));
  }

  private boolean accessible(String name) {
    return flags(classes.get(name)).contains(AccessFlag.PUBLIC)
        && exported.contains(packageOf(name));
  }

  // Leaves out the types that are not from this module.
  private Set<String> closure(
      Deque<String> waiting, BiFunction<String, ClassModel, Stream<String>> next) {
    var found = new TreeSet<String>();
    while (!waiting.isEmpty()) {
      String name = waiting.remove();
      ClassModel model = classes.get(name);
      if (model != null && found.add(name)) next.apply(name, model).forEach(waiting::add);
    }
    return found;
  }

  // The access of a nested class is in this entry. Its own flags know only public and package.
  private static Optional<InnerClassInfo> nesting(ClassModel model) {
    return model.findAttribute(Attributes.innerClasses()).stream()
        .flatMap(attribute -> attribute.classes().stream())
        .filter(
            entry -> entry.innerClass().asInternalName().equals(model.thisClass().asInternalName()))
        .findFirst();
  }

  private static String packageOf(String name) {
    return name.substring(0, Math.max(0, name.lastIndexOf('/'))).replace('/', '.');
  }

  private void addClass(ClassModel model) {
    String owner = name(model.thisClass());
    Set<AccessFlag> flags = flags(model);

    addDeclaration(model);
    addAnnotations(owner, model);
    addEnumConstants(owner, model);

    for (FieldModel field : model.fields()) {
      if (offered(field.flags())) addField(owner, field);
    }

    for (MethodModel method : offeredMethods(model)) {
      addMethod(owner, method, methodModifiers(method, flags));
    }
  }

  private static String methodModifiers(MethodModel method, Set<AccessFlag> owner) {
    Set<AccessFlag> flags = method.flags().flags();
    // Nobody else can extend a final type or an enum, so `final` on their methods says nothing. The
    // compiler sets it on the methods it writes for a record, and a method written by hand may
    // leave it out. Whether an enum's constants share a method's body is not visible either.
    boolean constants = owner.contains(AccessFlag.ENUM);
    boolean extendable = !constants && !owner.contains(AccessFlag.FINAL);
    String shown =
        modifiers(
            flags,
            flag ->
                (extendable || flag != AccessFlag.FINAL)
                    && !(constants && flag == AccessFlag.ABSTRACT));

    // Class files have no flag for it: a method with a body that belongs to an interface's objects.
    boolean inherited =
        owner.contains(AccessFlag.INTERFACE)
            && !flags.contains(AccessFlag.ABSTRACT)
            && !flags.contains(AccessFlag.STATIC);
    return inherited ? shown + "default " : shown;
  }

  private static Set<AccessFlag> flags(ClassModel model) {
    return nesting(model).map(InnerClassInfo::flags).orElse(model.flags().flags());
  }

  private void addDeclaration(ClassModel model) {
    String owner = name(model.thisClass());
    Set<AccessFlag> flags = flags(model);
    var record = model.findAttribute(Attributes.record());
    String kind;
    if (flags.contains(AccessFlag.ANNOTATION)) kind = "@interface";
    else if (flags.contains(AccessFlag.INTERFACE)) kind = "interface";
    else if (flags.contains(AccessFlag.ENUM)) kind = "enum";
    else if (record.isPresent()) kind = "record";
    else kind = "class";

    // The compiler derives these from the bodies of an enum's constants.
    boolean derived = kind.equals("enum");
    String modifiers =
        modifiers(
            flags,
            flag ->
                !(derived && (flag == AccessFlag.FINAL || flag == AccessFlag.ABSTRACT))
                    && !(flag == AccessFlag.ABSTRACT && flags.contains(AccessFlag.INTERFACE)));

    ClassSignature signature = ApiSignatures.of(model);

    var text = new StringBuilder(owner).append(": ").append(modifiers).append(kind);
    text.append(ApiText.parameters(signature.typeParameters()));
    record.ifPresent(components -> {
      text.append(
          components.components().stream()
              .map(part -> ApiText.type(ApiSignatures.of(part)) + " " + part.name().stringValue())
              .collect(Collectors.joining(", ", "(", ")")));
      components
          .components()
          .forEach(part -> addAnnotations(owner + "(" + part.name().stringValue() + ")", part));
    });

    text.append(" extends ").append(ApiText.type(signature.superclassSignature()));
    append(text, " implements ", signature.superinterfaceSignatures().stream().map(ApiText::type));
    if (!derived) {
      append(
          text,
          " permits ",
          model.findAttribute(Attributes.permittedSubclasses()).stream()
              .flatMap(attribute -> attribute.permittedSubclasses().stream())
              .map(ApiSurface::name));
    }
    lines.add(text.toString());
  }

  // Comparing and iterating follow the order of the constants, which the sorted lines do not show.
  private void addEnumConstants(String owner, ClassModel model) {
    List<String> constants =
        model.fields().stream()
            .filter(field -> field.flags().has(AccessFlag.ENUM))
            .map(field -> field.fieldName().stringValue())
            .toList();
    if (!constants.isEmpty()) lines.add(owner + ": constants " + String.join(", ", constants));
  }

  private void addField(String owner, FieldModel field) {
    String value =
        field
            .findAttribute(Attributes.constantValue())
            .map(constant -> " = " + ApiText.constant(constant.constant().constantValue()))
            .orElse("");

    String declared =
        owner
            + ": "
            + modifiers(field.flags().flags(), _ -> true)
            + ApiText.type(ApiSignatures.of(field))
            + " "
            + field.fieldName().stringValue();
    lines.add(declared + value);
    addAnnotations(declared, field);
  }

  private void addMethod(String owner, MethodModel method, String modifiers) {
    MethodSignature signature = ApiSignatures.of(method);

    String parameters =
        signature.arguments().stream().map(ApiText::type).collect(Collectors.joining(", "));
    if (method.flags().has(AccessFlag.VARARGS)) {
      parameters = parameters.substring(0, parameters.length() - "[]".length()) + "...";
    }

    String typeParameters = ApiText.parameters(signature.typeParameters());
    var text =
        new StringBuilder(owner)
            .append(": ")
            .append(modifiers)
            .append(typeParameters)
            .append(typeParameters.isEmpty() ? "" : " ")
            .append(ApiText.type(signature.result()))
            .append(" ")
            .append(method.methodName().stringValue())
            .append("(")
            .append(parameters)
            .append(")");

    append(text, " throws ", ApiSignatures.thrown(method).map(ApiText::type));
    String declared = text.toString();

    method
        .findAttribute(Attributes.annotationDefault())
        .ifPresent(value -> text.append(" default ").append(ApiText.value(value.defaultValue())));
    lines.add(text.toString());
    addAnnotations(declared, method);
  }

  private void addAnnotations(String declared, AttributedElement element) {
    var found = new ArrayList<String>();
    element
        .findAttribute(Attributes.runtimeVisibleAnnotations())
        .ifPresent(all -> all.annotations().forEach(one -> found.add(ApiText.annotation(one))));
    element
        .findAttribute(Attributes.runtimeInvisibleAnnotations())
        .ifPresent(all -> all.annotations().forEach(one -> found.add(ApiText.annotation(one))));
    element
        .findAttribute(Attributes.runtimeVisibleTypeAnnotations())
        .ifPresent(all -> all.annotations().forEach(one -> found.add(ApiText.annotation(one))));
    element
        .findAttribute(Attributes.runtimeInvisibleTypeAnnotations())
        .ifPresent(all -> all.annotations().forEach(one -> found.add(ApiText.annotation(one))));
    element
        .findAttribute(Attributes.runtimeVisibleParameterAnnotations())
        .ifPresent(all -> addParameters(found, all.parameterAnnotations()));
    element
        .findAttribute(Attributes.runtimeInvisibleParameterAnnotations())
        .ifPresent(all -> addParameters(found, all.parameterAnnotations()));

    found.forEach(annotation -> lines.add(declared + " has " + annotation));
  }

  private static void addParameters(List<String> found, List<List<Annotation>> parameters) {
    for (int index = 0; index < parameters.size(); index++) {
      for (var annotation : parameters.get(index)) {
        found.add(ApiText.annotation(annotation) + " at parameter " + index);
      }
    }
  }

  // A hidden abstract method counts because a class in another package cannot implement it, and so
  // cannot extend the type. Nobody can extend an enum anyway.
  private static List<MethodModel> offeredMethods(ClassModel model) {
    boolean extendable = !model.flags().has(AccessFlag.ENUM);
    return model.methods().stream()
        .filter(method ->
            offered(method.flags()) || (extendable && method.flags().has(AccessFlag.ABSTRACT)))
        .toList();
  }

  private static boolean offered(AccessFlags flags) {
    return offered(flags.flags());
  }

  private static boolean offered(Set<AccessFlag> flags) {
    return (flags.contains(AccessFlag.PUBLIC) || flags.contains(AccessFlag.PROTECTED))
        && !flags.contains(AccessFlag.SYNTHETIC);
  }

  private static String modifiers(Set<AccessFlag> flags, Predicate<AccessFlag> shown) {
    return MODIFIERS.stream()
        .filter(flags::contains)
        .filter(shown)
        .map(flag -> flag.toString().toLowerCase(Locale.ROOT) + " ")
        .collect(Collectors.joining());
  }

  private static String name(ClassEntry entry) {
    return entry.asInternalName().replace('/', '.');
  }

  // The order of these names means nothing to a caller. Permitted subtypes can come in the order
  // that a source file declares them.
  private static void append(StringBuilder text, String label, Stream<String> names) {
    String joined = names.sorted().collect(Collectors.joining(", "));
    if (!joined.isEmpty()) text.append(label).append(joined);
  }
}
