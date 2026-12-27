plugins {
    id("com.android.application") version "9.1.1" apply false
    // AGP 9 has built-in Kotlin; org.jetbrains.kotlin.android is no longer applied.
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.20" apply false
}
