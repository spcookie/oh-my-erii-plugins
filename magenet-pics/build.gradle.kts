plugins {
    id("uesugi.erii-plugin")
}

version = "1.0.0"

dependencies {
    testImplementation(kotlin("test-junit"))
    testImplementation("uesugi:erii-spi-core:1.0.0")
    testImplementation("uesugi:erii-spi-annotation:1.0.0")
    testImplementation("uesugi:erii-common:1.0.0")
    testImplementation("uesugi:onebot-sdk:1.0.0")
    testImplementation("org.pf4j:pf4j:3.15.0")
    testImplementation("io.github.oshai:kotlin-logging-jvm:8.0.02")
    testImplementation("io.ktor:ktor-server-test-host:3.3.2")
    testImplementation("io.ktor:ktor-client-mock:3.3.2")
    testImplementation("io.ktor:ktor-client-content-negotiation:3.3.2")
    testImplementation("io.ktor:ktor-serialization-jackson:3.3.2")
}

tasks.test {
    classpath += sourceSets["main"].compileClasspath
}
