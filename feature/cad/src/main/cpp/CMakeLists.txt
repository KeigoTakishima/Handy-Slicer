cmake_minimum_required(VERSION 3.22)
project(pocketcad CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

if(NOT OCCT_ROOT AND OCCT_BASE)
  set(OCCT_ROOT ${OCCT_BASE}/install-${ANDROID_ABI})
endif()
if(NOT OCCT_ROOT)
  message(FATAL_ERROR "OCCT_ROOT must point to an OCCT install for ${ANDROID_ABI}")
endif()

# OCCT install layout differs between versions: find headers and static libs
find_path(OCCT_INCLUDE_DIR Standard.hxx
  PATHS ${OCCT_ROOT}/include/opencascade ${OCCT_ROOT}/inc NO_DEFAULT_PATH NO_CMAKE_FIND_ROOT_PATH)
file(GLOB_RECURSE OCCT_LIBS ${OCCT_ROOT}/*/libTK*.a)
if(NOT OCCT_INCLUDE_DIR OR NOT OCCT_LIBS)
  message(FATAL_ERROR "OCCT not found under ${OCCT_ROOT}")
endif()

add_library(pcadcore STATIC cad_core.cpp import.cpp measure.cpp assembly.cpp)
target_include_directories(pcadcore PUBLIC ${OCCT_INCLUDE_DIR} ${CMAKE_CURRENT_SOURCE_DIR})
target_compile_options(pcadcore PRIVATE -O2 -fexceptions -frtti -ffunction-sections -fdata-sections)
target_link_libraries(pcadcore PUBLIC -Wl,--start-group ${OCCT_LIBS} -Wl,--end-group log m dl)

if(PCAD_TESTS)
  add_executable(cadtest ${CMAKE_CURRENT_SOURCE_DIR}/../../../../tests/native/cadtest.cpp)
  target_link_libraries(cadtest PRIVATE pcadcore)
  target_link_options(cadtest PRIVATE -Wl,--gc-sections)
else()
  add_library(pocketcad SHARED jni_bridge.cpp)
  target_link_libraries(pocketcad PRIVATE pcadcore)
  # only the JNI entry points are exported, so the unused parts of OpenCASCADE are dropped (--gc-sections)
  target_link_options(pocketcad PRIVATE -Wl,--gc-sections -Wl,-z,max-page-size=16384 -Wl,--exclude-libs,ALL
    -Wl,--version-script=${CMAKE_CURRENT_SOURCE_DIR}/exports.map)
endif()
