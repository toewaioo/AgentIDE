cmake_minimum_required(VERSION 3.22.1)

project("agentide_pty")

add_library(agentide_pty SHARED pty.cpp)

target_link_libraries(agentide_pty log)

# 16 KB page size: apps targeting API 35+ must ship 16 KB-aligned
# native libraries (Play blocks updates otherwise from Feb 2027).
target_link_options(agentide_pty PRIVATE "-Wl,-z,max-page-size=16384")
