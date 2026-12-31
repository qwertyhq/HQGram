#!/usr/bin/env python3
import pathlib
import subprocess
import tempfile

root = pathlib.Path(__file__).resolve().parents[3]
source = root / 'Telegram/SourceFiles'
qt = sorted((root.parent / 'Libraries/local').glob('Qt-*'))[-1]
with tempfile.TemporaryDirectory(prefix='hq-report-') as name:
    work = pathlib.Path(name)
    (work / 'CMakeLists.txt').write_text(f'''
cmake_minimum_required(VERSION 3.24)
project(hq_report LANGUAGES CXX)
set(CMAKE_CXX_STANDARD 20)
find_package(Qt6 REQUIRED COMPONENTS Core)
add_executable(hq_report "{source}/ayu/report/hq_report_data.cpp"
    "{source}/ayu/report/hq_report_native.cpp" "{source}/test/test_hq_report.cpp")
target_include_directories(hq_report PRIVATE "{source}"
    "{root}/Telegram/ThirdParty/GSL/include")
target_link_libraries(hq_report PRIVATE Qt6::Core)
''')
    subprocess.run(['cmake', '-S', str(work), '-B', str(work / 'build'),
                    '-DCMAKE_BUILD_TYPE=Debug', '-DCMAKE_PREFIX_PATH=' + str(qt)], check=True)
    subprocess.run(['cmake', '--build', str(work / 'build'), '--parallel', '1'], check=True)
    subprocess.run([str(work / 'build/hq_report')], check=True)
