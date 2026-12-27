/*
 *     SPDX-License-Identifier: LGPL-3.0-or-later
 *
 *     Copyright (C) RainbowDashLabs and Contributor
 */

package dev.chojo.aether.apispec;

import dev.chojo.aether.apispec.WireSchemas.Direction;
import io.javalin.http.HttpStatus;
import io.javalin.openapi.ContentType;
import io.javalin.openapi.HttpMethod;
import io.javalin.openapi.NULL_CLASS;
import io.javalin.openapi.OpenApi;
import io.javalin.openapi.OpenApiAnnotationsKt;
import io.javalin.openapi.OpenApiContent;
import io.javalin.openapi.OpenApiParam;
import io.javalin.openapi.OpenApiResponse;
import io.javalin.openapi.OpenApis;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.lang.annotation.Annotation;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.reflect.AccessibleObject;
import java.lang.reflect.Member;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Stream;

/**
 * The OpenAPI 3.1 description of a Javalin API: every operation the route classes annotate with
 * {@link OpenApi}, and the types they send and read as the application's own {@link JsonMapper} writes and
 * reads them.
 *
 * <p>The annotations show which type travels on which route and nothing else is taken from them; the
 * schemas come from the mapper's introspection. Responses are described before request bodies, so a type
 * that is both sent and read is described as it is sent. A reference property is non-null unless it carries
 * one of the {@linkplain Builder#nullable nullable annotations}; a primitive is always there.
 *
 * <p>An application commits the description and checks in a test that it {@linkplain #matches matches} what
 * a generation writes, so a frontend can generate its types from the committed file.
 */
public final class ApiDescription {

    /** The nullable annotations a description knows without being told, matched by class name. */
    public static final Set<String> DEFAULT_NULLABLE =
            Set.of("org.jspecify.annotations.Nullable", "jakarta.annotation.Nullable", "javax.annotation.Nullable");

    private static final JsonNodeFactory NODES = JsonNodeFactory.instance;
    private static final JsonMapper WRITER = JsonMapper.builder().build();

    private final List<Class<?>> routeClasses;
    private final JsonMapper mapper;
    private final String title;
    private final String version;
    private final Set<String> nullable;
    private final List<PropertyRule> propertyRules;
    private final List<SchemaExtension> extensions;

    private ApiDescription(Builder builder) {
        this.routeClasses = List.copyOf(builder.routeClasses);
        this.mapper = builder.mapper;
        this.title = builder.title;
        this.version = builder.version;
        this.nullable = Set.copyOf(builder.nullable);
        this.propertyRules = List.copyOf(builder.propertyRules);
        this.extensions = List.copyOf(builder.extensions);
    }

    /**
     * The description of the given route classes with the default options.
     *
     * @param routeClasses the route classes whose annotations index the operations
     * @param mapper       the mapper the API writes and reads with
     * @return the description
     */
    public static ApiDescription of(Collection<? extends Class<?>> routeClasses, JsonMapper mapper) {
        return builder(routeClasses, mapper).build();
    }

    /**
     * A builder for the description of the given route classes.
     *
     * @param routeClasses the route classes whose annotations index the operations
     * @param mapper       the mapper the API writes and reads with
     * @return the builder
     */
    public static Builder builder(Collection<? extends Class<?>> routeClasses, JsonMapper mapper) {
        return new Builder(routeClasses, mapper);
    }

    /**
     * Describes the operations as the mapper writes their types.
     *
     * @return the description as JSON text, ending with a newline
     * @throws IllegalStateException when two annotations describe one operation or two types share a name
     */
    public String render() {
        List<Operation> operations = operations(routeClasses);
        WireSchemas schemas = new WireSchemas(mapper, new WireNullness(nullable), propertyRules, extensions);
        Map<Operation, ObjectNode> described = new HashMap<>();
        for (Operation operation : operations) described.put(operation, responsesOf(operation, schemas));
        for (Operation operation : operations) readingOf(operation, schemas, described.get(operation));

        ObjectNode document = NODES.objectNode().put("openapi", "3.1.0");
        document.putObject("info").put("title", title).put("version", version);
        ObjectNode paths = document.putObject("paths");
        for (Operation operation : operations) {
            ObjectNode path = paths.has(operation.path())
                    ? (ObjectNode) paths.get(operation.path())
                    : paths.putObject(operation.path());
            path.set(operation.method().name().toLowerCase(Locale.ROOT), described.get(operation));
        }
        document.putObject("components").putObject("schemas").setAll(schemas.components());
        return WRITER.writerWithDefaultPrettyPrinter().writeValueAsString(document) + "\n";
    }

    /**
     * Writes the description, creating the directories it goes into.
     *
     * @param target the file to write
     * @throws IOException when the file cannot be written
     */
    public void write(Path target) throws IOException {
        Path parent = target.toAbsolutePath().getParent();
        if (parent != null) Files.createDirectories(parent);
        Files.writeString(target, render());
    }

    /**
     * Whether a committed description is what a generation writes now.
     *
     * @param committed the committed file
     * @return whether the file exists and holds exactly the description
     * @throws IOException when the file cannot be read
     */
    public boolean matches(Path committed) throws IOException {
        return Files.exists(committed) && Files.readString(committed).equals(render());
    }

    /**
     * Every operation the route classes describe, ordered by path and method, for a test that holds the
     * annotations against the application's router.
     *
     * @param routeClasses the route classes whose annotations index the operations
     * @return the operations
     * @throws IllegalStateException when two annotations describe one operation
     */
    public static List<Operation> operations(Collection<? extends Class<?>> routeClasses) {
        Map<String, Operation> byRoute = new TreeMap<>();
        List<String> duplicates = new ArrayList<>();
        for (Class<?> routes : routeClasses) {
            Stream.concat(Stream.of(routes.getDeclaredMethods()), Stream.of(routes.getDeclaredFields()))
                    .forEach(handler -> {
                        for (OpenApi annotation : annotationsOf(handler)) {
                            if (annotation.ignore()) continue;
                            for (HttpMethod method : annotation.methods()) {
                                var operation = new Operation(
                                        annotation.path(), method, annotation, locationOf(routes, handler));
                                Operation known = byRoute.putIfAbsent(operation.key(), operation);
                                if (known != null) {
                                    duplicates.add(method + " " + operation.path() + " in " + known.location() + " and "
                                            + operation.location());
                                }
                            }
                        }
                    });
        }
        if (!duplicates.isEmpty()) {
            throw new IllegalStateException("Operations described twice:\n  " + String.join("\n  ", duplicates));
        }
        return List.copyOf(byRoute.values());
    }

    private static List<OpenApi> annotationsOf(AccessibleObject handler) {
        List<OpenApi> annotations = new ArrayList<>(List.of(handler.getAnnotationsByType(OpenApi.class)));
        OpenApis container = handler.getAnnotation(OpenApis.class);
        if (container != null && annotations.isEmpty()) annotations.addAll(List.of(container.value()));
        return annotations;
    }

    private static String locationOf(Class<?> routes, AccessibleObject handler) {
        return routes.getSimpleName() + "." + ((Member) handler).getName();
    }

    private static ObjectNode responsesOf(Operation operation, WireSchemas schemas) {
        ObjectNode described = NODES.objectNode();
        OpenApi annotation = operation.annotation();
        if (isSet(annotation.summary())) described.put("summary", annotation.summary());
        if (annotation.tags().length > 0) {
            ArrayNode tags = described.putArray("tags");
            for (String tag : annotation.tags()) tags.add(tag);
        }
        ObjectNode responses = described.putObject("responses");
        List<OpenApiResponse> ordered = Stream.of(annotation.responses())
                .sorted(Comparator.comparing(OpenApiResponse::status))
                .toList();
        for (OpenApiResponse response : ordered) {
            ObjectNode entry = responses.putObject(response.status());
            entry.put(
                    "description",
                    isSet(response.description()) ? response.description() : reasonOf(response.status()));
            if (response.content().length > 0)
                entry.set("content", contentOf(response.content(), schemas, Direction.RESPONSE));
        }
        return described;
    }

    private static void readingOf(Operation operation, WireSchemas schemas, ObjectNode described) {
        OpenApi annotation = operation.annotation();
        ArrayNode parameters = NODES.arrayNode();
        for (OpenApiParam param : annotation.pathParams()) parameters.add(parameterOf(param, "path", true, schemas));
        for (OpenApiParam param : annotation.queryParams())
            parameters.add(parameterOf(param, "query", param.required(), schemas));
        if (!parameters.isEmpty()) described.set("parameters", parameters);
        var body = annotation.requestBody();
        if (body.content().length > 0) {
            ObjectNode requestBody = described.putObject("requestBody");
            if (body.required()) requestBody.put("required", true);
            requestBody.set("content", contentOf(body.content(), schemas, Direction.REQUEST));
        }
    }

    private static ObjectNode parameterOf(OpenApiParam param, String in, boolean required, WireSchemas schemas) {
        ObjectNode parameter = NODES.objectNode().put("name", param.name()).put("in", in);
        if (required) parameter.put("required", true);
        parameter.set("schema", schemas.schemaOf(param.type(), Direction.REQUEST));
        return parameter;
    }

    private static ObjectNode contentOf(OpenApiContent[] contents, WireSchemas schemas, Direction direction) {
        ObjectNode content = NODES.objectNode();
        for (OpenApiContent entry : contents) {
            if (entry.from() == NULL_CLASS.class) {
                content.putObject(entry.type()).putObject("schema").put("type", "string");
                continue;
            }
            String mimeType =
                    ContentType.AUTODETECT.equals(entry.mimeType()) ? detectedMimeType(entry.from()) : entry.mimeType();
            content.putObject(mimeType).set("schema", schemas.schemaOf(entry.from(), direction));
        }
        return content;
    }

    private static String detectedMimeType(Class<?> from) {
        if (from == String.class) return "text/plain";
        if (from == byte[].class) return "application/octet-stream";
        return ContentType.JSON;
    }

    private static String reasonOf(String status) {
        try {
            return HttpStatus.forStatus(Integer.parseInt(status)).getMessage();
        } catch (NumberFormatException e) {
            return status;
        }
    }

    private static boolean isSet(String value) {
        return !OpenApiAnnotationsKt.NULL_STRING.equals(value);
    }

    /** Options of a description. */
    public static final class Builder {
        private final List<Class<?>> routeClasses;
        private final JsonMapper mapper;
        private final Set<String> nullable = new LinkedHashSet<>(DEFAULT_NULLABLE);
        private final List<PropertyRule> propertyRules = new ArrayList<>();
        private final List<SchemaExtension> extensions = new ArrayList<>();
        private String title = "API";
        private String version = "1.0";

        private Builder(Collection<? extends Class<?>> routeClasses, JsonMapper mapper) {
            this.routeClasses = List.copyOf(routeClasses);
            this.mapper = mapper;
        }

        /**
         * Sets the title of the {@code info} block, {@code API} by default.
         *
         * @param title the title
         * @return this builder
         */
        public Builder title(String title) {
            this.title = title;
            return this;
        }

        /**
         * Sets the version of the {@code info} block, {@code 1.0} by default.
         *
         * @param version the version
         * @return this builder
         */
        public Builder version(String version) {
            this.version = version;
            return this;
        }

        /**
         * Adds an annotation that marks a property nullable, on top of {@link #DEFAULT_NULLABLE}.
         *
         * @param annotation the annotation
         * @return this builder
         * @throws IllegalArgumentException when the annotation is not retained at runtime, so it could never
         *                                  be seen
         */
        public Builder nullable(Class<? extends Annotation> annotation) {
            Retention retention = annotation.getAnnotation(Retention.class);
            if (retention == null || retention.value() != RetentionPolicy.RUNTIME) {
                throw new IllegalArgumentException(annotation.getName() + " is not retained at runtime");
            }
            nullable.add(annotation.getName());
            return this;
        }

        /**
         * Adds a rule that replaces the schema of a property. Rules are asked in the order they are added.
         *
         * @param rule the rule
         * @return this builder
         */
        public Builder property(PropertyRule rule) {
            propertyRules.add(rule);
            return this;
        }

        /**
         * Adds an extension that adds components once the types are described. Extensions run in the order
         * they are added.
         *
         * @param extension the extension
         * @return this builder
         */
        public Builder extension(SchemaExtension extension) {
            extensions.add(extension);
            return this;
        }

        /**
         * Builds the description.
         *
         * @return the description
         */
        public ApiDescription build() {
            return new ApiDescription(this);
        }
    }
}
