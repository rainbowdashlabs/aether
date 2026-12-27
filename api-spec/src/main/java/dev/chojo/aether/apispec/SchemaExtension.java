/*
 *     SPDX-License-Identifier: LGPL-3.0-or-later
 *
 *     Copyright (C) RainbowDashLabs and Contributor
 */

package dev.chojo.aether.apispec;

/**
 * Adds components to the description once every route's types are described, such as an object built from
 * the constants of an enum.
 */
@FunctionalInterface
public interface SchemaExtension {

    /**
     * Adds components through the given context.
     *
     * @param context the described types and the means to add more
     */
    void extend(SchemaContext context);
}
