plugins {
    id("assembly.java")
    `java-test-fixtures`
}

assembly {
    javaLevel = 17
}

dependencies {
    implementation(project(":canonical-json"))
}
