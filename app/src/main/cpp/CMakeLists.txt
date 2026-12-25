cmake_minimum_required(VERSION 3.22.1)
project(zafra_rnnoise C)
include(FetchContent)
# v0.1.1 mein model weights repo ke andar hi hain
FetchContent_Declare(rnnoise GIT_REPOSITORY https://github.com/xiph/rnnoise.git GIT_TAG v0.1.1)
FetchContent_MakeAvailable(rnnoise)
set(R ${rnnoise_SOURCE_DIR}/src)
add_library(zafra_rnnoise SHARED rnnoise_jni.c
    ${R}/denoise.c ${R}/rnn.c ${R}/rnn_data.c ${R}/rnn_reader.c ${R}/pitch.c ${R}/kiss_fft.c ${R}/celt_lpc.c)
target_include_directories(zafra_rnnoise PRIVATE ${rnnoise_SOURCE_DIR}/include)
target_link_libraries(zafra_rnnoise m)
