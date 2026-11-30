package com.pcapplayer.icdConverter;

import com.fasterxml.jackson.databind.JsonNode;
import com.github.javaparser.ast.body.EnumDeclaration;
import com.github.javaparser.ast.body.FieldDeclaration;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.expr.AnnotationExpr;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * What a folder of sources holds, for someone writing the converter's config: every class and enum, whether a class
 * is {@code @BinaryData}, and its fields with their ordinals (to choose the header class, its opcode and length fields,
 * and the message classes).
 */
public final class SourceInspector {

    /** One field of a class; {@code ordinal} is null when the field has no {@code @Ordinal} (the converter skips it). */
    public record FieldInfo(String name, String type, Integer ordinal) {
    }

    /**
     * One class or enum.
     *
     * @param binaryData the class has {@code @BinaryData} (a header or message class usually does)
     * @param fields     a class's fields in source order; empty for an enum
     */
    public record ClassInfo(String name, boolean isEnum, boolean binaryData, String description, List<FieldInfo> fields) {
    }

    /** The classes in name order, and files that could not be parsed. */
    public record Inspection(List<ClassInfo> classes, List<String> warnings) {
    }

    private SourceInspector() {
    }

    /** @param sources a folder of .java files (sub-folders included); any NIO path, a zip file system's too */
    public static Inspection inspect(Path sources) throws IOException {
        List<String> warnings = new ArrayList<>();
        SourceIndex index = SourceIndex.of(sources, warnings);
        List<ClassInfo> classes = new ArrayList<>();

        for (TypeDeclaration<?> type : index.all()) {
            String description = Javadocs.description(type).orElse(null);

            if (type instanceof EnumDeclaration) {
                classes.add(new ClassInfo(type.getNameAsString(), true, false, description, List.of()));
                continue;
            }
            boolean binaryData = type.getAnnotations().stream().anyMatch(annotation -> AnnotationValues.nameOf(annotation).equals("binarydata"));
            classes.add(new ClassInfo(type.getNameAsString(), false, binaryData, description, fields(type)));
        }
        return new Inspection(classes, warnings);
    }

    private static List<FieldInfo> fields(TypeDeclaration<?> type) {
        List<FieldInfo> fields = new ArrayList<>();

        for (FieldDeclaration declaration : type.getFields()) {
            if (declaration.isStatic()) continue;
            Integer ordinal = ordinal(declaration);

            for (VariableDeclarator variable : declaration.getVariables()) {
                fields.add(new FieldInfo(variable.getNameAsString(), variable.getTypeAsString(), ordinal));
            }
        }
        return fields;
    }

    private static Integer ordinal(FieldDeclaration declaration) {
        for (AnnotationExpr annotation : declaration.getAnnotations()) {
            if (!AnnotationValues.nameOf(annotation).equals("ordinal")) continue;
            JsonNode value = AnnotationValues.of(annotation).get("value");
            return value != null && value.canConvertToInt() ? value.intValue() : null;
        }
        return null;
    }
}
