# Native JNI bridge for world.datom.maps.NativeCore.
#
# Links the Jolt cross-compiled shared library (built with
#   jolt build --library -m datom.maps.android-core --target tarm64le --target-pack <pack>
# ). That library exports only jolt_library_init / jolt_lookup /
# jolt_library_release_thread / jolt_library_shutdown; the datom_start /
# datom_event / datom_event_free exports resolve through jolt_lookup at runtime
# (see native_core.c).
#
# The Jolt .so is a build artifact, never committed. The CI workflow compiles it
# and stages it at the default path below (app/src/main/jniLibs/arm64-v8a/),
# which Gradle also packages into the APK so the loader can satisfy the
# DT_NEEDED dependency of libnative_core.so.
cmake_minimum_required(VERSION 3.22.1)
project(datom_maps_native C)

set(JOLT_LIBRARY "${CMAKE_CURRENT_SOURCE_DIR}/../jniLibs/arm64-v8a/libdatomcore.so"
    CACHE FILEPATH "Path to the cross-compiled Jolt shared library (libdatomcore.so)")

if(NOT EXISTS "${JOLT_LIBRARY}")
    message(FATAL_ERROR
        "Jolt library not found at ${JOLT_LIBRARY}. Build it first with "
        "`jolt build --library -m datom.maps.android-core --target tarm64le "
        "--target-pack <pack> -o <dir>/libdatomcore`, stage the .so at that path, "
        "or pass -DJOLT_LIBRARY=<path>.")
endif()

add_library(jolt SHARED IMPORTED)
set_target_properties(jolt PROPERTIES IMPORTED_LOCATION "${JOLT_LIBRARY}")

add_library(native_core SHARED native_core.c)
target_compile_options(native_core PRIVATE -std=c11)
target_link_libraries(native_core PRIVATE jolt)
