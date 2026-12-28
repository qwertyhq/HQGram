#!/usr/bin/env python3
import os
import pathlib
import subprocess
import tempfile

root = pathlib.Path(__file__).resolve().parents[3]
source = root / 'Telegram/SourceFiles'
libraries = root.parent / 'Libraries/local'
qt = sorted(libraries.glob('Qt-*'))[-1]
with tempfile.TemporaryDirectory(prefix='hq-voice-') as name:
    work = pathlib.Path(name)
    (work / 'CMakeLists.txt').write_text(f'''
cmake_minimum_required(VERSION 3.24)
project(hq_voice LANGUAGES CXX)
set(CMAKE_CXX_STANDARD 20)
find_package(Qt6 REQUIRED COMPONENTS Core)
find_package(PkgConfig REQUIRED)
pkg_check_modules(FFMPEG REQUIRED IMPORTED_TARGET libavformat libavcodec libswresample libavutil)
add_executable(hq_voice "{source}/ayu/hq_voice_convert.cpp" "{source}/test/test_hq_voice.cpp")
target_include_directories(hq_voice PRIVATE "{source}")
target_link_libraries(hq_voice PRIVATE Qt6::Core PkgConfig::FFMPEG)
''')
    env = dict(os.environ, PKG_CONFIG_PATH=str(libraries / 'lib/pkgconfig'))
    subprocess.run(['cmake', '-S', str(work), '-B', str(work / 'build'),
                    '-DCMAKE_BUILD_TYPE=Debug', f'-DCMAKE_PREFIX_PATH={qt}'], env=env, check=True)
    subprocess.run(['nice', '-n', '10', 'cmake', '--build', str(work / 'build'),
                    '--parallel', '2'], env=env, check=True)
    subprocess.run(['nice', '-n', '10', str(work / 'build/hq_voice')], check=True)
