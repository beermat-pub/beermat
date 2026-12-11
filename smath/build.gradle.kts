// SMath Studio `.sm` import (docs/smath.md). No UI dependencies.

plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    jvmToolchain(21)
}

dependencies {
    api(project(":engine"))
    testImplementation(project(":format"))
    testImplementation(kotlin("test"))
}

tasks.test {
    useJUnitPlatform()
    // The local-only test reads the private samples folder at the repository root (samples/smath).
    workingDir = rootDir
    // Symbolic statements in imported sheets go to the bundled SymPy, as in the app.
    dependsOn(":symbolic:preparePython")
    systemProperty("beermat.python", rootDir.resolve("symbolic/build/app-resources/common/python").path)
}
