#!/usr/bin/env python3
import argparse
import pathlib
import os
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
    with tempfile.TemporaryDirectory(prefix='hq-graffiti-') as name:
        work = pathlib.Path(name)
        (work / 'CMakeLists.txt').write_text(f'''
cmake_minimum_required(VERSION 3.24)
project(hq_graffiti LANGUAGES CXX)
set(CMAKE_CXX_STANDARD 20)
find_package(Qt6 REQUIRED COMPONENTS Core Gui)
add_executable(hq_graffiti "{source}/test/test_hq_graffiti.cpp")
target_include_directories(hq_graffiti PRIVATE "{source}")
target_link_libraries(hq_graffiti PRIVATE Qt6::Core Qt6::Gui)
qt_import_plugins(hq_graffiti INCLUDE Qt6::QWebpPlugin)
''')
        subprocess.run(['cmake', '-S', str(work), '-B', str(work / 'build'),
                        '-DCMAKE_BUILD_TYPE=Debug',
                        f'-DCMAKE_PREFIX_PATH={arguments.qt_prefix}'], check=True)
        command = ['cmake', '--build', str(work / 'build'), '--parallel', '2']
        if os.name != 'nt':
            command = ['nice', '-n', '10'] + command
        subprocess.run(command, check=True)
        subprocess.run([str(work / 'build/hq_graffiti')], check=True)


if __name__ == '__main__':
    main()
