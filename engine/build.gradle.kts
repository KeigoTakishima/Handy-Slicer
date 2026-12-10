plugins {
    alias(libs.plugins.android.library)
}

// Prebuilt native dependencies (tools/native/build-deps.ps1). Kept outside the repository.
val depsRoot: String = (findProperty("hs.depsRoot") as String?)
    ?: System.getenv("HS_DEPS_ROOT")
    ?: "D:/dev/handy-deps"

android {
    namespace = "io.github.keigotakishima.handyslicer.engine"
    compileSdk = 37
    buildToolsVersion = "36.0.0"
    ndkVersion = "29.0.14206865"

    defaultConfig {
        minSdk = 29
        ndk {
            abiFilters += listOf("arm64-v8a")
        }
        externalNativeBuild {
            cmake {
                arguments += listOf(
                    "-DHS_DEPS_ROOT=${depsRoot.replace('\\', '/')}",
                    "-DANDROID_STL=c++_static",
                    "-DCMAKE_POLICY_VERSION_MINIMUM=3.5",
                    // libslic3r translation units need ~1-2 GB each; unlimited parallelism runs the PC out of memory.
                    "-DCMAKE_JOB_POOLS=compile=${(findProperty("hs.nativeJobs") as String?) ?: "4"}",
                    "-DCMAKE_JOB_POOL_COMPILE=compile",
                )
            }
        }
    }

    buildTypes {
        // libslic3r is far too slow without optimisation, so debug builds use Release native code too.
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
}

dependencies {
    api(project(":core:model"))
}
