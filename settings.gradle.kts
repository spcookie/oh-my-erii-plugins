pluginManagement {
    repositories {
        mavenLocal()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositories {
        mavenLocal()
        mavenCentral()
    }
}
rootProject.name = "oh-my-erii-plugins"

include("animal")
include("chat-heatmap")
include("net-ease-music")
include("qq-face")
include("rollpig")
include("chat")
include("magenet-pics")
include("random-api")
include("image-host")
include("zine")
include("near-word")