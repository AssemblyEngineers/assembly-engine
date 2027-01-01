package org.assemblyengine.build.api;

import java.lang.classfile.Annotation;
import java.lang.classfile.AnnotationValue;
import java.lang.classfile.Signature;
import java.lang.classfile.TypeAnnotation;
import java.util.List;
import java.util.stream.Collectors;

/// The text of types, constants and annotations in an [ApiSurface]. Every text stays on one line,
/// and types have their full names, so equal texts mean equal declarations.
final class ApiText {
  private ApiText() {}

  /// A type with its type arguments. A nested type keeps the `$` of its class name.
  static String type(Signature signature) {
    return switch (signature) {
      case Signature.BaseTypeSig base -> primitive(base.baseType());
      case Signature.TypeVarSig variable -> variable.identifier();
      case Signature.ArrayTypeSig array -> type(array.componentSignature()) + "[]";
      case Signature.ClassTypeSig named -> {
        String outer = named.outerType().map(type -> type(type) + "$").orElse("");
        yield outer + named.className().replace('/', '.') + arguments(named.typeArgs());
      }
    };
  }

  /// Type parameters with their bounds, or nothing when there are none.
  static String parameters(List<Signature.TypeParam> parameters) {
    if (parameters.isEmpty()) return "";

    return parameters.stream()
        .map(parameter -> {
          var bounds =
              parameter.classBound().stream().map(ApiText::type).collect(Collectors.toList());
          parameter.interfaceBounds().forEach(bound -> bounds.add(type(bound)));
          return parameter.identifier()
              + (bounds.isEmpty() ? "" : " extends " + String.join(" & ", bounds));
        })
        .collect(Collectors.joining(", ", "<", ">"));
  }

  /// A constant's value. Text is quoted, with every character outside printable ASCII escaped.
  static String constant(Object value) {
    return switch (value) {
      case String text -> quoted(text, '"');
      case Character character -> quoted(character.toString(), '\'');
      default -> value.toString();
    };
  }

  private static String quoted(String text, char quote) {
    var quoted = new StringBuilder().append(quote);
    for (char unit : text.toCharArray()) {
      if (unit == quote || unit == '\\') quoted.append('\\').append(unit);
      else if (unit >= ' ' && unit <= '~') quoted.append(unit);
      else quoted.append("\\u").append(Integer.toHexString(0x10000 | unit).substring(1));
    }
    return quoted.append(quote).toString();
  }

  /// An annotation with the values its source gives.
  static String annotation(Annotation annotation) {
    String values =
        annotation.elements().stream()
            .map(element -> element.name().stringValue() + "=" + value(element.value()))
            .sorted()
            .collect(Collectors.joining(", "));
    return "@"
        + type(Signature.of(annotation.classSymbol()))
        + (values.isEmpty() ? "" : "(" + values + ")");
  }

  /// An annotation on a type, with the use of the type it stands on.
  static String annotation(TypeAnnotation annotation) {
    String path =
        annotation.targetPath().stream()
            .map(step -> "/" + step.typePathKind() + step.typeArgumentIndex())
            .collect(Collectors.joining());
    return annotation(annotation.annotation())
        + " at "
        + annotation.targetInfo().targetType()
        + position(annotation.targetInfo())
        + path;
  }

  /// The value of an annotation's element.
  static String value(AnnotationValue value) {
    return switch (value) {
      case AnnotationValue.OfConstant constant -> constant(constant.resolvedValue());
      case AnnotationValue.OfEnum constant ->
          type(Signature.of(constant.classSymbol())) + "." + constant.constantName().stringValue();
      case AnnotationValue.OfClass named -> type(Signature.of(named.classSymbol())) + ".class";
      case AnnotationValue.OfAnnotation nested -> annotation(nested.annotation());
      case AnnotationValue.OfArray array ->
          array.values().stream().map(ApiText::value).collect(Collectors.joining(", ", "{", "}"));
    };
  }

  private static String arguments(List<Signature.TypeArg> arguments) {
    if (arguments.isEmpty()) return "";

    return arguments.stream()
        .map(argument ->
            switch (argument) {
              case Signature.TypeArg.Unbounded _ -> "?";
              case Signature.TypeArg.Bounded bounded ->
                  switch (bounded.wildcardIndicator()) {
                        case NONE -> "";
                        case EXTENDS -> "? extends ";
                        case SUPER -> "? super ";
                      }
                      + type(bounded.boundType());
            })
        .collect(Collectors.joining(", ", "<", ">"));
  }

  private static String position(TypeAnnotation.TargetInfo target) {
    return switch (target) {
      case TypeAnnotation.TypeParameterTarget at -> " " + at.typeParameterIndex();
      case TypeAnnotation.TypeParameterBoundTarget at ->
          " " + at.typeParameterIndex() + "." + at.boundIndex();
      case TypeAnnotation.SupertypeTarget at -> " " + at.supertypeIndex();
      case TypeAnnotation.FormalParameterTarget at -> " " + at.formalParameterIndex();
      case TypeAnnotation.ThrowsTarget at -> " " + at.throwsTargetIndex();
      default -> "";
    };
  }

  private static String primitive(char descriptor) {
    return switch (descriptor) {
      case 'B' -> "byte";
      case 'C' -> "char";
      case 'D' -> "double";
      case 'F' -> "float";
      case 'I' -> "int";
      case 'J' -> "long";
      case 'S' -> "short";
      case 'Z' -> "boolean";
      case 'V' -> "void";
      default -> throw new IllegalArgumentException("Not a primitive type: " + descriptor);
    };
  }
}
