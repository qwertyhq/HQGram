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
    with tempfile.TemporaryDirectory(prefix='hq-ai-messages-') as name:
        work = pathlib.Path(name)
        (work / 'CMakeLists.txt').write_text(f'''
cmake_minimum_required(VERSION 3.24)
project(hq_ai_messages LANGUAGES CXX)
set(CMAKE_CXX_STANDARD 20)
find_package(Qt6 REQUIRED COMPONENTS Core)
foreach(name messages commands reminder chat_list missed voice)
    add_executable(hq_ai_${{name}} "{source}/test/test_hq_ai_${{name}}.cpp")
    target_include_directories(hq_ai_${{name}} PRIVATE "{source}"
        "{root}/Telegram/ThirdParty/GSL/include")
    target_link_libraries(hq_ai_${{name}} PRIVATE Qt6::Core)
endforeach()
''')
        subprocess.run(['cmake', '-S', str(work), '-B', str(work / 'build'),
                        '-DCMAKE_BUILD_TYPE=Debug',
                        f'-DCMAKE_PREFIX_PATH={arguments.qt_prefix}'], check=True)
        command = ['cmake', '--build', str(work / 'build'), '--parallel', '2']
        if os.name != 'nt':
            command = ['nice', '-n', '10'] + command
        subprocess.run(command, check=True)
        for target in ('messages', 'commands', 'reminder', 'chat_list', 'missed', 'voice'):
            subprocess.run([str(work / f'build/hq_ai_{target}')], check=True)


if __name__ == '__main__':
    main()
