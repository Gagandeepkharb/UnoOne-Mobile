cmake_minimum_required(VERSION 3.22.1)
project(unoone_owl LANGUAGES C CXX ASM)
if(NOT ANDROID OR NOT ANDROID_ABI STREQUAL "arm64-v8a")
  message(FATAL_ERROR "UnoOne brain runtime requires Android arm64-v8a")
endif()
include(FetchContent)
# Bound native build parallelism even on hosts exposing many CPUs with limited RAM.
set_property(GLOBAL PROPERTY JOB_POOLS unoone_compile=2 unoone_link=1)
set(CMAKE_JOB_POOL_COMPILE unoone_compile)
set(CMAKE_JOB_POOL_LINK unoone_link)
# Owner decision 2026-10-24: only the GUI-Owl llama.cpp lane remains (Gemma 4 E2B runs in the
# LiteRT-LM AAR; the MNN Qwen and llama.cpp-text LFM targets were removed with their profiles).

# GUI-Owl Qwen3VL text + real mtmd M-RoPE / DeepStack vision, pinned as a pair.
FetchContent_Declare(owl_llama
  URL https://codeload.github.com/ggml-org/llama.cpp/tar.gz/4f5406761517648c23dbd60ea5ade37f77a316c9
  URL_HASH SHA256=bc04be751c6946e51909d1d5591d5be0fd3802673625916a81df788948be06b9)
set(BUILD_SHARED_LIBS ON CACHE BOOL "Shared Android dependencies" FORCE)
foreach(opt GGML_NATIVE GGML_CUDA GGML_METAL GGML_VULKAN GGML_OPENCL GGML_SYCL GGML_BLAS GGML_OPENMP GGML_CPU_KLEIDIAI GGML_BACKEND_DL LLAMA_CURL LLAMA_OPENSSL LLAMA_BUILD_COMMON LLAMA_BUILD_TESTS LLAMA_BUILD_SERVER LLAMA_BUILD_EXAMPLES LLAMA_BUILD_TOOLS LLAMA_SUBPROCESS MTMD_VIDEO)
  set(${opt} OFF CACHE BOOL "Owl CPU baseline" FORCE)
endforeach()
set(GGML_CPU_ARM_ARCH "armv8-a" CACHE STRING "Baseline arm64, no dotprod/i8mm requirements" FORCE)
# Set before subdirectories so ALL native dependencies have 16KB-compatible segments.
add_link_options("-Wl,-z,max-page-size=16384")
set(LLAMA_BUILD_MTMD ON CACHE BOOL "Real multimodal library" FORCE)
FetchContent_MakeAvailable(owl_llama)
add_library(unoone_owl SHARED owl_jni.cpp)
target_compile_features(unoone_owl PRIVATE cxx_std_17)
target_compile_options(unoone_owl PRIVATE -fexceptions -frtti)
target_include_directories(unoone_owl PRIVATE ${owl_llama_SOURCE_DIR}/include ${owl_llama_SOURCE_DIR}/ggml/include ${owl_llama_SOURCE_DIR}/tools/mtmd ${owl_llama_SOURCE_DIR}/vendor/stb)
target_link_libraries(unoone_owl PRIVATE mtmd llama ggml ggml-base ggml-cpu log)

# One backend initializer DSO; Owl must not instantiate its own once_flag.
add_library(unoone_llama_backend SHARED llama_backend_shared.cpp)
target_compile_features(unoone_llama_backend PRIVATE cxx_std_17)
target_link_libraries(unoone_llama_backend PRIVATE llama)
target_link_libraries(unoone_owl PRIVATE unoone_llama_backend)