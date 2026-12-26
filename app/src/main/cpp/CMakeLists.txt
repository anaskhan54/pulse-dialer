cmake_minimum_required(VERSION 3.22.1)
project(pulse_t9 CXX)

add_library(pulse_t9 SHARED t9_engine.cpp)
target_compile_options(pulse_t9 PRIVATE -O3 -fvisibility=hidden -Wall -Wextra)
target_link_libraries(pulse_t9 log)
