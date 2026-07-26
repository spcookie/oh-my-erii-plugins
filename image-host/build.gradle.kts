plugins {
    id("uesugi.erii-plugin")
}

version = "1.0.0"

dependencies {
    testImplementation("com.typesafe:config:1.4.0")
    testImplementation(kotlin("test"))
}

tasks.test {
    classpath += sourceSets["main"].compileClasspath
}
