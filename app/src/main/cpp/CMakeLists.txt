cmake_minimum_required(VERSION 3.22.1)

project(zapret_native C)

file(GLOB BYE_DPI_SRC byedpi/*.c)

add_library(zapret SHARED
        ${BYE_DPI_SRC}
        telemetry.c
        zapret_jni.c)

target_include_directories(zapret PRIVATE
        ${CMAKE_CURRENT_SOURCE_DIR}
        ${CMAKE_CURRENT_SOURCE_DIR}/byedpi)

target_compile_options(zapret PRIVATE
        -std=gnu99 -O2 -Wall -Wno-unused -Wextra -Wno-unused-parameter
        -Wno-sign-compare -Wno-format -Wno-pointer-sign)

target_compile_definitions(zapret PRIVATE ANDROID_APP)

target_link_libraries(zapret PRIVATE android log dl)

# main.c is built with DAEMON support; the worker cannot daemonize.
target_link_options(zapret PRIVATE
        "-Wl,--wrap=daemon"
        "-Wl,-z,max-page-size=16384")
