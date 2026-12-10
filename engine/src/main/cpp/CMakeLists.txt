# Handy Slicer engine: libslic3r (from the Bambu Studio fork) + JNI bridge, built for Android.
#
# The fork's top-level CMakeLists.txt pulls in the desktop GUI stack (wxWidgets, OpenGL, curl, ...),
# so this file sets up only what libslic3r needs and then adds the fork's src/ subprojects.
cmake_minimum_required(VERSION 3.22)
project(handyslicer_engine LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

if (NOT HS_DEPS_ROOT)
    message(FATAL_ERROR "HS_DEPS_ROOT is not set (build the dependencies with tools/native/build-deps.ps1)")
endif ()
set(HS_DEPS_PREFIX "${HS_DEPS_ROOT}/${ANDROID_ABI}")
if (NOT EXISTS "${HS_DEPS_PREFIX}/.hs-Boost")
    message(FATAL_ERROR "Dependencies for ${ANDROID_ABI} are missing in ${HS_DEPS_PREFIX}")
endif ()
list(PREPEND CMAKE_PREFIX_PATH "${HS_DEPS_PREFIX}")
list(PREPEND CMAKE_FIND_ROOT_PATH "${HS_DEPS_PREFIX}")

set(FORK_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../../../../native/bambustudio")
get_filename_component(FORK_DIR "${FORK_DIR}" ABSOLUTE)
set(LIBDIR "${FORK_DIR}/src")
list(APPEND CMAKE_MODULE_PATH "${FORK_DIR}/cmake/modules")

# ---- options the fork's subprojects read -----------------------------------------------
set(SLIC3R_MOBILE ON)
set(SLIC3R_GUI OFF)
set(SLIC3R_STATIC ON)
set(SLIC3R_PCH OFF)
set(SLIC3R_PROFILE OFF)
set(SLIC3R_ENC_CHECK OFF CACHE BOOL "" FORCE)
set(IS_CROSS_COMPILE ON)
set(SLIC3R_ENABLE_OPENMESHCRAFT_BOOLEAN OFF)
set(SLIC3R_ALLOW_MCUT_BOOLEAN ON)
set(BBL_RELEASE_TO_PUBLIC "1")
set(BBL_INTERNAL_TESTING "0")
include("${FORK_DIR}/version.inc")
set(SLIC3R_RESOURCES_DIR "${FORK_DIR}/resources")

add_compile_definitions(
    SLIC3R_MOBILE
    BOOST_ALL_NO_LIB
    _USE_MATH_DEFINES
    LIBNEST2D_GEOMETRIES_libslic3r
    LIBNEST2D_OPTIMIZER_nlopt
    LIBNEST2D_THREADING_tbb
)
add_compile_options(
    -Wno-everything        # third-party code; we do not maintain its warnings
    -fexceptions
    -frtti
    -fsigned-char          # the desktop (x86) code assumes plain char is signed; it is unsigned on ARM
)
include_directories(${LIBDIR} ${LIBDIR}/libslic3r)

# ---- Boost -----------------------------------------------------------------------------
set(Boost_USE_STATIC_LIBS ON)
set(_boost_components "system;filesystem;thread;log;locale;regex;chrono;atomic;date_time;iostreams")
find_package(Boost 1.83.0 REQUIRED COMPONENTS ${_boost_components} CONFIG)
add_library(boost_headeronly INTERFACE)
target_link_libraries(boost_headeronly INTERFACE Boost::headers)
add_library(boost_libs INTERFACE)
set(_boost_targets "")
foreach (comp ${_boost_components})
    list(APPEND _boost_targets "Boost::${comp}")
endforeach ()
target_link_libraries(boost_libs INTERFACE boost_headeronly ${_boost_targets})
if (NOT TARGET Boost::boost)
    add_library(Boost::boost ALIAS Boost::headers)
endif ()

# ---- other prebuilt dependencies -------------------------------------------------------
find_package(TBB REQUIRED CONFIG)
find_package(ZLIB REQUIRED)
find_package(PNG REQUIRED)
find_package(EXPAT REQUIRED)
find_package(cereal REQUIRED)
if (NOT TARGET cereal AND TARGET cereal::cereal)
    add_library(cereal ALIAS cereal::cereal)
endif ()
find_package(NLopt 1.4 REQUIRED)
find_package(libnoise REQUIRED)
set(CGAL_DISABLE_GMP ON)
set(CGAL_DO_NOT_WARN_ABOUT_CMAKE_BUILD_TYPE ON)

# Eigen ships with the fork.
include_directories(BEFORE SYSTEM ${LIBDIR}/eigen)
set(EIGEN3_INCLUDE_DIR ${LIBDIR}/eigen)

# ---- the fork's bundled libraries and libslic3r ----------------------------------------
add_subdirectory(${LIBDIR}/build-utils build-utils)
add_subdirectory(${LIBDIR}/admesh admesh)
add_subdirectory(${LIBDIR}/boost nowide)
add_subdirectory(${LIBDIR}/clipper clipper)
add_subdirectory(${LIBDIR}/clipper2 clipper2)
add_subdirectory(${LIBDIR}/miniz miniz)
add_subdirectory(${LIBDIR}/minilzo minilzo)
add_subdirectory(${LIBDIR}/glu-libtess glu-libtess)
add_subdirectory(${LIBDIR}/qhull qhull)
add_subdirectory(${LIBDIR}/semver semver)
add_subdirectory(${LIBDIR}/libigl libigl)
add_subdirectory(${LIBDIR}/mcut mcut)
add_subdirectory(${LIBDIR}/libnest2d libnest2d)
add_subdirectory(${LIBDIR}/libslic3r libslic3r)
# Desktop builds force-include the precompiled header, and some sources rely on what it pulls in.
foreach (_t libslic3r libslic3r_cgal)
    target_compile_options(${_t} PRIVATE -include ${LIBDIR}/libslic3r/pchheader.hpp)
endforeach ()

# ---- JNI bridge ------------------------------------------------------------------------
add_library(handyslicer SHARED handyslicer_jni.cpp)
target_link_libraries(handyslicer PRIVATE libslic3r log android)
# Symbols stay in this build output (for reading crash backtraces); AGP strips the copy that goes into the APK.
target_link_options(handyslicer PRIVATE -Wl,--gc-sections -Wl,--exclude-libs,ALL)
