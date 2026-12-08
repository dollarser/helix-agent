cmake_minimum_required(VERSION 3.22)
project(proot_native C)

# HXA-084: the native page-size seam. The installer's ELF pre-activation check
# needs the DEVICE page size (16 KiB devices must not admit 4 KiB-only ELFs),
# and no Java API exposes getpagesize(); this tiny library is the seam.
add_library(proot_native SHARED proot_native.c proot_pty.c proot_state_files.c)
target_compile_options(proot_native PRIVATE -Wall -Wextra -Werror)
target_link_options(proot_native PRIVATE "-Wl,-z,max-page-size=16384")
target_link_libraries(proot_native log)

# Static executable: the guest alias needs neither Android's linker nor guest libc.
# AGP merges native libraries from this ABI directory; Android extracts lib*.so.
add_executable(terminal_bridge terminal_bridge.c)
set_target_properties(terminal_bridge PROPERTIES OUTPUT_NAME libhelix_terminal_bridge.so
    RUNTIME_OUTPUT_DIRECTORY "${CMAKE_LIBRARY_OUTPUT_DIRECTORY}")
target_compile_options(terminal_bridge PRIVATE -Wall -Wextra -Werror)
target_link_options(terminal_bridge PRIVATE -static "-Wl,-z,max-page-size=16384")
add_dependencies(proot_native terminal_bridge)
