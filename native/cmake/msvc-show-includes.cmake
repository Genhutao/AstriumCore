# Some localized MSVC builds emit /showIncludes in UTF-8 even when CMake
# decodes compiler identification using the system OEM code page. A mismatched
# Ninja prefix leaves every object with a "valid" list of zero dependencies.
if(NOT CMAKE_GENERATOR MATCHES "^Ninja" OR NOT CMAKE_CXX_COMPILER_ID STREQUAL "MSVC")
    return()
endif()

function(mc_detect_include_prefix)
    set(dir "${CMAKE_BINARY_DIR}/CMakeFiles/MCShowIncludes")
    file(MAKE_DIRECTORY "${dir}")
    file(WRITE "${dir}/marker.h" "\n")
    file(WRITE "${dir}/probe.cpp" "#include \"marker.h\"\n")
    execute_process(
        COMMAND "${CMAKE_CXX_COMPILER}" /nologo /Zs /showIncludes probe.cpp
        WORKING_DIRECTORY "${dir}"
        OUTPUT_VARIABLE out ERROR_QUIET RESULT_VARIABLE result ENCODING NONE)
    if(NOT result EQUAL 0)
        return()
    endif()
    # Keep indentation, including the one space for a top-level include.
    string(REGEX MATCH "(^|\n)([^\r\n]+: +)([A-Za-z]:[\\\\/]|\\.[\\\\/])[^\r\n]*marker\\.h" line "${out}")
    set(prefix "${CMAKE_MATCH_2}")
    if(NOT prefix OR prefix STREQUAL CMAKE_CL_SHOWINCLUDES_PREFIX)
        return()
    endif()
    # A legacy-code-page stream must keep CMake's own conversion.
    file(WRITE "${dir}/prefix.txt" "${prefix}")
    file(STRINGS "${dir}/prefix.txt" decoded ENCODING UTF-8)
    if(NOT prefix STREQUAL decoded)
        return()
    endif()
    message(STATUS "Using the compiler's UTF-8 /showIncludes prefix for Ninja")
    set(CMAKE_CL_SHOWINCLUDES_PREFIX "${prefix}" PARENT_SCOPE)
    # The compile command must also change once for an existing build tree.
    # Otherwise Ninja continues trusting its old, empty dep lists.
    string(SHA256 hash "${prefix}")
    string(SUBSTRING "${hash}" 0 8 stamp)
    add_compile_definitions(MCCHAJIAN_INCLUDE_PREFIX_ID=0x${stamp})
endfunction()

mc_detect_include_prefix()
