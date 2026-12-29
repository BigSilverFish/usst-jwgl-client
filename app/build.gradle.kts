import java.util.Properties
import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val keystorePropertiesFile = rootProject.file("keystore.properties")
val keystoreProperties = Properties().apply {
    if (keystorePropertiesFile.exists()) {
        val text = keystorePropertiesFile.readText(Charsets.UTF_8).removePrefix("\uFEFF")
        load(text.reader())
    }
}

android {
    namespace = "cn.edu.usst.jwgl"
    compileSdk = 36
    buildToolsVersion = "36.1.0"

    defaultConfig {
        applicationId = "bsf.usst.jwgl"
        minSdk = 24
        targetSdk = 35
        versionCode = 21
        versionName = "1.4.5"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        ndk {
            abiFilters.add("arm64-v8a")
        }
    }

    signingConfigs {
        create("release") {
            val ksPath = keystoreProperties.getProperty("storeFile") ?: System.getenv("KEYSTORE_FILE")
            if (!ksPath.isNullOrBlank()) {
                storeFile = rootProject.file(ksPath)
                storePassword = keystoreProperties.getProperty("storePassword") ?: System.getenv("KEYSTORE_PASSWORD")
                keyAlias = keystoreProperties.getProperty("keyAlias") ?: System.getenv("KEY_ALIAS")
                keyPassword = keystoreProperties.getProperty("keyPassword") ?: System.getenv("KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        debug {
            if (keystorePropertiesFile.exists()) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.getByName("release")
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
    }
    buildFeatures {
        viewBinding = true
        buildConfig = true
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

abstract class SyncSandboxRulesAssetTask : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val sourceFile: RegularFileProperty

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun syncAsset() {
        val outDir = outputDir.get().asFile
        outDir.mkdirs()
        sourceFile.get().asFile.copyTo(outDir.resolve("sandbox_rules.json"), overwrite = true)
    }
}

abstract class SyncPostgradStatsAssetTask : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val sourceFile: RegularFileProperty

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun syncAsset() {
        val outDir = outputDir.get().asFile
        outDir.mkdirs()
        sourceFile.get().asFile.copyTo(outDir.resolve("postgrad_exempt_stats.json"), overwrite = true)
    }
}

androidComponents {
    onVariants { variant ->
        val taskName = "sync${variant.name.replaceFirstChar { it.uppercase() }}SandboxRulesAsset"
        val taskProvider = tasks.register<SyncSandboxRulesAssetTask>(taskName) {
            sourceFile.set(rootProject.layout.projectDirectory.file("sandbox_rules.json"))
        }
        variant.sources.assets?.addGeneratedSourceDirectory(
            taskProvider,
            SyncSandboxRulesAssetTask::outputDir
        )

        val postgradTaskName = "sync${variant.name.replaceFirstChar { it.uppercase() }}PostgradStatsAsset"
        val postgradTaskProvider = tasks.register<SyncPostgradStatsAssetTask>(postgradTaskName) {
            sourceFile.set(rootProject.layout.projectDirectory.file("postgrad_exempt_stats.json"))
        }
        variant.sources.assets?.addGeneratedSourceDirectory(
            postgradTaskProvider,
            SyncPostgradStatsAssetTask::outputDir
        )
    }
}

dependencies {
    implementation(project(":live-media"))
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.constraintlayout:constraintlayout:2.2.0")
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")

    // Coroutines
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.0")

    // SwipeRefreshLayout & Gson
    implementation("androidx.swiperefreshlayout:swiperefreshlayout:1.1.0")
    implementation("com.github.Dimezis:BlurView:version-2.0.6")
    implementation("com.google.code.gson:gson:2.10.1")

    // OkHttp & Cookie & HTML parsing
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.squareup.okhttp3:logging-interceptor:4.12.0")
    implementation("org.jsoup:jsoup:1.17.2")

    // Security - Encrypted SharedPreferences
    implementation("androidx.security:security-crypto:1.1.0-alpha06")
    // QR Code Scanning - Google ML Kit
    implementation("com.google.mlkit:barcode-scanning:17.3.0")

    // CameraX
    val cameraxVersion = "1.3.4"
    implementation("androidx.camera:camera-core:$cameraxVersion")
    implementation("androidx.camera:camera-camera2:$cameraxVersion")
    implementation("androidx.camera:camera-lifecycle:$cameraxVersion")
    implementation("androidx.camera:camera-view:$cameraxVersion")
    // Expose Guava on compileClasspath for CameraX ListenableFuture when Media3 in :live-media elevates listenablefuture to 9999-empty
    implementation("com.google.guava:guava:33.0.0-android")

    // WorkManager (Background DDL Reminders)
    implementation("androidx.work:work-runtime-ktx:2.9.1")



    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.8.0")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    testImplementation("org.json:json:20240303")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.6.1")
}
