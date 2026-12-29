#!/usr/bin/env python3
import argparse
import os
import pathlib
import subprocess
import tempfile


def main():
    root = pathlib.Path(__file__).resolve().parents[3]
    candidates = sorted((root.parent / 'Libraries/local').glob('Qt-*'))
    parser = argparse.ArgumentParser()
    parser.add_argument('--qt-prefix', type=pathlib.Path,
                        default=candidates[-1] if candidates else None)
    arguments = parser.parse_args()
    if not arguments.qt_prefix:
        parser.error('--qt-prefix is required')
    source = root / 'Telegram/SourceFiles'
    with tempfile.TemporaryDirectory(prefix='hq-ai-photo-') as name:
        work = pathlib.Path(name)
        (work / 'CMakeLists.txt').write_text(f'''
cmake_minimum_required(VERSION 3.24)
project(hq_ai_photo LANGUAGES CXX)
set(CMAKE_CXX_STANDARD 20)
find_package(Qt6 REQUIRED COMPONENTS Core Gui)
add_executable(hq_ai_photo "{source}/test/test_hq_ai_photo.cpp")
target_include_directories(hq_ai_photo PRIVATE "{source}"
    "{root}/Telegram/ThirdParty/GSL/include")
target_link_libraries(hq_ai_photo PRIVATE Qt6::Core Qt6::Gui)
''')
        command = ['cmake', '-S', str(work), '-B', str(work / 'build'),
                   '-DCMAKE_BUILD_TYPE=Debug',
                   f'-DCMAKE_PREFIX_PATH={arguments.qt_prefix}']
        prefix = ['nice', '-n', '10'] if os.name != 'nt' else []
        subprocess.run(prefix + command, check=True)
        subprocess.run(prefix + ['cmake', '--build', str(work / 'build'),
                                 '--parallel', '1'], check=True)
        subprocess.run(prefix + [str(work / 'build/hq_ai_photo')], check=True)


if __name__ == '__main__':
    main()
