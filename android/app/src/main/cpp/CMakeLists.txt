cmake_minimum_required(VERSION 3.22.1)
project(everyboy_intro LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

add_library(everyboy_intro SHARED
    everyboy_intro.cpp
)

target_compile_options(everyboy_intro PRIVATE -O2 -Wall -Wextra -Wno-unused-parameter)

find_library(log-lib log)
target_link_libraries(everyboy_intro ${log-lib})
