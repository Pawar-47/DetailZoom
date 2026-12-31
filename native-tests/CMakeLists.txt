cmake_minimum_required(VERSION 3.22)
project(detailzoom_native_tests LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
if(NOT CMAKE_BUILD_TYPE)
    set(CMAKE_BUILD_TYPE Release)
endif()

set(CORE_DIR ${CMAKE_CURRENT_SOURCE_DIR}/../app/src/main/cpp/core)
set(NCNN_DIR "" CACHE PATH "Directory containing ncnnConfig.cmake (optional)")
set(NCNN_ROOT "" CACHE PATH "Extracted ncnn package root (optional legacy form)")

add_library(detailzoom_engine STATIC
    ${CORE_DIR}/common.cpp
    ${CORE_DIR}/fft.cpp
    ${CORE_DIR}/registration.cpp
    ${CORE_DIR}/frame_io.cpp
    ${CORE_DIR}/job.cpp
    ${CORE_DIR}/fusion.cpp
    ${CORE_DIR}/ai_refine.cpp
    ${CORE_DIR}/pipeline.cpp
)
target_include_directories(detailzoom_engine PUBLIC ${CORE_DIR})

find_package(Threads REQUIRED)
target_link_libraries(detailzoom_engine PUBLIC Threads::Threads)

if(NOT NCNN_DIR AND NCNN_ROOT AND EXISTS "${NCNN_ROOT}/lib/cmake/ncnn/ncnnConfig.cmake")
    set(NCNN_DIR "${NCNN_ROOT}/lib/cmake/ncnn")
endif()

if(NCNN_DIR AND EXISTS "${NCNN_DIR}/ncnnConfig.cmake")
    find_package(ncnn REQUIRED PATHS "${NCNN_DIR}" NO_DEFAULT_PATH)
    target_link_libraries(detailzoom_engine PUBLIC ncnn)
    target_compile_definitions(detailzoom_engine PUBLIC DETAILZOOM_USE_NCNN=1)
    message(STATUS "ncnn enabled from ${NCNN_DIR}")
else()
    target_compile_definitions(detailzoom_engine PUBLIC DETAILZOOM_USE_NCNN=0)
    message(STATUS "ncnn disabled for host build")
endif()
if(UNIX AND NOT APPLE)
    target_link_libraries(detailzoom_engine PUBLIC dl)
endif()

add_executable(detailzoom_cli host/main.cpp)
target_link_libraries(detailzoom_cli PRIVATE detailzoom_engine)

add_executable(detailzoom_ai_smoke host/ai_smoke.cpp)
target_link_libraries(detailzoom_ai_smoke PRIVATE detailzoom_engine)
