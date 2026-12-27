plugins {
    id("aether.java-conventions")
    id("aether.publishing-conventions")
}

description = "OpenAPI description of a Javalin API, built from its route annotations and its Jackson mapper"

dependencies {
    api(libs.javalin)
    api(libs.javalin.openapi.specification)
    api(libs.jackson.databind)
    api(libs.jspecify)
}

tasks.jar {
    manifest { attributes("Automatic-Module-Name" to "dev.chojo.aether.apispec") }
}
