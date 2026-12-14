plugins {
    `java-library`
}

group = "org.assemblyengine"

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(25)
    }
}

// Error Prone loads these checks inside the compiler of every engine module, so the
// class files must be readable by the oldest compiler that runs them (Java 25).
dependencies {
    compileOnly(libs.errorprone.check.api)
    testImplementation(libs.errorprone.check.api)
    testImplementation(libs.errorprone.test.helpers)
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.launcher)
}

tasks.compileJava {
    options.compilerArgs.addAll(
        listOf("code", "parser", "tree", "util", "api").map { "--add-exports=jdk.compiler/com.sun.tools.javac.$it=ALL-UNNAMED" }
    )
}

tasks.test {
    useJUnitPlatform()
    // Error Prone's test helpers drive javac in process, which needs these modules opened.
    jvmArgs(
        listOf("api", "file", "main", "model", "parser", "processing", "tree", "util", "code", "comp")
            .map { "--add-exports=jdk.compiler/com.sun.tools.javac.$it=ALL-UNNAMED" } +
            listOf("code", "comp", "util", "parser", "tree", "file", "main", "jvm")
                .map { "--add-opens=jdk.compiler/com.sun.tools.javac.$it=ALL-UNNAMED" }
    )
}
