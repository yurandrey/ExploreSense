project(instruments)

omim_add_library(${PROJECT_NAME}
  instrument_math.hpp instrument_math.cpp
  instrument_session.hpp instrument_session.cpp
)
# Unknown measurements use IEEE NaN, not a physical zero.
if (MSVC)
  target_compile_options(${PROJECT_NAME} PRIVATE /fp:precise)
else()
  target_compile_options(${PROJECT_NAME} PRIVATE -fno-fast-math)
endif()
set_target_properties(${PROJECT_NAME} PROPERTIES UNITY_BUILD OFF)
