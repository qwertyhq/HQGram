#!/usr/bin/env python3
import pathlib
import subprocess
import tempfile

root = pathlib.Path(__file__).resolve().parents[3]
source = root / 'Telegram/SourceFiles'
qt = sorted((root.parent / 'Libraries/local').glob('Qt-*'))[-1]
with tempfile.TemporaryDirectory(prefix='hq-ai-completions-') as name:
    work = pathlib.Path(name)
    (work / 'CMakeLists.txt').write_text(f'''
cmake_minimum_required(VERSION 3.24)
project(hq_ai_completions LANGUAGES CXX)
set(CMAKE_CXX_STANDARD 20)
find_package(Qt6 REQUIRED COMPONENTS Core)
add_executable(hq_ai_completions "{source}/ayu/ai/hq_ai_completions.cpp"
    "{source}/test/test_hq_ai_completions.cpp")
target_include_directories(hq_ai_completions PRIVATE "{source}")
target_link_libraries(hq_ai_completions PRIVATE Qt6::Core)
''')
    subprocess.run(['cmake', '-S', str(work), '-B', str(work / 'build'),
                    '-DCMAKE_BUILD_TYPE=Debug', '-DCMAKE_PREFIX_PATH=' + str(qt)], check=True)
    subprocess.run(['cmake', '--build', str(work / 'build'), '--parallel', '1'], check=True)
    subprocess.run([str(work / 'build/hq_ai_completions')], check=True)
