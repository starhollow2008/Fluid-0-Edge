cmake_minimum_required(VERSION 3.22.1)
project(fluid_llama_jni LANGUAGES C CXX)

include(FetchContent)

# Keep the upstream runtime immutable. Updating llama.cpp requires a deliberate API and
# supply-chain review, plus a corresponding adapter regression run.
set(LLAMA_CPP_COMMIT "52975342ff6b85127ff31930d39e36725fd08809")

set(LLAMA_BUILD_COMMON OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TOOLS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_APP OFF CACHE BOOL "" FORCE)
set(LLAMA_OPENSSL OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
set(GGML_LLAMAFILE OFF CACHE BOOL "" FORCE)
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)

FetchContent_Declare(
    llama_cpp
    GIT_REPOSITORY https://github.com/ggml-org/llama.cpp.git
    GIT_TAG ${LLAMA_CPP_COMMIT}
    GIT_SHALLOW FALSE
)
FetchContent_MakeAvailable(llama_cpp)

add_library(fluid_llama_jni SHARED llama_jni.cpp)
target_compile_features(fluid_llama_jni PRIVATE cxx_std_17)
target_compile_options(fluid_llama_jni PRIVATE -Wall -Wextra -Werror=return-type)
target_include_directories(
    fluid_llama_jni
    PRIVATE
        ${llama_cpp_SOURCE_DIR}/include
        ${llama_cpp_SOURCE_DIR}/ggml/include
)
target_link_libraries(fluid_llama_jni PRIVATE llama)
