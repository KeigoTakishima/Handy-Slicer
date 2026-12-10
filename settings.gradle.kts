pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "HandySlicer"

include(":app")
include(":core:math")
include(":core:model")
include(":core:meshio")
include(":core:arrange")
include(":render")
include(":core:ui")
include(":feature:editor")
include(":feature:slice")
include(":feature:cad")
include(":engine")
include(":printer")
