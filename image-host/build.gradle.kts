plugins {
    id("uesugi.erii-plugin")
}

version = "1.0.0"

dependencies {
    implementation("net.coobird:thumbnailator:0.4.20")
    testImplementation("com.typesafe:config:1.4.0")
    testImplementation("com.h2database:h2:2.3.232")
    testImplementation("org.jetbrains.exposed:exposed-core:1.3.0")
    testImplementation("org.jetbrains.exposed:exposed-jdbc:1.3.0")
    testImplementation("org.jetbrains.exposed:exposed-kotlin-datetime:1.3.0")
    testImplementation(kotlin("test"))
}

tasks.test {
    classpath += sourceSets["main"].compileClasspath
}
