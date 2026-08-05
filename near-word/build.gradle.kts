plugins {
    id("uesugi.erii-plugin")
}

version = "1.0.0"

dependencies {
    testImplementation(kotlin("test"))
}

tasks.test {
    classpath += sourceSets["main"].compileClasspath
}
