plugins {
    id("uesugi.erii-plugin")
}

version = "1.0.0"

dependencies {
    implementation("org.thymeleaf:thymeleaf:3.1.3.RELEASE")
    implementation("ch.qos.logback:logback-classic:1.4.14")
    testImplementation("com.typesafe:config:1.4.0")
    testImplementation("org.jetbrains.kotlin:kotlin-test-junit:2.3.20")
}

tasks.test {
    classpath += sourceSets["main"].compileClasspath
}
