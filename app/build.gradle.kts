plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.walltrace.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.walltrace.app"
        minSdk = 28
        targetSdk = 36
        versionCode = 1
        versionName = "0.1-mvp"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
    implementation("com.google.ar:core:1.57.0")
    testImplementation("junit:junit:4.13.2")
}
