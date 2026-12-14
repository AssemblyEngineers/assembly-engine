plugins {
    id("assembly.java")
}

dependencies {
    implementation(project(":engine"))
    implementation(project(":canonical-json"))
}
