import java.io.File
import java.util.Properties

plugins {
    id("com.android.application")
    // The Flutter Gradle Plugin must be applied after the Android plugin.
    id("dev.flutter.flutter-gradle-plugin")
}

val signingPropertiesPath = providers.environmentVariable("DISCONNECT_SIGNING_PROPERTIES").orNull
val signingPropertiesFile = signingPropertiesPath?.let { File(it).canonicalFile }
val signingProperties = Properties()
if (signingPropertiesFile != null) {
    val repositoryRoot = rootProject.projectDir.parentFile.canonicalFile.toPath()
    require(signingPropertiesFile.isFile) {
        "DISCONNECT_SIGNING_PROPERTIES does not point to a readable properties file"
    }
    require(!signingPropertiesFile.toPath().startsWith(repositoryRoot)) {
        "Release signing properties must be stored outside the repository"
    }
    signingPropertiesFile.inputStream().use(signingProperties::load)
}

val releaseStorePath = signingProperties.getProperty("storeFile")
val releaseSigningConfigured = signingPropertiesFile != null
if (releaseSigningConfigured) {
    require(!releaseStorePath.isNullOrBlank() && File(releaseStorePath).isAbsolute) {
        "The release signing properties must provide an absolute storeFile path"
    }
    val repositoryRoot = rootProject.projectDir.parentFile.canonicalFile.toPath()
    require(!File(releaseStorePath).canonicalFile.toPath().startsWith(repositoryRoot)) {
        "The release keystore must be stored outside the repository"
    }
    listOf("storePassword", "keyAlias", "keyPassword").forEach { key ->
        require(!signingProperties.getProperty(key).isNullOrBlank()) {
            "The release signing properties are missing $key"
        }
    }
}

android {
    namespace = "com.antigravity.focusblocker.focus_blocker"
    compileSdk = flutter.compileSdkVersion
    ndkVersion = flutter.ndkVersion

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    defaultConfig {
        // TODO: Specify your own unique Application ID (https://developer.android.com/studio/build/application-id.html).
        applicationId = "com.antigravity.focusblocker.focus_blocker"
        // You can update the following values to match your application needs.
        // For more information, see: https://flutter.dev/to/review-gradle-config.
        minSdk = flutter.minSdkVersion
        targetSdk = flutter.targetSdkVersion
        versionCode = flutter.versionCode
        versionName = flutter.versionName
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    if (releaseSigningConfigured) {
        signingConfigs.create("release") {
            storeFile = File(releaseStorePath!!)
            storePassword = signingProperties.getProperty("storePassword")
            keyAlias = signingProperties.getProperty("keyAlias")
            keyPassword = signingProperties.getProperty("keyPassword")
        }
    }

    buildTypes {
        release {
            if (releaseSigningConfigured) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }
}

gradle.taskGraph.whenReady {
    val packagingTasks = setOf("assembleRelease", "bundleRelease", "packageRelease")
    if (!releaseSigningConfigured && allTasks.any { it.name in packagingTasks }) {
        throw GradleException(
            "Release signing is not configured. Set DISCONNECT_SIGNING_PROPERTIES " +
                "to an external signing properties file.",
        )
    }
}

dependencies {
    implementation("androidx.core:core:1.12.0")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
}

flutter {
    source = "../.."
}
