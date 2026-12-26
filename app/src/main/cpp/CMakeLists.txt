cmake_minimum_required(VERSION 3.22.1)
project(launcher LANGUAGES C CXX)
set(CMAKE_CXX_STANDARD 17)
# ADRENOTOOLS_DIR is cloned by the workflow.
add_subdirectory(${ADRENOTOOLS_DIR} adrenotools)
add_library(launcher SHARED launcher.cpp)
target_link_libraries(launcher adrenotools log)
target_link_options(launcher PRIVATE -Wl,-z,max-page-size=16384)
