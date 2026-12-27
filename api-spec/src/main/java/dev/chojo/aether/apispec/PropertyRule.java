/*
 *     SPDX-License-Identifier: LGPL-3.0-or-later
 *
 *     Copyright (C) RainbowDashLabs and Contributor
 */

package dev.chojo.aether.apispec;

import org.jspecify.annotations.Nullable;
import tools.jackson.databind.node.ObjectNode;

/**
 * Replaces the schema of a property that an application writes in its own way, such as an internal
 * {@code int} id a module of the mapper writes as a UUID string.
 *
 * <p>Rules are asked in the order they were added, and the first schema returned is used. Whether the
 * property is nullable is still applied on top of it, to a copy, so a rule may return one shared node.
 */
@FunctionalInterface
public interface PropertyRule {

    /**
     * The schema of a property, if this rule decides it.
     *
     * @param property the property as the mapper writes or reads it
     * @return the schema to use, or {@code null} to leave the property to the next rule
     */
    @Nullable
    ObjectNode schemaOf(WireProperty property);
}
