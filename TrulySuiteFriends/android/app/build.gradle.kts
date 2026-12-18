plugins {
    id("com.android.application")
    // The Flutter Gradle Plugin must be applied after the Android and Kotlin Gradle plugins.
    id("dev.flutter.flutter-gradle-plugin")
}

// Push (truly_notifications) needs this app's google-services.json, from the
// Firebase console for com.trulysuite.friends in the server's Firebase
// project (the one serverws's FCM service account sends from). Without it
// the app builds and runs all the same, with no push: chats come in while
// the app is open.
// Where to find it: Firebase project "unified-hub-4ba13" (number
// 512794383163, named after the old All In One app; it is the live one;
// sign in as trevor@trevorcroft.com, the Google account that owns it),
// https://console.firebase.google.com/project/unified-hub-4ba13/settings/general/android:com.trulysuite.friends
// (Project settings > General > Your apps > Android > com.trulysuite.friends,
// Truly One's id from its old name, > "google-services.json" to download it
// again). The file is git-ignored; it lives only here, as
// android/app/google-services.json.
if (file("google-services.json").exists()) {
    apply(plugin = "com.google.gms.google-services")
}

// Truly Suite Friends (the user asked, 2026-10-22): our flagship, with a
// Truly Suite ID: Truly chat, Friends In Common, Broadcast, Contacts and the
// Camera. NO SMS AND NO PHONE, so Google Play accepts it: none of its
// packages brings an SMS, call-log or phone permission.
android {
    namespace = "com.trulysuite.friends"
    compileSdk = 37
    ndkVersion = flutter.ndkVersion

    // Truly One's own Android code (MainActivity, the call service, the push
    // receiver, the native notifications, the share shortcuts) and their
    // drawables and shortcuts.xml are truly_one's, shared with Truly Suite
    // Chat (2026-11-22): one copy, compiled into each app. Both apps keep
    // the namespace com.trulysuite.friends for it (their R class and
    // ".MainActivity"); the application ids differ.
    sourceSets.getByName("main") {
        java.srcDir("../../../packages/truly_one/android_app/src/main/kotlin")
        res.srcDir("../../../packages/truly_one/android_app/src/main/res")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        // flutter_local_notifications (truly_notifications) uses Java 8+
        // time APIs on older Androids.
        isCoreLibraryDesugaringEnabled = true
    }

    defaultConfig {
        applicationId = "com.trulysuite.friends"
        // Only the ABIs asked for (--target-platform), as All In One.
        val abiOf = mapOf(
            "android-arm" to "armeabi-v7a",
            "android-arm64" to "arm64-v8a",
            "android-x64" to "x86_64",
        )
        val askedAbis = (project.findProperty("target-platform") as String?)
            ?.split(",")?.mapNotNull { abiOf[it.trim()] }.orEmpty()
        if (askedAbis.isNotEmpty()) {
            ndk {
                abiFilters.clear()
                abiFilters += askedAbis
            }
        }
        // Android 7 and up, as All In One.
        minSdk = maxOf(flutter.minSdkVersion, 24)
        targetSdk = flutter.targetSdkVersion
        versionCode = flutter.versionCode
        versionName = flutter.versionName
    }

    // The Truly release key (the user asked, 2026-11-01: Truly One was on the
    // debug key, a well-known key, and Google Play takes none signed with
    // it): one keystore for every Truly app, kept outside the repo, named by
    // the user's environment (TRULY_KEYSTORE_PATH, TRULY_KEYSTORE_PASSWORD,
    // TRULY_KEY_ALIAS, TRULY_KEY_PASSWORD, which defaults to the store's).
    // No signature permission is shared with the other Truly apps (see
    // AndroidManifest.xml), so a key of its own never stops it installing
    // beside them. Phones with the debug-key build uninstall it first.
    val releaseStore = System.getenv("TRULY_KEYSTORE_PATH")
        ?.takeIf { it.isNotBlank() && file(it).exists() }
    signingConfigs {
        if (releaseStore != null) {
            create("release") {
                storeFile = file(releaseStore)
                storePassword = System.getenv("TRULY_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("TRULY_KEY_ALIAS") ?: "truly"
                keyPassword = System.getenv("TRULY_KEY_PASSWORD")
                    ?: System.getenv("TRULY_KEYSTORE_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            signingConfig = if (releaseStore != null) {
                signingConfigs.getByName("release")
            } else {
                // A release build never goes out on the debug key: it stops.
                // Debug builds and flutter run still go.
                gradle.taskGraph.whenReady {
                    if (allTasks.any { it.name.contains("Release") }) {
                        throw GradleException("TRULY_KEYSTORE_PATH is not set (or its file is missing): no release build on the debug key.")
                    }
                }
                signingConfigs.getByName("debug")
            }
            // No R8 shrinking: shared_preferences_android is called from
            // Dart over JNI by name, and shrinking broke it in the Home
            // Screen (2026-10-20).
            isMinifyEnabled = false
            isShrinkResources = false
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17
    }
}

dependencies {
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.5")
    // Sharing shortcuts in Android's share sheet (MainActivity's
    // ShareShortcuts; the user asked, 2026-10-28): ShortcutManagerCompat,
    // Person, IconCompat. The plugins already bring this version.
    implementation("androidx.core:core:1.17.0")
}

flutter {
    source = "../.."
}
