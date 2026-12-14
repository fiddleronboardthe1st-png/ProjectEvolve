cmake_minimum_required(VERSION 3.22.1)
project("evolve_llama" C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# llama.cpp is far too slow unoptimised, so always build native code as Release (even for debug APKs).
set(CMAKE_BUILD_TYPE Release CACHE STRING "" FORCE)

# llama.cpp is linked as static libraries into our shared JNI library, so its code must be position independent.
# Android's clang does this by default; stating it makes the build independent of the toolchain default.
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

# CPU-only, static, conservative. No GPU backends, no OpenMP, no CPU-specific -march flags.
set(BUILD_SHARED_LIBS        OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_COMMON       OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TESTS        OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_EXAMPLES     OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TOOLS        OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_SERVER       OFF CACHE BOOL "" FORCE)
set(LLAMA_CURL               OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE              OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP              OFF CACHE BOOL "" FORCE)
set(GGML_VULKAN              OFF CACHE BOOL "" FORCE)
set(GGML_OPENCL              OFF CACHE BOOL "" FORCE)
set(GGML_CPU_KLEIDIAI        OFF CACHE BOOL "" FORCE)

# llama.cpp (MIT) is downloaded at build time from a pinned release tag.
include(FetchContent)
FetchContent_Declare(
    llama
    GIT_REPOSITORY https://github.com/ggml-org/llama.cpp.git
    GIT_TAG        v1.0.0
    GIT_SHALLOW    TRUE
)
FetchContent_MakeAvailable(llama)

add_library(evolve_llama SHARED evolve_llama.cpp)
find_library(log-lib log)
target_link_libraries(evolve_llama PRIVATE llama ${log-lib})
target_link_options(evolve_llama PRIVATE -Wl,-z,max-page-size=16384)
