plugins {
    id("assembly.java")
}

assembly {
    javaLevel = 17
}

dependencies {
    api(project(":sync-protocol"))
    implementation(project(":canonical-json"))
    testImplementation(testFixtures(project(":sync-protocol")))
}
