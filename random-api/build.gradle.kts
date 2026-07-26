plugins {
    id("uesugi.erii-plugin")
}

version = "1.0.0"

dependencies {
    implementation("com.jayway.jsonpath:json-path:2.9.0") {
        exclude(group = "org.slf4j", module = "slf4j-api")
    }
    testImplementation("com.typesafe:config:1.4.0")
    testImplementation("org.jetbrains.kotlin:kotlin-test-junit:2.3.20")
    testImplementation("io.ktor:ktor-client-mock:3.3.2")
}

tasks.test {
    classpath += sourceSets["main"].compileClasspath
}
