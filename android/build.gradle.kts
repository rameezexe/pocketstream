// Root build file. Versions live here; the app module applies the plugins.
plugins {
    id("com.android.application") version "8.5.2" apply false
    id("org.jetbrains.kotlin.android") version "2.0.0" apply false
    // Compose compiler is a Kotlin plugin as of Kotlin 2.0 (version tracks Kotlin).
    id("org.jetbrains.kotlin.plugin.compose") version "2.0.0" apply false
}
