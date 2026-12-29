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
    source = root / 'Telegram/SourceFiles'
    with tempfile.TemporaryDirectory(prefix='hq-rotation-') as name:
        work = pathlib.Path(name)
        (work / 'CMakeLists.txt').write_text(f'''
cmake_minimum_required(VERSION 3.24)
project(hq_rotation LANGUAGES CXX)
set(CMAKE_CXX_STANDARD 20)
find_package(Qt6 REQUIRED COMPONENTS Core)
add_executable(hq_rotation "{source}/test/test_hq_rotation.cpp")
add_executable(hq_rotation_timers "{source}/test/test_hq_rotation_timers.cpp")
foreach(target hq_rotation hq_rotation_timers)
    target_include_directories(${{target}} PRIVATE "{source}")
    target_link_libraries(${{target}} PRIVATE Qt6::Core)
endforeach()
''')
        environment = os.environ.copy()
        environment.pop('TZ', None)
        configure = ['cmake', '-S', str(work), '-B', str(work / 'build'),
                     '-DCMAKE_BUILD_TYPE=Debug']
        if arguments.qt_prefix:
            configure.append(f'-DCMAKE_PREFIX_PATH={arguments.qt_prefix}')
        subprocess.run(configure,
                       check=True, env=environment)
        command = ['cmake', '--build', str(work / 'build'), '--parallel', '3']
        if os.name != 'nt':
            command = ['nice', '-n', '10'] + command
        subprocess.run(command, check=True, env=environment)
        for target in ['hq_rotation', 'hq_rotation_timers']:
            subprocess.run([str(work / 'build' / target)], check=True,
                           env=environment)


if __name__ == '__main__':
    main()
