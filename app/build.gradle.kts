import java.util.UUID

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

android {
    namespace = "cz.hnizdil.callrecorder"
    compileSdk = 36
    // Whisper v telefonu (whisper.cpp), viz src/main/cpp.
    ndkVersion = "28.2.13676358"
    externalNativeBuild.cmake.path = file("src/main/cpp/CMakeLists.txt")

    defaultConfig {
        applicationId = "cz.hnizdil.callrecorder"
        val oneDriveId = providers.gradleProperty("ONEDRIVE_CLIENT_ID").orElse("").get()
        require(oneDriveId.isEmpty() || UUID.fromString(oneDriveId).toString().equals(oneDriveId, true))
        buildConfigField("String", "ONEDRIVE_CLIENT_ID", "\"$oneDriveId\"")
        // Podle verze se pozná, že pracovní soubory modelu pro shrnutí už neplatí.
        buildConfigField("String", "LITERT_LM_VERSION", "\"${libs.versions.litertlm.get()}\"")
        minSdk = 34
        targetSdk = 36
        versionCode = 12
        versionName = "0.10.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // Přepis v telefonu (ONNX Runtime): telefony arm64, x86_64 jen pro emulátor.
        // Telefony mají 64bitové ARM; filtry typů sestavení se k tomuto jen přičítají.
        ndk { abiFilters += "arm64-v8a" }
    }

    buildTypes {
        // Ladicí verze běží i v emulátoru na počítači.
        debug { ndk { abiFilters += "x86_64" } }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        aidl = true
        compose = true
        buildConfig = true
    }

    androidResources {
        localeFilters += listOf("cs", "en", "pl")
    }

    packaging {
        // Knihovny v APK komprimované: stahuje se o polovinu méně, systém je při instalaci rozbalí.
        jniLibs.useLegacyPackaging = true
        // Stáhnou se s modelem, viz NativeRuntime. Bez modelu by v APK jen zabíraly místo.
        jniLibs.excludes += listOf("libonnxruntime.so", "libLiteRt.so", "liblitertlm_jni.so", "liblitert_jni.so").map { "**/arm64-v8a/$it" }
        resources {
            excludes += setOf(
                "DebugProbesKt.bin",
                "META-INF/*.kotlin_module",
                "META-INF/versions/9/previous-compilation-data.bin",
            )
        }
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
        // Sady testů na sobě nezávisí, souběžně doběhnou rychleji.
        unitTests.all { it.maxParallelForks = 4 }
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

composeCompiler {
    stabilityConfigurationFiles.add(layout.projectDirectory.file("compose-stability.conf"))
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.core.splashscreen)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.androidx.profileinstaller)
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.okhttp)
    implementation(libs.play.services.auth)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.onnxruntime.android)
    implementation(libs.litertlm.android) {
        // Shrnutí běží jen na procesoru a bez nástrojů volaných reflexí.
        exclude(module = "litert-gpu")
        exclude(module = "kotlin-reflect")
    }

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)

    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
}
