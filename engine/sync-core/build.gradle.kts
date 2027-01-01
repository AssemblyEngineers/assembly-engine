plugins {
    id("assembly.java")
}

assembly {
    javaLevel = 17
}

dependencies {
    api(project(":sync-protocol"))
    implementation(project(":canonical-json"))
    // The game brings its own, older SLF4J, and the mod must neither carry one nor ask for a newer
    // one. The core may therefore call only what that older version has.
    compileOnly(libs.slf4j.api)
    testImplementation(libs.slf4j.api)
    testImplementation(testFixtures(project(":sync-protocol")))
}

// Fabric's server launcher sets this, and it can make ::1 the loopback address Java gives.
tasks.test { systemProperty("java.net.preferIPv6Addresses", "system") }
