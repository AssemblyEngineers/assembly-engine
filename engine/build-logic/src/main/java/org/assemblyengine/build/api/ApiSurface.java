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
import java.lang.classfile.Signature;
import java.lang.classfile.attribute.InnerClassInfo;
import java.lang.classfile.attribute.ModuleAttribute;
import java.lang.classfile.attribute.RecordComponentInfo;
import java.lang.classfile.constantpool.ClassEntry;
import java.lang.reflect.AccessFlag;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/// What a compiled module offers to the modules that use it, as sorted lines of text: one for each
/// type and member that code outside the module can name.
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
    surface.visibleClasses().forEach(name -> surface.addClass(classes.get(name)));
    return List.copyOf(surface.lines);
  }

  private void addModule(ClassModel descriptor, ModuleAttribute module) {
    String name = "module " + module.moduleName().asSymbol().name() + ": ";
    lines.add(name + "Java " + (descriptor.majorVersion() - VERSION_BEFORE_JAVA_1));
    exported.forEach(opened -> lines.add(name + "exports " + opened));

    for (var required : module.requires()) {
      if (required.requiresFlags().contains(AccessFlag.TRANSITIVE)) {
        lines.add(name + "requires transitive " + required.requires().asSymbol().name());
      }
    }
  }

  // A type outside the module can inherit members from a supertype it cannot name, so the
  // supertypes of a visible type count as well.
  private Set<String> visibleClasses() {
    var found = new TreeSet<String>();
    var waiting = new ArrayDeque<String>();
    classes.keySet().stream().filter(this::visible).forEach(waiting::add);

    while (!waiting.isEmpty()) {
      String name = waiting.remove();
      ClassModel model = classes.get(name);
      if (model == null || !found.add(name)) continue;

      model.superclass().ifPresent(parent -> waiting.add(parent.asInternalName()));
      model.interfaces().forEach(parent -> waiting.add(parent.asInternalName()));
    }
    return found;
  }

  private boolean visible(String name) {
    ClassModel model = classes.get(name);
    if (model == null) return false;

    Optional<InnerClassInfo> nested = nesting(model);
    if (nested.isEmpty()) {
      return model.flags().has(AccessFlag.PUBLIC) && exported.contains(packageOf(name));
    }
    return offered(nested.get().flags())
        && nested.get().outerClass().filter(outer -> visible(outer.asInternalName())).isPresent();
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
    String owner = model.thisClass().asInternalName().replace('/', '.');
    Set<AccessFlag> flags = nesting(model).map(InnerClassInfo::flags).orElse(model.flags().flags());

    addDeclaration(owner, model, flags);
    addAnnotations(owner, model);
    addEnumConstants(owner, model);

    for (FieldModel field : model.fields()) {
      if (offered(field.flags())) addField(owner, field);
    }

    for (MethodModel method : model.methods()) {
      if (offered(method.flags())) addMethod(owner, method, methodModifiers(method, flags));
    }
  }

  private static String methodModifiers(MethodModel method, Set<AccessFlag> owner) {
    Set<AccessFlag> flags = method.flags().flags();
    // No type can extend a final one, so `final` on its methods says nothing. The compiler sets it
    // on the methods it writes for a record, and a method written by hand may leave it out.
    boolean extendable = !owner.contains(AccessFlag.FINAL);
    String shown = modifiers(flags, flag -> extendable || flag != AccessFlag.FINAL);

    // Class files have no flag for it: a method with a body that belongs to an interface's objects.
    boolean inherited =
        owner.contains(AccessFlag.INTERFACE)
            && !flags.contains(AccessFlag.ABSTRACT)
            && !flags.contains(AccessFlag.STATIC);
    return inherited ? shown + "default " : shown;
  }

  private void addDeclaration(String owner, ClassModel model, Set<AccessFlag> flags) {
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

    ClassSignature signature =
        model
            .findAttribute(Attributes.signature())
            .map(attribute -> attribute.asClassSignature())
            .orElseGet(() -> plainSignature(model));

    var text = new StringBuilder(owner).append(": ").append(modifiers).append(kind);
    text.append(ApiText.parameters(signature.typeParameters()));
    record.ifPresent(components -> {
      text.append(
          components.components().stream()
              .map(part -> component(part) + " " + part.name().stringValue())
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

  private static ClassSignature plainSignature(ClassModel model) {
    return ClassSignature.of(
        (Signature.ClassTypeSig) Signature.of(model.superclass().orElseThrow().asSymbol()),
        model.interfaces().stream()
            .map(parent -> (Signature.ClassTypeSig) Signature.of(parent.asSymbol()))
            .toArray(Signature.ClassTypeSig[]::new));
  }

  private static String component(RecordComponentInfo part) {
    return ApiText.type(
        part.findAttribute(Attributes.signature())
            .map(attribute -> attribute.asTypeSignature())
            .orElseGet(() -> Signature.of(part.descriptorSymbol())));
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
    Signature type =
        field
            .findAttribute(Attributes.signature())
            .map(attribute -> attribute.asTypeSignature())
            .orElseGet(() -> Signature.of(field.fieldTypeSymbol()));
    String value =
        field
            .findAttribute(Attributes.constantValue())
            .map(constant -> " = " + ApiText.constant(constant.constant().constantValue()))
            .orElse("");

    String declared =
        owner
            + ": "
            + modifiers(field.flags().flags(), _ -> true)
            + ApiText.type(type)
            + " "
            + field.fieldName().stringValue();
    lines.add(declared + value);
    addAnnotations(declared, field);
  }

  private void addMethod(String owner, MethodModel method, String modifiers) {
    MethodSignature signature =
        method
            .findAttribute(Attributes.signature())
            .map(attribute -> attribute.asMethodSignature())
            .orElseGet(() -> MethodSignature.of(method.methodTypeSymbol()));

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

    // A signature names the exceptions only when one of them is a type variable.
    Stream<String> thrown =
        signature.throwableSignatures().isEmpty()
            ? method.findAttribute(Attributes.exceptions()).stream()
                .flatMap(attribute -> attribute.exceptions().stream())
                .map(ApiSurface::name)
            : signature.throwableSignatures().stream().map(ApiText::type);
    append(text, " throws ", thrown);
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

  private static void append(StringBuilder text, String label, Stream<String> names) {
    String joined = names.collect(Collectors.joining(", "));
    if (!joined.isEmpty()) text.append(label).append(joined);
  }
}
