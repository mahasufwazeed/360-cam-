cmake_minimum_required(VERSION 3.22.1)
project("photo360_stitcher")

# Set OpenCV_DIR in local.properties or environment to <OpenCV-android-sdk>/sdk/native/jni
find_package(OpenCV REQUIRED)

add_library(photo360_stitcher SHARED stitcher_jni.cpp)

target_include_directories(photo360_stitcher PRIVATE ${OpenCV_INCLUDE_DIRS})

find_library(log-lib log)

target_link_libraries(
    photo360_stitcher
    ${OpenCV_LIBS}
    ${log-lib}
)
