import com.diffplug.gradle.spotless.JavaExtension
import com.diffplug.gradle.spotless.SpotlessExtension

plugins {
    id("assembly.repository")
}

// Module source sets use assembly.java. Keep the included builds, tools and
// independently compiled extension fixtures under the same formatter.
apply(plugin = "com.diffplug.spotless")
configure<SpotlessExtension> {
    val codePoints = "conformance/fixtures/components/reach-code-point-order/**/Entry.java"
    val formatter = libs.versions.googleJavaFormat.get()
    java {
        target(
            "build-logic/src/**/*.java",
            "gate-checks/src/**/*.java",
            "tools/**/*.java",
            "conformance/**/*.java",
        )
        targetExclude(codePoints)
        googleJavaFormat(formatter)
        endWithNewline()
    }
    format("codePointJava", JavaExtension::class.java) {
        target(codePoints)
        // The ordering fixture requires a non-BMP class name. Google Java Format
        // splits the identifier's UTF-16 pair, so round-trip it during formatting.
        val deseret = "class 𐐀"
        val marker = "class CodePointFixtureU10400"
        replace("Protect the supplementary identifier", deseret, marker)
        googleJavaFormat(formatter)
        replace("Restore the supplementary identifier", marker, deseret)
        endWithNewline()
    }
}

apply(from = "gradle/java-quality.gradle")
