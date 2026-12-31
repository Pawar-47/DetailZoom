cmake_minimum_required(VERSION 3.22.1)
project(detailzoom_core LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

set(NCNN_ROOT "" CACHE PATH "Extracted ncnn android-vulkan prebuilt directory")

add_library(detailzoom_core SHARED
    jni/detailzoom_jni.cpp
)

target_include_directories(detailzoom_core PRIVATE core)

if(EXISTS "${NCNN_ROOT}/${ANDROID_ABI}/lib/cmake/ncnn/ncnnConfig.cmake")
    set(ncnn_DIR "${NCNN_ROOT}/${ANDROID_ABI}/lib/cmake/ncnn")
    find_package(ncnn REQUIRED)
    target_link_libraries(detailzoom_core PRIVATE ncnn)
    target_compile_definitions(detailzoom_core PRIVATE DETAILZOOM_USE_NCNN=1)
else()
    message(WARNING "ncnn prebuilt not found at ${NCNN_ROOT}; building without NCNN")
    target_compile_definitions(detailzoom_core PRIVATE DETAILZOOM_USE_NCNN=0)
endif()

target_link_libraries(detailzoom_core PRIVATE android log)
