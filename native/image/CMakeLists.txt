cmake_minimum_required(VERSION 3.22)
project(chud_image_codec LANGUAGES C CXX)

# Only the pinned AV1 decoder is linked; no encoder or optional libyuv fast paths.
add_library(dav1d::dav1d STATIC IMPORTED GLOBAL)
set_target_properties(dav1d::dav1d PROPERTIES
    IMPORTED_LOCATION "${CHUD_DAV1D}/lib/libdav1d.a"
    INTERFACE_INCLUDE_DIRECTORIES "${CHUD_DAV1D}/include")
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(AVIF_CODEC_DAV1D SYSTEM CACHE STRING "" FORCE)
set(AVIF_LIBYUV OFF CACHE STRING "" FORCE)
set(AVIF_BUILD_APPS OFF CACHE BOOL "" FORCE)
set(AVIF_BUILD_TESTS OFF CACHE BOOL "" FORCE)
add_subdirectory("${CHUD_LIBAVIF}" libavif)

add_library(avif_android SHARED "${CHUD_JNI}" "${ANDROID_NDK}/sources/android/cpufeatures/cpu-features.c")
target_include_directories(avif_android PRIVATE "${ANDROID_NDK}/sources/android/cpufeatures")
target_link_libraries(avif_android PRIVATE avif jnigraphics log)
target_link_options(avif_android PRIVATE "-Wl,-z,max-page-size=16384" "-Wl,-z,relro,-z,now"
    "-Wl,--version-script=${CMAKE_CURRENT_SOURCE_DIR}/exports.map")
