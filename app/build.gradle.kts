import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.util.Properties
import java.io.File

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// Load local.properties (gitignored) so release signing credentials
// can be supplied without committing them to the repo.
val localProps = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.exists()) {
        file.inputStream().use { load(it) }
    }
}

// Only instrumented tests package the public examples. The application never ships test plugins.
val pluginTestAssets = layout.buildDirectory.dir("generated/plugin-test-examples")
val pluginTestExamples = tasks.register<Sync>("preparePluginTestExamples") {
    from(rootProject.file("plugin-sdk/service-catalog.generated.json"))
    from(rootProject.file("examples/plugins")) {
        for (id in listOf("community-story-markers", "community-mini-social", "community-pocket", "community-alt-shell")) {
            include("$id/manifest.json", "$id/main.js", "$id/ui/index.html")
        }
    }
    from(rootProject.file("examples/modules/phone")) {
        into("community-phone")
        include("manifest.json", "phone.js", "index.html")
    }
    into(pluginTestAssets)
}
tasks.matching { it.name == "mergeMvuValidationAndroidTestAssets" }.configureEach { dependsOn(pluginTestExamples) }

// A version bump need not edit the protected build and signing logic.
val releaseVersion = Properties().apply {
    project.file("version.properties").inputStream().use { load(it) }
}

android {
    namespace = "app.tellev"
    compileSdk = 36

    androidResources {
        // wrapper-android 3.2.3 includes its own JavaScript test suite as AAR assets.
        // Keep the QuickJS runtime, without shipping those upstream fixtures.
        ignoreAssetsPatterns += listOf(
            "test_assert_define.js", "test_base_module1.mjs", "test_base_module2.mjs",
            "test_module_import_dynamic.js", "test_polyfill_date.js",
        )
        localeFilters += listOf(
            "zh", "zh-rCN", "zh-rTW", "zh-rHK",
            "en", "en-rAU", "en-rCA", "en-rGB", "en-rIN", "en-rXC", "ja", "ko",
        )
    }

    defaultConfig {
        applicationId = "app.tellev"
        minSdk = 31
        targetSdk = 36
        versionCode = releaseVersion.getProperty("versionCode").toInt()
        versionName = releaseVersion.getProperty("versionName")

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // ── Release signing ────────────────────────────────────────────────
    // Credentials come from (in priority order): Gradle project properties
    // (-P on CLI / ~/.gradle/gradle.properties) → local.properties.
    // The keystore itself lives under .keystore/ (gitignored).
    fun prop(name: String): String? =
        (project.findProperty(name) as String?)
            ?: localProps.getProperty(name)

    val tellevStoreFile = prop("tellevStoreFile")
    val tellevStorePassword = prop("tellevStorePassword")
    val tellevKeyAlias = prop("tellevKeyAlias")
    val tellevKeyPassword = prop("tellevKeyPassword")

    signingConfigs {
        if (tellevStoreFile != null && tellevStorePassword != null &&
            tellevKeyAlias != null && tellevKeyPassword != null
        ) {
            create("release") {
                storeFile = rootProject.file(tellevStoreFile)
                storePassword = tellevStorePassword
                keyAlias = tellevKeyAlias
                keyPassword = tellevKeyPassword
                enableV1Signing = true
                enableV2Signing = true
            }
        }
    }

    buildTypes {
        create("mvuValidation") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".mvuvalidation"
            matchingFallbacks += listOf("debug")
        }
        getByName("debug") {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        release {
            // R8 code shrinking + resource shrinking. Release APK was ~45MB with
            // minify off (full Compose/AndroidX/material-icons-extended retained).
            // With shrinking it drops to ~15-25MB. Requires the kotlinx-serialization
            // keep rules in proguard-rules.pro, otherwise R8 strips serializer() and
            // all @Serializable JSON parsing crashes at runtime.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            signingConfig = signingConfigs.findByName("release")
        }
    }
    testBuildType = "mvuValidation"
    sourceSets.getByName("androidTest").assets.srcDir(layout.buildDirectory.dir("mvu-fixtures"))
    sourceSets.getByName("androidTest").assets.srcDir(pluginTestAssets)

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlin {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_17)
        }
    }

    buildFeatures {
        buildConfig = true
        compose = true
    }

    lint {
        baseline = file("lint-baseline.xml")
        warningsAsErrors = true
        abortOnError = true
        // Disable upstream version-nag checks so the gate stays deterministic when new library versions publish.
        disable += setOf("GradleDependency", "AndroidGradlePluginVersion", "NewerVersionAvailable")
    }
}

// A release must ship fresh update instructions in every supported language.
// Keep this gate independent of whether the caller also runs unit tests.
val verifyUpdateGuides by tasks.registering {
    val version = android.defaultConfig.versionName ?: error("Missing application versionName")
    val guides = listOf("zh-CN", "en", "ja", "ko").map {
        layout.projectDirectory.file("src/main/assets/guide/update/$it.md").asFile
    }
    inputs.property("versionName", version)
    inputs.files(guides)
    doLast {
        guides.forEach { guide ->
            check(guide.isFile) { "Missing update guide: ${guide.name}" }
            val lines = guide.readLines(Charsets.UTF_8)
            check("<!-- release-version: $version -->" in lines) {
                "Update ${guide.name} for $version before publishing this release"
            }
            check(lines.firstOrNull { it.startsWith("## ") }?.contains(version) == true) {
                "The first page of ${guide.name} must identify release $version"
            }
        }
    }
}
tasks.matching { it.name == "preReleaseBuild" }.configureEach {
    dependsOn(verifyUpdateGuides)
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.okhttp)
    implementation(libs.commonmark)
    implementation(libs.commonmark.ext.gfm.tables)
    implementation(libs.snakeyaml)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.coil.compose)
    implementation(libs.lottie.compose)
    implementation(libs.androidx.window)
    implementation(libs.quickjs.android)

    debugImplementation(libs.androidx.compose.ui.tooling)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.quickjs.kt.jvm.test)
    androidTestImplementation(libs.junit)
    androidTestImplementation("androidx.test:runner:1.6.1")
}
