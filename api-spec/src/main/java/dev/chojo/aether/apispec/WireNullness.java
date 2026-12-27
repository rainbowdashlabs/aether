/*
 *     SPDX-License-Identifier: LGPL-3.0-or-later
 *
 *     Copyright (C) RainbowDashLabs and Contributor
 */

package dev.chojo.aether.apispec;

import tools.jackson.databind.introspect.AnnotatedMember;
import tools.jackson.databind.introspect.AnnotatedParameter;
import tools.jackson.databind.introspect.BeanPropertyDefinition;

import java.lang.annotation.Annotation;
import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.AnnotatedType;
import java.lang.reflect.Executable;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.RecordComponent;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Whether a property of a wire type is marked nullable.
 *
 * <p>A reference is non-null unless its declaration carries one of the nullable annotations, matched by
 * class name, on the declaration or on its type. For a record that is the component; for any other type it
 * is the getter, the field or the constructor parameter the property is read or written through. Only
 * annotations retained at runtime can be seen.
 */
final class WireNullness {

    private final Set<String> annotations;

    /**
     * @param annotations the class names of the annotations that mark a property nullable
     */
    WireNullness(Set<String> annotations) {
        this.annotations = Set.copyOf(annotations);
    }

    /**
     * @param owner    the type that declares the property
     * @param property the property as the mapper sees it
     * @return whether the property is marked nullable
     */
    boolean isNullable(Class<?> owner, BeanPropertyDefinition property) {
        if (owner.isRecord()) {
            return Arrays.stream(owner.getRecordComponents())
                    .filter(component -> component.getName().equals(property.getInternalName()))
                    .anyMatch(this::isMarked);
        }
        return Stream.of(property.getGetter(), property.getField(), property.getConstructorParameter())
                .anyMatch(this::isMarked);
    }

    private boolean isMarked(RecordComponent component) {
        return isMarked(component, component.getAnnotatedType());
    }

    private boolean isMarked(AnnotatedMember member) {
        if (member == null) return false;
        if (member instanceof AnnotatedParameter parameter) {
            Executable owner = (Executable) parameter.getOwner().getMember();
            int index = parameter.getIndex();
            return isMarked(owner.getParameters()[index], owner.getAnnotatedParameterTypes()[index]);
        }
        if (member.getMember() instanceof Method method) return isMarked(method, method.getAnnotatedReturnType());
        if (member.getMember() instanceof Field field) return isMarked(field, field.getAnnotatedType());
        return false;
    }

    private boolean isMarked(AnnotatedElement declaration, AnnotatedType type) {
        return Stream.concat(Stream.of(declaration.getAnnotations()), Stream.of(type.getAnnotations()))
                .map(Annotation::annotationType)
                .map(Class::getName)
                .anyMatch(annotations::contains);
    }
}
