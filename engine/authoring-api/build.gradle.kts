plugins {
    id("assembly.java")
}

version = "0.2.10"
description = "Assembly Engine authoring API for component tools and solvers"
apply(from = rootProject.file("gradle/api-publication.gradle"))
tasks.jar { archiveVersion.set("") }

dependencies {
    // A part built against the authoring API sees the extension API's types without requiring it
    // again, so the dependency is part of this module's API.
    api(project(":extension-api"))
}

// The kernel package is exported only to its worker, which depends on this API and cannot be on
// its compile module path. Keep that qualified boundary without javac's absent-target warning.
// Add the exception after the convention's -Xlint:all, for this module's main compile only.
afterEvaluate {
    tasks.named<JavaCompile>("compileJava") {
        options.compilerArgs.add("-Xlint:-module")
    }
}
