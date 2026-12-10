plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "io.github.keigotakishima.handyslicer"
    compileSdk = 37
    buildToolsVersion = "36.0.0"
    // Needed so AGP can strip debug symbols from the engine's native library when packaging.
    ndkVersion = "29.0.14206865"

    defaultConfig {
        applicationId = "io.github.keigotakishima.handyslicer"
        minSdk = 29
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
    }

    // Two apps from one code base: "cad" = Handy Slicer with the CAD part (PocketCAD), "slicer" = the slicer alone
    // (the CAD module, its OpenCASCADE library and its button are left out entirely).
    flavorDimensions += "edition"
    productFlavors {
        create("cad") {
            dimension = "edition"
            applicationIdSuffix = ".cad"
            resValue("string", "app_name", "Handy Slicer CAD")
        }
        create("slicer") {
            dimension = "edition"
            resValue("string", "app_name", "Handy Slicer")
        }
    }

    buildTypes {
        debug {
            // Shrink the debug APK too, so it stays small enough to send to a phone (Compose is large unshrunk).
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        release {
            isMinifyEnabled = false
        }
    }

    packaging {
        // store the native libraries (OpenCASCADE is large) compressed in the APK, extracted on install
        jniLibs.useLegacyPackaging = true
        // and the code too (smaller download; it is still only a few MB once installed)
        dex.useLegacyPackaging = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        resValues = true
    }
}

dependencies {
    implementation(project(":feature:editor"))
    implementation(project(":feature:slice"))
    implementation(project(":core:model"))
    "cadImplementation"(project(":feature:cad"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
}
