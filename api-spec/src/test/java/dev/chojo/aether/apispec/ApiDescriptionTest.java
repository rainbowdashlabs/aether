/*
 *     SPDX-License-Identifier: LGPL-3.0-or-later
 *
 *     Copyright (C) RainbowDashLabs and Contributor
 */

package dev.chojo.aether.apispec;

import io.javalin.openapi.HttpMethod;
import io.javalin.openapi.OpenApi;
import io.javalin.openapi.OpenApiContent;
import io.javalin.openapi.OpenApiParam;
import io.javalin.openapi.OpenApiRequestBody;
import io.javalin.openapi.OpenApiResponse;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ApiDescriptionTest {

    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    record Note(int id, String text) {}

    record NoteRequest(String text) {}

    static final class NoteRoutes {
        @OpenApi(
                path = "/api/v1/notes/{id}",
                methods = HttpMethod.PUT,
                summary = "Change a note",
                tags = {"Notes"},
                pathParams = @OpenApiParam(name = "id", type = Integer.class, required = true),
                queryParams = @OpenApiParam(name = "draft", type = Boolean.class),
                requestBody = @OpenApiRequestBody(content = @OpenApiContent(from = NoteRequest.class)),
                responses = {
                    @OpenApiResponse(status = "200", content = @OpenApiContent(from = Note.class)),
                    @OpenApiResponse(status = "404")
                })
        private void change() {}

        @OpenApi(
                path = "/api/v1/notes",
                methods = HttpMethod.GET,
                responses = {
                    @OpenApiResponse(status = "200", content = @OpenApiContent(from = Note[].class)),
                    @OpenApiResponse(status = "204", content = @OpenApiContent(from = String.class))
                })
        private void list() {}

        @OpenApi(path = "/api/v1/notes/feed", methods = HttpMethod.GET, ignore = true)
        private void ignored() {}
    }

    record Draft(String text, @Nullable String hint, int tagId) {}

    static final class DraftRoutes {
        @OpenApi(
                path = "/a/drafts",
                methods = HttpMethod.PUT,
                requestBody = @OpenApiRequestBody(content = @OpenApiContent(from = Draft.class)))
        private void save() {}

        @OpenApi(
                path = "/b/drafts",
                methods = HttpMethod.GET,
                responses = @OpenApiResponse(status = "200", content = @OpenApiContent(from = Draft.class)))
        private void load() {}
    }

    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.RECORD_COMPONENT)
    @interface Optional {}

    record Hinted(@Optional String hint, String text) {}

    static final class HintedRoutes {
        @OpenApi(
                path = "/hinted",
                methods = HttpMethod.GET,
                responses = @OpenApiResponse(status = "200", content = @OpenApiContent(from = Hinted.class)))
        private void hinted() {}
    }

    static final class ExtraRoutes {
        @OpenApi(path = "/api/v1/extra", methods = HttpMethod.GET)
        private void extra() {}
    }

    static final class OtherNoteRoutes {
        @OpenApi(path = "/api/v1/notes", methods = HttpMethod.GET)
        private void listAgain() {}
    }

    @Test
    void aWrittenDescriptionMatchesUntilARouteChanges(@TempDir Path directory) throws IOException {
        Path target = directory.resolve("api/openapi.json");
        ApiDescription.of(List.of(NoteRoutes.class), MAPPER).write(target);

        assertTrue(ApiDescription.of(List.of(NoteRoutes.class), MAPPER).matches(target));
        assertFalse(ApiDescription.of(List.of(NoteRoutes.class, ExtraRoutes.class), MAPPER)
                .matches(target));
        assertFalse(ApiDescription.of(List.of(NoteRoutes.class), MAPPER).matches(directory.resolve("missing")));
        assertTrue(Files.readString(target).endsWith("}\n"));
    }

    @Test
    void aTypeReadByAnEarlierOperationIsDescribedAsALaterOneSendsIt() {
        JsonNode draft = document(DraftRoutes.class).at("/components/schemas/Draft");

        assertEquals(3, draft.get("required").size());
    }

    @Test
    void theBuilderHooksShapeTheRenderedDescription() {
        PropertyRule first = property -> property.name().equals("tagId")
                ? MAPPER.createObjectNode().put("type", "string").put("format", "uuid")
                : null;
        PropertyRule second = property ->
                property.name().endsWith("Id") ? MAPPER.createObjectNode().put("type", "string") : null;
        SchemaExtension marker = context -> context.addComponent(
                "Marker",
                ApiDescriptionTest.class,
                () -> MAPPER.createObjectNode().put("type", "boolean"));
        JsonNode document =
                MAPPER.readTree(ApiDescription.builder(List.of(DraftRoutes.class, HintedRoutes.class), MAPPER)
                        .nullable(Optional.class)
                        .property(first)
                        .property(second)
                        .extension(marker)
                        .build()
                        .render());

        assertEquals(
                "uuid",
                document.at("/components/schemas/Draft/properties/tagId/format").asString());
        assertEquals(
                "[\"string\",\"null\"]",
                document.at("/components/schemas/Hinted/properties/hint/type").toString());
        assertEquals("boolean", document.at("/components/schemas/Marker/type").asString());
    }

    @Test
    void theInfoBlockCarriesTitleAndVersion() {
        JsonNode document = MAPPER.readTree(ApiDescription.builder(List.of(NoteRoutes.class), MAPPER)
                .title("Notes API")
                .version("2.0")
                .build()
                .render());

        assertEquals("Notes API", document.at("/info/title").asString());
        assertEquals("2.0", document.at("/info/version").asString());
        assertEquals("API", document(NoteRoutes.class).at("/info/title").asString());
    }

    @Test
    void operationsAreListedWithTheHandlerCarryingThem() {
        List<Operation> operations = ApiDescription.operations(List.of(NoteRoutes.class));

        assertEquals(
                List.of("GET /api/v1/notes NoteRoutes.list", "PUT /api/v1/notes/{id} NoteRoutes.change"),
                operations.stream()
                        .map(operation -> operation.method() + " " + operation.path() + " " + operation.location())
                        .toList());
    }

    @Test
    void anOperationCarriesItsParametersBodyAndResponses() {
        JsonNode operation = document(NoteRoutes.class)
                .get("paths")
                .get("/api/v1/notes/{id}")
                .get("put");

        assertEquals("Change a note", operation.get("summary").asString());
        assertEquals("path", operation.get("parameters").get(0).get("in").asString());
        assertTrue(operation.get("parameters").get(0).get("required").asBoolean());
        assertFalse(operation.get("parameters").get(1).has("required"));
        assertEquals(
                "#/components/schemas/NoteRequest",
                operation
                        .at("/requestBody/content/application~1json/schema/$ref")
                        .asString());
        assertEquals(
                "#/components/schemas/Note",
                operation
                        .at("/responses/200/content/application~1json/schema/$ref")
                        .asString());
        assertEquals("Not Found", operation.at("/responses/404/description").asString());
    }

    @Test
    void responsesAreDescribedBeforeRequestsAndIgnoredOperationsLeftOut() {
        JsonNode document = document(NoteRoutes.class);

        assertEquals(
                "array",
                document.at("/paths/~1api~1v1~1notes/get/responses/200/content/application~1json/schema/type")
                        .asString());
        assertTrue(
                document.at("/paths/~1api~1v1~1notes/get/responses/204/content").has("text/plain"));
        assertFalse(document.get("paths").has("/api/v1/notes/feed"));
        assertEquals(2, document.at("/components/schemas/Note/required").size());
        assertFalse(document.at("/components/schemas/NoteRequest").has("required"));
    }

    @Test
    void anOperationDescribedTwiceFailsTheGeneration() {
        var failure = assertThrows(
                IllegalStateException.class,
                () -> ApiDescription.of(List.of(NoteRoutes.class, OtherNoteRoutes.class), MAPPER)
                        .render());

        assertTrue(failure.getMessage().contains("GET /api/v1/notes"), failure.getMessage());
    }

    private static JsonNode document(Class<?> routes) {
        return MAPPER.readTree(ApiDescription.of(List.of(routes), MAPPER).render());
    }
}
