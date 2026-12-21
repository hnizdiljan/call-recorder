plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

val liteRtLmVersion = "0.21.0"

android {
    namespace = "cz.hnizdil.callrecorder"
    compileSdk = 36
    ndkVersion = "28.2.13676358"
    externalNativeBuild.cmake.path = file("src/main/cpp/CMakeLists.txt")

    defaultConfig {
        buildConfigField("String", "LITERT_LM_VERSION", "\"$liteRtLmVersion\"")
        applicationId = "cz.hnizdil.callrecorder"
        minSdk = 34
        targetSdk = 36
        versionCode = 11
        versionName = "0.9.0"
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
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro", "onnx-rules.pro")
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

    packaging {
        // Knihovny v APK komprimované: stahuje se o polovinu méně, systém je při instalaci rozbalí.
        jniLibs.useLegacyPackaging = true
        // Nativní runtime pro arm64 dodáme s modelem. JNI adaptér ONNX zůstává v APK.
        jniLibs.excludes += setOf(
            "**/arm64-v8a/libonnxruntime.so", "**/arm64-v8a/libLiteRt.so",
            "**/arm64-v8a/liblitertlm_jni.so", "**/arm64-v8a/liblitert_jni.so",
        )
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

dependencies {
    implementation("com.google.ai.edge.litertlm:litertlm-android:$liteRtLmVersion") {
        // Používáme jen CPU a textový chat bez reflexe nástrojů.
        exclude(module = "litert-gpu")
        exclude(module = "kotlin-reflect")
    }
    implementation(libs.androidx.core.ktx)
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
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.okhttp)
    implementation(libs.play.services.auth)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.onnxruntime.android)

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)

    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
}
