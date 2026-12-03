cmake_minimum_required(VERSION 3.22)
project(R9Meter VERSION 0.5.1)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# JUCE 위치: -DJUCE_DIR=경로 로 지정하거나, 없으면 GitHub에서 자동으로 받습니다.
if(DEFINED JUCE_DIR)
    add_subdirectory(${JUCE_DIR} juce)
else()
    include(FetchContent)
    FetchContent_Declare(JUCE
        GIT_REPOSITORY https://github.com/juce-framework/JUCE.git
        GIT_TAG 8.0.4
        GIT_SHALLOW ON)
    FetchContent_MakeAvailable(JUCE)
endif()

juce_add_plugin(R9Meter
    COMPANY_NAME "R9Meter"
    PLUGIN_MANUFACTURER_CODE R9mt
    PLUGIN_CODE R9m1
    FORMATS VST3 Standalone
    PRODUCT_NAME "R9 Meter"
    IS_SYNTH FALSE
    NEEDS_MIDI_INPUT FALSE
    NEEDS_MIDI_OUTPUT FALSE
    COPY_PLUGIN_AFTER_BUILD FALSE)

target_sources(R9Meter PRIVATE
    Source/PluginProcessor.cpp
    Source/PluginEditor.cpp
    Source/MeterService.cpp
    Source/AdbHelper.cpp
    ../engine/LoudnessEngine.cpp
    ../engine/Analyzers.cpp
    ../engine/Intelligibility.cpp
    ../engine/Scope.cpp)

# 기본 테마 (R9 앱 assets와 같은 파일)
juce_add_binary_data(R9MeterData SOURCES ../themes/builtin.json)

target_compile_definitions(R9Meter PUBLIC
    JUCE_WEB_BROWSER=0
    JUCE_USE_CURL=0
    JUCE_VST3_CAN_REPLACE_VST2=0)

# 소스의 한글 문자열을 MSVC가 UTF-8로 읽도록
target_compile_options(R9Meter PRIVATE $<$<CXX_COMPILER_ID:MSVC>:/utf-8>)

target_link_libraries(R9Meter
    PRIVATE
        R9MeterData
        juce::juce_audio_utils
        juce::juce_dsp
    PUBLIC
        juce::juce_recommended_config_flags
        juce::juce_recommended_lto_flags
        juce::juce_recommended_warning_flags)

# ------------------------------------------------------------------
# R9 Meter Host: DAW 없이 Windows 출력(유튜브 등)을 WASAPI 루프백으로 잡아 R9에 표시
juce_add_gui_app(R9MeterHost
    PRODUCT_NAME "R9 Meter Host"
    COMPANY_NAME "R9Meter")

target_sources(R9MeterHost PRIVATE
    Host/HostMain.cpp
    Host/LoopbackCapture.cpp
    Source/PluginProcessor.cpp
    Source/PluginEditor.cpp
    Source/MeterService.cpp
    Source/AdbHelper.cpp
    ../engine/LoudnessEngine.cpp
    ../engine/Analyzers.cpp
    ../engine/Intelligibility.cpp
    ../engine/Scope.cpp)

target_compile_definitions(R9MeterHost PRIVATE
    JucePlugin_Name="R9 Meter"
    JucePlugin_VersionString="${PROJECT_VERSION}"
    JUCE_WEB_BROWSER=0
    JUCE_USE_CURL=0)

target_compile_options(R9MeterHost PRIVATE $<$<CXX_COMPILER_ID:MSVC>:/utf-8>)

target_link_libraries(R9MeterHost
    PRIVATE
        R9MeterData
        juce::juce_audio_utils
        juce::juce_dsp
        $<$<PLATFORM_ID:Windows>:ole32>
    PUBLIC
        juce::juce_recommended_config_flags
        juce::juce_recommended_lto_flags
        juce::juce_recommended_warning_flags)
