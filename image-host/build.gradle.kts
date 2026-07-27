plugins {
    id("uesugi.erii-plugin")
}

version = "1.0.0"

dependencies {
    implementation("net.coobird:thumbnailator:0.4.20")
    testImplementation("com.typesafe:config:1.4.0")
    testImplementation(kotlin("test"))
}

tasks.test {
    classpath += sourceSets["main"].compileClasspath
}
