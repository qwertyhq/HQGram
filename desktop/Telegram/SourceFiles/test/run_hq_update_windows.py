#!/usr/bin/env python3
import argparse
from pathlib import Path
import subprocess
import tempfile


def main():
    root = Path(__file__).resolve().parents[3]
    candidates = sorted((root.parent / 'Libraries/local').glob('Qt-*'))
    parser = argparse.ArgumentParser()
    parser.add_argument('--qt-prefix', type=Path, default=candidates[-1] if candidates else None)
    args = parser.parse_args()
    if not args.qt_prefix:
        parser.error('--qt-prefix is required')
    source = root / 'Telegram/SourceFiles'
    with tempfile.TemporaryDirectory(prefix='hq-update-windows-') as name:
        work = Path(name)
        (work / 'CMakeLists.txt').write_text(f'''
cmake_minimum_required(VERSION 3.24)
project(hq_update_windows LANGUAGES CXX)
set(CMAKE_CXX_STANDARD 20)
find_package(Qt6 REQUIRED COMPONENTS Core)
add_executable(hq_update_windows "{source}/test/test_hq_update_windows.cpp")
target_include_directories(hq_update_windows PRIVATE "{source}")
target_link_libraries(hq_update_windows PRIVATE Qt6::Core)
''')
        subprocess.run(['cmake', '-S', str(work), '-B', str(work / 'build'),
                        '-DCMAKE_BUILD_TYPE=Debug',
                        f'-DCMAKE_PREFIX_PATH={args.qt_prefix}'], check=True)
        subprocess.run(['cmake', '--build', str(work / 'build'), '--parallel', '1'], check=True)
        subprocess.run([str(work / 'build/hq_update_windows')], check=True)


if __name__ == '__main__':
    main()
