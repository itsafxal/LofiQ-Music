import java.util.Properties
import java.io.FileInputStream

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt.android)
    alias(libs.plugins.google.services)
}

val localProperties = Properties()
val localPropertiesFile = rootProject.file("local.properties")
if (localPropertiesFile.exists()) {
    FileInputStream(localPropertiesFile).use { localProperties.load(it) }
}
val lastFmApiKey: String = localProperties.getProperty("LASTFM_API_KEY") ?: System.getenv("LASTFM_API_KEY") ?: ""
val lastFmApiSecret: String = localProperties.getProperty("LASTFM_API_SECRET") ?: System.getenv("LASTFM_API_SECRET") ?: ""

android {
    namespace = "com.lofiq"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.sargamify.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 80
        versionName = "2.0.5"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        multiDexEnabled = true
        buildConfigField("String", "LASTFM_API_KEY", "\"$lastFmApiKey\"")
        buildConfigField("String", "LASTFM_API_SECRET", "\"$lastFmApiSecret\"")
        vectorDrawables {
            useSupportLibrary = true
        }
    }

    flavorDimensions += "platform"
    productFlavors {
        create("mobile") {
            dimension = "platform"
            isDefault = true
            versionCode = 80
            versionName = "2.0.5"
            buildConfigField("boolean", "IS_TV_FLAVOR", "false")
            buildConfigField("String", "UPDATE_CHANNEL", "\"android\"")
        }
        create("tv") {
            dimension = "platform"
            versionCode = 100
            versionName = "1.0.0"
            buildConfigField("boolean", "IS_TV_FLAVOR", "true")
            buildConfigField("String", "UPDATE_CHANNEL", "\"tv\"")
        }
    }

    signingConfigs {
        create("release") {
            val keystorePath = System.getenv("RELEASE_KEYSTORE_PATH") ?: localProperties.getProperty("RELEASE_KEYSTORE_PATH")
            val keystorePassword = System.getenv("RELEASE_KEYSTORE_PASSWORD") ?: localProperties.getProperty("RELEASE_KEYSTORE_PASSWORD")
            val keyAlias = System.getenv("RELEASE_KEY_ALIAS") ?: localProperties.getProperty("RELEASE_KEY_ALIAS")
            val keyPassword = System.getenv("RELEASE_KEY_PASSWORD") ?: localProperties.getProperty("RELEASE_KEY_PASSWORD")

            val resolvedStoreFile = if (!keystorePath.isNullOrBlank()) {
                val f = file(keystorePath)
                if (f.exists()) f else rootProject.file(keystorePath)
            } else null

            if (resolvedStoreFile != null && resolvedStoreFile.exists()) {
                storeFile = resolvedStoreFile
                storePassword = keystorePassword
                this.keyAlias = keyAlias
                this.keyPassword = keyPassword
            }
            enableV1Signing = true
            enableV2Signing = true
            enableV3Signing = true
            enableV4Signing = true
        }
        getByName("debug") {
            enableV1Signing = true
            enableV2Signing = true
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.getByName("release")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
            isDebuggable = true
        }
        create("benchmark") {
            initWith(getByName("release"))
            matchingFallbacks += listOf("release")
            signingConfig = signingConfigs.getByName("debug")
            isDebuggable = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
        freeCompilerArgs += listOf(
            "-opt-in=androidx.compose.material3.ExperimentalMaterial3Api",
            "-opt-in=kotlinx.coroutines.ExperimentalCoroutinesApi",
            "-opt-in=kotlinx.serialization.ExperimentalSerializationApi"
        )
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    sourceSets {
        getByName("test").assets.srcDirs("$projectDir/schemas")
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            excludes += "/META-INF/INDEX.LIST"
            excludes += "/META-INF/io.netty.versions.properties"
        }
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }

    testOptions {
        unitTests {
            isReturnDefaultValues = true
            all {
                it.maxHeapSize = "2048m"
                it.jvmArgs(
                    "-XX:+EnableDynamicAgentLoading",
                    "-Xms512m",
                    "-Xmx2048m",
                    "-XX:MaxMetaspaceSize=1024m",
                    "-XX:+UseG1GC"
                )
                it.testLogging {
                    events("failed", "skipped")
                    exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
                }
            }
        }
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
    arg("room.incremental", "true")
    arg("room.generateKotlin", "true")
}


dependencies {
    // Core Android & Lifecycle
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.jump3r)

    // Compose BOM & UI
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.palette)

    // Media3 & ExoPlayer
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.session)
    implementation(libs.androidx.media3.common)
    implementation(libs.androidx.media3.ui)
    implementation(libs.androidx.media3.datasource.okhttp)

    // Hilt Dependency Injection
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.androidx.hilt.navigation.compose)

    // Room Database
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    // DataStore
    implementation(libs.androidx.datastore.preferences)

    // Image Loading with Coil
    implementation(libs.coil.compose)

    // Networking & Serialization
    implementation(libs.okhttp)
    implementation(libs.okhttp.logging)
    implementation(libs.kotlinx.serialization.json)

    // Coroutines
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.android)

    // Firebase & Cloud Firestore
    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.auth)
    implementation(libs.firebase.firestore)
    implementation(libs.firebase.messaging)
    implementation(libs.firebase.config)
    implementation(libs.firebase.appcheck.playintegrity)
    debugImplementation(libs.firebase.appcheck.debug)
    implementation(libs.play.services.auth)
    implementation(libs.androidx.credentials)
    implementation(libs.androidx.credentials.play.services.auth)
    implementation(libs.googleid)

    // Debug Tools
    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)

    // Unit Testing
    testImplementation(libs.junit)
    testImplementation(libs.mockk)
    testImplementation(libs.turbine)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation("org.json:json:20240303")
    testImplementation("org.xerial:sqlite-jdbc:3.41.2.2")

    // Instrumentation Testing
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
}

// Strict Release Signing & Firebase Config Enforcement: Fail closed before assembling any production package
gradle.taskGraph.whenReady {
    val isReleaseBuild = allTasks.any { task ->
        task.name.equals("assembleRelease", ignoreCase = true) ||
        task.name.equals("bundleRelease", ignoreCase = true) ||
        (task.name.startsWith("package") && task.name.endsWith("Release", ignoreCase = true) && !task.name.contains("UnitTest", ignoreCase = true))
    }
    if (isReleaseBuild) {
        val releaseConfig = android.signingConfigs.findByName("release")
        val storeFile = releaseConfig?.storeFile
        if (storeFile == null || !storeFile.exists()) {
            throw GradleException(
                "STRICT SIGNING FAILURE: Production release keystore is missing or not configured at '${storeFile?.absolutePath}'. " +
                "Refusing to produce an unsigned or incorrectly signed production release. Fallback to debug signing has been permanently removed. " +
                "Please configure RELEASE_KEYSTORE_PATH, RELEASE_KEYSTORE_PASSWORD, RELEASE_KEY_ALIAS, and RELEASE_KEY_PASSWORD in local.properties or CI secrets."
            )
        }

        val gsFile = project.file("google-services.json")
        if (!gsFile.exists()) {
            throw GradleException(
                "STRICT FIREBASE CONFIG FAILURE: Missing authentic app/google-services.json for production release packaging. " +
                "Synthetic/example Firebase configurations are prohibited in publishable APKs/AABs."
            )
        }
        val parsedGs = groovy.json.JsonSlurper().parse(gsFile) as? Map<*, *>
            ?: throw GradleException("STRICT FIREBASE CONFIG FAILURE: app/google-services.json is malformed JSON.")
        val projectInfo = parsedGs["project_info"] as? Map<*, *> ?: emptyMap<String, Any>()
        val projectId = projectInfo["project_id"]?.toString()?.trim().orEmpty()
        val projectNum = projectInfo["project_number"]?.toString()?.trim().orEmpty()
        val clients = (parsedGs["client"] as? List<*>)?.mapNotNull { it as? Map<*, *> }.orEmpty()
        val matchingClient = clients.firstOrNull { client ->
            val ci = client["client_info"] as? Map<*, *>
            val aci = ci?.get("android_client_info") as? Map<*, *>
            aci?.get("package_name")?.toString()?.trim() == "com.sargamify.app"
        } ?: throw GradleException("STRICT FIREBASE CONFIG FAILURE: app/google-services.json lacks Android client registration for com.sargamify.app.")

        val appId = (matchingClient["client_info"] as? Map<*, *>)?.get("mobilesdk_app_id")?.toString()?.trim().orEmpty()
        val apiKeys = (matchingClient["api_key"] as? List<*>)?.mapNotNull { (it as? Map<*, *>)?.get("current_key")?.toString()?.trim() }.orEmpty()
        val oauthStrings = (matchingClient["oauth_client"] as? List<*>)?.flatMap { entry ->
            val m = entry as? Map<*, *> ?: return@flatMap emptyList<String>()
            val cid = m["client_id"]?.toString().orEmpty()
            val chash = (m["android_info"] as? Map<*, *>)?.get("certificate_hash")?.toString().orEmpty()
            listOf(cid, chash)
        }.orEmpty()

        val placeholders = listOf("your-firebase-project-id", "123456789000", "abcdef0123456789abcdef", "0000000000000000000000000000000000000000", "exampleclientid", "dummy", "placeholder", "your_", "your-", "changeme")
        val allValuesToScan = listOf(projectId, projectNum, appId) + apiKeys + oauthStrings
        if (projectId.isBlank() || projectNum.isBlank() || appId.isBlank() || apiKeys.none { it.length >= 20 } ||
            allValuesToScan.any { v -> val l = v.lowercase(); placeholders.any { p -> l.contains(p) } }) {
            throw GradleException(
                "STRICT FIREBASE CONFIG FAILURE: app/google-services.json contains placeholder or incomplete Firebase credentials. " +
                "Replace with the authentic Firebase Console configuration before assembling a production release."
            )
        }
    }
}
