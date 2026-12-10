plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.compose)
}

// CAD part (from PocketCAD): OpenCASCADE, prebuilt as static libraries for arm64 (see PocketCAD's build_occt.sh).
val depsRoot: String = (findProperty("hs.depsRoot") as String?)
    ?: System.getenv("HS_DEPS_ROOT")
    ?: "D:/dev/handy-deps"
val occtRoot: String = (findProperty("hs.occtRoot") as String?) ?: "$depsRoot/occt-arm64-v8a"

android {
    namespace = "io.github.keigotakishima.handyslicer.feature.cad"
    compileSdk = 37
    buildToolsVersion = "36.0.0"
    ndkVersion = "29.0.14206865"

    defaultConfig {
        minSdk = 29
        consumerProguardFiles("proguard-keep.txt")
        ndk {
            abiFilters += listOf("arm64-v8a")
        }
        externalNativeBuild {
            cmake {
                arguments += listOf("-DOCCT_ROOT=${occtRoot.replace('\\', '/')}", "-DANDROID_STL=c++_static")
            }
        }
    }

    buildTypes {
        debug {
            externalNativeBuild { cmake { arguments += "-DCMAKE_BUILD_TYPE=Release" } }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "4.1.2"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.kotlinx.coroutines.android)

    testImplementation(libs.junit)
    testImplementation(libs.kotlin.test.junit)
}
