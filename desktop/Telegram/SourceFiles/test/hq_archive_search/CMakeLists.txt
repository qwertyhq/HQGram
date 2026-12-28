cmake_minimum_required(VERSION 3.21)
project(hq_archive_search_test LANGUAGES C CXX)
set(CMAKE_CXX_STANDARD 20)
find_package(Qt6 REQUIRED COMPONENTS Core)
get_filename_component(source_root "${CMAKE_CURRENT_SOURCE_DIR}/../.." ABSOLUTE)
add_executable(hq_archive_search_test
    search_test.cpp
    ${source_root}/ayu/features/archive/hq_archive_search.cpp
    ${source_root}/ayu/libs/sqlite/sqlite3.c)
target_include_directories(hq_archive_search_test PRIVATE ${source_root})
target_link_libraries(hq_archive_search_test PRIVATE Qt6::Core)
add_executable(hq_archive_files_test
    ../test_hq_archive_files.cpp
    ${source_root}/ayu/features/archive/hq_archive_budget.cpp)
target_include_directories(hq_archive_files_test PRIVATE ${source_root})
target_link_libraries(hq_archive_files_test PRIVATE Qt6::Core)
