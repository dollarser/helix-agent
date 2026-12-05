cmake_minimum_required(VERSION 3.22)
project(helix_quickjs LANGUAGES C CXX)
include(FetchContent)
set(FETCHCONTENT_BASE_DIR "${HELIX_ZIPLINE_BUILD}/${CMAKE_BUILD_TYPE}/${ANDROID_ABI}")
FetchContent_Declare(zipline
    URL https://codeload.github.com/cashapp/zipline/tar.gz/48bbe69e9a9841ab206eb2dc13f9e566890f367b
    URL_HASH SHA256=2f79006696f3615342139e51f752bd9b66e5135ae0d76e501d86322b181fb689
    DOWNLOAD_EXTRACT_TIMESTAMP TRUE
    SOURCE_SUBDIR zipline/native
)
FetchContent_MakeAvailable(zipline)
set(native "${zipline_SOURCE_DIR}/zipline/native")
file(STRINGS "${native}/quickjs/VERSION" quickjs_version LIMIT_COUNT 1)
file(GLOB engine CONFIGURE_DEPENDS "${native}/quickjs/*.c" "${native}/common/*.c" "${native}/*.cpp")
set(location_patch "${CMAKE_CURRENT_SOURCE_DIR}/compiler-location.patch")
set(context_source "${native}/Context.cpp")
set(patched_context "${CMAKE_CURRENT_BINARY_DIR}/Context.cpp")
set_property(DIRECTORY APPEND PROPERTY CMAKE_CONFIGURE_DEPENDS "${context_source}" "${location_patch}")
execute_process(COMMAND patch -o "${patched_context}" "${context_source}" -i "${location_patch}"
    COMMAND_ERROR_IS_FATAL ANY)
list(REMOVE_ITEM engine "${context_source}")
add_library(quickjs SHARED ${engine} "${patched_context}" PendingJob.cpp)
# Android builds use the NDK's jni.h. Zipline's desktop native/include is not an input.
target_include_directories(quickjs PRIVATE "${native}")
target_compile_features(quickjs PRIVATE c_std_11 cxx_std_17)
target_compile_definitions(quickjs PRIVATE CONFIG_VERSION="${quickjs_version}")
target_compile_options(quickjs PRIVATE -fvisibility=hidden -fstrict-aliasing -O2)
target_link_options(quickjs PRIVATE "-Wl,-z,defs,-z,max-page-size=16384")
target_link_libraries(quickjs PRIVATE m)
