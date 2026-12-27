---
title: API description
sidebar_position: 9
---

# API description

The `api-spec` module writes the OpenAPI 3.1 description of a Javalin API. The operations come from the
`@OpenApi` annotations on your route classes, the schemas from the Jackson mapper your API writes and reads with.
A frontend then generates its TypeScript types from that description.

The schemas follow what the mapper does, not what the source looks like: property names, ignored accessors,
`@JsonInclude`, `@JsonValue`, `@JsonUnwrapped` and type ids are described as Jackson applies them. Javalin's
annotation processor reads the source instead, so it misses those and cannot see jspecify's `@Nullable`.

The module is a build tool, so add it to your tests only. It is not part of the `aether` artifact, and its Javadoc
is not in the combined Javadoc of the other modules: it ships in the artifact's own javadoc jar, which
[javadoc.io](https://javadoc.io/doc/dev.chojo.aether/api-spec) shows.

```kotlin
testImplementation("dev.chojo.aether:api-spec:2.2.0")
```

You still annotate routes with `io.javalin.openapi.OpenApi`. The annotation processor and the OpenAPI plugin are
not needed for the description.

## Write the description

Pass the route classes and your mapper. Use the same mapper the API is configured with, or the description
shows other names and other required fields than the API sends.

```java
public final class ApiDescriptionWriter {
    public static void main(String[] args) throws IOException {
        description().write(Path.of("src/main/resources/api/openapi.json"));
    }

    static ApiDescription description() {
        return ApiDescription.builder(List.of(GuildRoutes.class, TagRoutes.class), ApiMapper.create())
                .title("My bot API")
                .build();
    }
}
```

Commit the file, and check in a test that it is still what a generation writes:

```java
@Test
void committedDescriptionIsCurrent() throws IOException {
    assertTrue(
            ApiDescriptionWriter.description().matches(Path.of("src/main/resources/api/openapi.json")),
            "The API description is out of date; run the writer and commit the result.");
}
```

A Gradle task runs the writer from the test classpath:

```kotlin
tasks.register<JavaExec>("generateApiSpec") {
    dependsOn("compileTestJava")
    mainClass = "com.example.api.ApiDescriptionWriter"
    classpath = sourceSets.test.get().runtimeClasspath
}
```

## What the schemas show

- A reference property is required and never null, unless it is marked nullable. A primitive is always there.
- A nullable property is `null` or its type. If the mapper leaves it out when it is null, it is optional instead.
- A type only ever read from a request has every property optional, because the mapper reads a missing property
  as null or the primitive default. A nullable request property also takes an explicit null.
- A type that is both sent and read is described as it is sent.
- A hierarchy with a type id is a union with a discriminator. A sealed hierarchy without one is a plain union.
- Dates and durations are named aliases such as `Instant`, so a field shows what it holds.
- Components are named after the simple name of their type. Two types with one name fail the generation, and the
  error lists every such pair.
- An operation described by two annotations fails the generation. `ignore = true` leaves an operation out.

## Nullable annotations

A property is nullable when its declaration or its type carries one of these annotations, matched by class name:
`org.jspecify.annotations.Nullable`, `jakarta.annotation.Nullable` and `javax.annotation.Nullable`. For a record
that is the component; for any other type the getter, the field or the constructor parameter.

Add your own with `nullable(...)`. Only annotations retained at runtime can be seen, so an annotation with another
retention is refused. JetBrains' `@Nullable` is one of those.

## Rules and extensions

A `PropertyRule` replaces the schema of a property your mapper writes in its own way. The first rule that returns a
schema wins; whether the property is nullable still applies on top, to a copy, so a rule may return one
shared node.

```java
PropertyRule publicIds = property -> property.name().endsWith("Id") && property.type().getRawClass() == int.class
        ? JsonNodeFactory.instance.objectNode().put("type", "string").put("format", "uuid")
        : null;
```

A `SchemaExtension` adds components once every type is described. Its `SchemaContext` shows the described enums,
whether a type has its component, and describes further types:

```java
SchemaExtension byType = context -> {
    if (!context.describes(Setting.class)) return;
    context.addComponent("SettingByType", SettingType.class, () -> {
        ObjectNode object = context.mapper().createObjectNode().put("type", "object");
        ObjectNode properties = object.putObject("properties");
        for (SettingType type : SettingType.values()) {
            properties.set(type.name(), context.schemaOf(type.settingClass()));
        }
        return object;
    });
};

ApiDescription.builder(routes, mapper).property(publicIds).extension(byType).build();
```

## Check the annotations against the router

`ApiDescription.operations(routeClasses)` lists every described operation with the handler that carries it. A test
can hold that list against the routes your app registers, so no route goes undescribed and no annotation describes a
route that does not exist.

## Frontend types

The [rainbow-ui](https://github.com/rainbowdashlabs/rainbow-ui) lint preset turns the committed description into
TypeScript types and fails the lint when they are out of date.
