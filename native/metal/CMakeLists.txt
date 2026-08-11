cmake_minimum_required(VERSION 3.20)
project(novacraftmetal LANGUAGES CXX OBJCXX)

# The thin JNI + Objective-C++ bridge of the plan (§4 of the old mac_metal
# plan, §5-B3 of the unified one). Deliberately small: device, queue, and a
# probe that proves command submission — the encoder surface grows only as
# the Java side's pass replay needs it.
add_library(novacraftmetal SHARED src/bridge.mm)
target_include_directories(novacraftmetal PRIVATE include)
target_link_libraries(novacraftmetal
        "-framework Metal"
        "-framework QuartzCore"
        "-framework Foundation")
set_target_properties(novacraftmetal PROPERTIES
        OSX_ARCHITECTURES "arm64"
        CXX_STANDARD 17)
