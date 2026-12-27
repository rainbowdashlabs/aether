/*
 *     SPDX-License-Identifier: LGPL-3.0-or-later
 *
 *     Copyright (C) RainbowDashLabs and Contributor
 */

package dev.chojo.aether.apispec;

import io.javalin.openapi.HttpMethod;
import io.javalin.openapi.OpenApi;

/**
 * One method on one path, as one annotation describes it.
 *
 * @param path       the path, with its parameters in braces
 * @param method     the verb
 * @param annotation the annotation describing it
 * @param location   the route class and handler carrying the annotation
 */
public record Operation(String path, HttpMethod method, OpenApi annotation, String location) {
    String key() {
        return path + " " + method.ordinal() + " " + method;
    }
}
