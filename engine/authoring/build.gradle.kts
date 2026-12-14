plugins {
    id("assembly.java")
    `java-test-fixtures`
}

dependencies {
    // The worker's results name the engine's findings and components, the authoring API's
    // declarations and canonical JSON values, so a caller sees those modules too.
    api(project(":engine"))
    api(project(":authoring-api"))
    api(project(":canonical-json"))
    implementation(project(":extension-api"))
}
