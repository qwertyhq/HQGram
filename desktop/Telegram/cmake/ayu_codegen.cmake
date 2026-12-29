find_package(Git REQUIRED)
set(ayu_codegen_dir "${CMAKE_CURRENT_BINARY_DIR}/ayu_codegen")
set(ayu_codegen_patch "${CMAKE_CURRENT_LIST_DIR}/ayu_codegen.patch")
set_property(DIRECTORY APPEND PROPERTY CMAKE_CONFIGURE_DEPENDS "${ayu_codegen_patch}")
file(GLOB_RECURSE ayu_codegen_files CONFIGURE_DEPENDS
    RELATIVE "${CMAKE_CURRENT_SOURCE_DIR}/codegen"
    "codegen/CMakeLists.txt" "codegen/codegen/*")
foreach(file IN LISTS ayu_codegen_files)
    configure_file("codegen/${file}" "${ayu_codegen_dir}/source/${file}" COPYONLY)
endforeach()
execute_process(
    COMMAND "${CMAKE_COMMAND}" -E env --unset=GIT_DIR --unset=GIT_WORK_TREE
        "GIT_CEILING_DIRECTORIES=${ayu_codegen_dir}"
        "${GIT_EXECUTABLE}" apply --no-index --unidiff-zero "${ayu_codegen_patch}"
    WORKING_DIRECTORY "${ayu_codegen_dir}/source"
    COMMAND_ERROR_IS_FATAL ANY)
add_subdirectory("${ayu_codegen_dir}/source" "${ayu_codegen_dir}/build")
