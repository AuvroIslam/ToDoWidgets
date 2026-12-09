import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

/**
 * Upload-key credentials, kept out of the repository.
 *
 * Absent on a machine that has no key — a contributor, or CI that only ever builds debug — in
 * which case the release build still configures and simply comes out unsigned, rather than
 * failing at configuration time for everyone.
 */
val keystoreProperties = Properties().apply {
    val file = rootProject.file("keystore.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}
val hasUploadKey = keystoreProperties.getProperty("storeFile") != null

/**
 * Cloud sync settings, read straight out of `app/google-services.json` — the file the Firebase
 * console hands out — rather than through the google-services Gradle plugin, which would fail the
 * build for anyone without the file. No file: every value is empty, and the app builds and runs
 * as the local-only app, with no sign-in offered. See docs/SYNC_SETUP.md.
 */
class FirebaseValues(val apiKey: String, val appId: String, val projectId: String, val webClientId: String)

fun firebaseValuesFor(packageName: String): FirebaseValues {
    val file = file("google-services.json")
    if (!file.exists()) return FirebaseValues("", "", "", "")
    @Suppress("UNCHECKED_CAST")
    val json = groovy.json.JsonSlurper().parse(file) as Map<String, Any?>
    val project = json["project_info"] as? Map<String, Any?> ?: emptyMap()
    @Suppress("UNCHECKED_CAST")
    val clients = (json["client"] as? List<Map<String, Any?>>).orEmpty()
    fun pkg(c: Map<String, Any?>) =
        ((c["client_info"] as? Map<*, *>)?.get("android_client_info") as? Map<*, *>)?.get("package_name")
    // The debug build has its own package; fall back to the release entry if it is not registered.
    val client = clients.firstOrNull { pkg(it) == packageName }
        ?: clients.firstOrNull { pkg(it) == "com.auvro.todowidget" }
        ?: clients.firstOrNull()
        ?: return FirebaseValues("", "", "", "")
    val appId = (client["client_info"] as? Map<*, *>)?.get("mobilesdk_app_id") as? String ?: ""
    val apiKey = ((client["api_key"] as? List<*>)?.firstOrNull() as? Map<*, *>)?.get("current_key") as? String ?: ""
    // The *web* OAuth client (type 3) is what Google sign-in is asked for a token on behalf of.
    val webClients = clients.flatMap { c ->
        val direct = (c["oauth_client"] as? List<*>).orEmpty()
        val other = (((c["services"] as? Map<*, *>)?.get("appinvite_service") as? Map<*, *>)
            ?.get("other_platform_oauth_client") as? List<*>).orEmpty()
        direct + other
    }.mapNotNull { it as? Map<*, *> }
    val webClientId = webClients.firstOrNull { (it["client_type"] as? Number)?.toInt() == 3 }
        ?.get("client_id") as? String ?: ""
    return FirebaseValues(apiKey, appId, project["project_id"] as? String ?: "", webClientId)
}

fun com.android.build.api.dsl.ApplicationBuildType.firebaseFields(packageName: String) {
    val values = firebaseValuesFor(packageName)
    buildConfigField("String", "FIREBASE_API_KEY", "\"${values.apiKey}\"")
    buildConfigField("String", "FIREBASE_APP_ID", "\"${values.appId}\"")
    buildConfigField("String", "FIREBASE_PROJECT_ID", "\"${values.projectId}\"")
    buildConfigField("String", "GOOGLE_WEB_CLIENT_ID", "\"${values.webClientId}\"")
}

android {
    // The Kotlin package, and what every relative <activity android:name=".…"> resolves against.
    // Deliberately not the same as applicationId: the id is the app's permanent Play identity,
    // while this is just where the source lives, and renaming the source would be churn.
    namespace = "com.simpletodo"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.auvro.todowidget"
        minSdk = 26
        targetSdk = 36
        // Play refuses a second upload at the same code, so any build meant to replace what is
        // already up there has to move past it.
        versionCode = 9
        versionName = "1.3.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables { useSupportLibrary = true }
    }

    signingConfigs {
        if (hasUploadKey) {
            create("release") {
                storeFile = file(keystoreProperties.getProperty("storeFile"))
                storePassword = keystoreProperties.getProperty("storePassword")
                keyAlias = keystoreProperties.getProperty("keyAlias")
                keyPassword = keystoreProperties.getProperty("keyPassword")
                // v1 off: minSdk is 26, so every device this ships to verifies with v2/v3, and
                // the legacy JAR signature only adds weight and another thing to get wrong.
                enableV1Signing = false
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            if (hasUploadKey) signingConfig = signingConfigs.getByName("release")
            firebaseFields("com.auvro.todowidget")
        }
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
            firebaseFields("com.auvro.todowidget.debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.process)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.compose.ui.text.google.fonts)
    debugImplementation(libs.androidx.compose.ui.tooling)

    implementation(libs.androidx.glance.appwidget)
    implementation(libs.androidx.glance.material3)
    // Glance already runs on WorkManager; the widget also uses it directly to put a just-ticked
    // task away a few seconds after the tap. See WidgetLinger.
    implementation(libs.androidx.work.runtime.ktx)

    implementation(libs.androidx.datastore)
    // The widgets' per-instance state (pending delete, show-completed) is a Preferences DataStore,
    // which Glance happens to pull in as well. Declared here because the widget code imports it
    // directly, rather than relying on Glance's transitive copy staying put.
    implementation(libs.androidx.datastore.preferences)

    // Optional sign-in and sync with the PC app. Inert unless the user signs in; see CloudConfig.
    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.auth)
    implementation(libs.firebase.firestore)
    implementation(libs.androidx.credentials)
    implementation(libs.androidx.credentials.play.services)
    implementation(libs.googleid)
    implementation(libs.kotlinx.coroutines.play.services)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    // android.jar ships org.json as stubs for local unit tests; this is the real one, tests only.
    testImplementation("org.json:json:20240303")

    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.kotlinx.coroutines.test)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}
