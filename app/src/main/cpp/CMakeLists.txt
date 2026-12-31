cmake_minimum_required(VERSION 3.22.1)
project(tinyasr_jni C)

# Prebuilt Rust static library + matching upstream header staged by scripts/build-engine.sh.
set(TINYASR_PREBUILT ${CMAKE_CURRENT_SOURCE_DIR}/prebuilt/${ANDROID_ABI})
set(TINYASR_LIB ${TINYASR_PREBUILT}/libtinyasr.a)
set(TINYASR_HDR ${TINYASR_PREBUILT}/tinyasr.h)
if(NOT EXISTS ${TINYASR_LIB})
    message(FATAL_ERROR "${TINYASR_LIB} is missing: run scripts/build-engine.sh first")
endif()
if(NOT EXISTS ${TINYASR_HDR})
    message(FATAL_ERROR "${TINYASR_HDR} is missing: run scripts/build-engine.sh first")
endif()

add_library(tinyasr STATIC IMPORTED)
set_target_properties(tinyasr PROPERTIES IMPORTED_LOCATION ${TINYASR_LIB})

add_library(tinyasr_jni SHARED tinyasr_jni.c)
target_include_directories(tinyasr_jni PRIVATE ${TINYASR_PREBUILT})
target_compile_options(tinyasr_jni PRIVATE -Wall -Wextra -O3 -fvisibility=hidden)
target_link_libraries(tinyasr_jni PRIVATE tinyasr log dl m)
target_link_options(tinyasr_jni PRIVATE
  -Wl,-z,max-page-size=16384
  -Wl,--gc-sections
  -Wl,--exclude-libs,ALL)
