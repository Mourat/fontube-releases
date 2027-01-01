cmake_minimum_required(VERSION 3.22)
project(fontube C)

set(CMAKE_C_STANDARD 99)
file(GLOB SOURCES byedpi/*.c)

# A program, not a library. Android unpacks only files with such a name, and lets an app run only what it unpacked itself
add_executable(libciadpi.so ${SOURCES})
target_compile_definitions(libciadpi.so PRIVATE _DEFAULT_SOURCE)
target_link_options(libciadpi.so PRIVATE -Wl,-z,max-page-size=16384)
