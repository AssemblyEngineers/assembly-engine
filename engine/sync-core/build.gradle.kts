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

// Fabric's server launcher sets this, and it can make ::1 the loopback address Java gives.
tasks.test { systemProperty("java.net.preferIPv6Addresses", "system") }
