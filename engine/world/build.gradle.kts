plugins {
    id("assembly.java")
}

dependencies {
    implementation(project(":extension-api"))
    implementation(project(":sync-protocol"))
    implementation(project(":canonical-json"))
    testImplementation(testFixtures(project(":sync-protocol")))
}
