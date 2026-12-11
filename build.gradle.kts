plugins {
    id("com.android.application") version "9.5.3" apply false
    // AGP 9.0 起内置 Kotlin 支持，不再需要 org.jetbrains.kotlin.android
    id("org.jetbrains.kotlin.plugin.compose") version "2.5.0" apply false
}
