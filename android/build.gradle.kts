buildscript {
    repositories {
        google()
        mavenCentral()
    }
    dependencies {
        // AGP 9.1's built-in Kotlin defaults to 2.2.10. Pin KGP to
        // 2.4.21 to match Kotlin 2.4.21 artifacts resolved by app dependencies.
        classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.4.21")
    }
}

plugins {
    id("com.android.application") version "9.1.1" apply false
    id("com.google.gms.google-services") version "4.4.2" apply false
}
