pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        // ffmpeg-kit was retired from Maven Central (2025). Use a maintained mirror/fork.
        // e.g. the community fork hosted on JitPack — see README-ANDROID.md.
        maven { url = uri("https://jitpack.io") }
    }
}
rootProject.name = "PocketStream"
include(":app")
