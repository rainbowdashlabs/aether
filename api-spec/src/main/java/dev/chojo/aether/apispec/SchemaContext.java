/*
 *     SPDX-License-Identifier: LGPL-3.0-or-later
 *
 *     Copyright (C) RainbowDashLabs and Contributor
 */

package dev.chojo.aether.apispec;

import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.lang.reflect.Type;
import java.util.List;
import java.util.function.Supplier;

/** What a {@link SchemaExtension} sees of the types described so far, and how it adds components. */
public interface SchemaContext {

    /**
     * The mapper the API writes and reads with.
     *
     * @return the mapper
     */
    JsonMapper mapper();

    /**
     * The schema of a type as the API writes it, registering the components it needs.
     *
     * @param type the declared type
     * @return an inline schema or a reference to a component
     */
    ObjectNode schemaOf(Type type);

    /**
     * Every enum described so far, ordered by class name.
     *
     * @return the enums
     */
    List<Class<?>> describedEnums();

    /**
     * Whether the component named after a type describes that type.
     *
     * @param type the type
     * @return whether its component is registered and belongs to it
     */
    boolean describes(Class<?> type);

    /**
     * Registers a component, unless one with that name already belongs to the same owner.
     *
     * @param name    the component name
     * @param owner   what the component describes; two different owners of one name fail the generation
     * @param builder builds the schema when the component is new
     * @return a reference to the component
     */
    ObjectNode addComponent(String name, Object owner, Supplier<ObjectNode> builder);
}
