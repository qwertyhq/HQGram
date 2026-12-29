#!/usr/bin/env python3
"""Run HQ media, archive and lock tests with --qt-prefix /path/to/Qt."""

import argparse
import os
import pathlib
import subprocess
import tempfile


def main():
    root = pathlib.Path(__file__).resolve().parents[3]
    local = root.parent / 'Libraries/local'
    candidates = sorted(local.glob('Qt-*'))
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--qt-prefix', type=pathlib.Path,
                        default=candidates[-1] if candidates else None)
    parser.add_argument('--jobs', type=int, choices=range(1, 7), default=1)
    arguments = parser.parse_args()
    source = root / 'Telegram/SourceFiles'
    with tempfile.TemporaryDirectory(prefix='hqgram-features-') as name:
        work = pathlib.Path(name)
        temporary = work / 'Файлы с пробелами'
        temporary.mkdir()
        environment = dict(os.environ)
        environment.pop('TZ', None)
        environment['TMPDIR'] = str(temporary)
        pkgconfig = local / 'lib/pkgconfig'
        if pkgconfig.is_dir():
            previous = environment.get('PKG_CONFIG_PATH', '')
            environment['PKG_CONFIG_PATH'] = str(pkgconfig) + (
                os.pathsep + previous if previous else '')
        (work / 'CMakeLists.txt').write_text(f'''
cmake_minimum_required(VERSION 3.24)
project(hq_features LANGUAGES C CXX)
set(CMAKE_CXX_STANDARD 20)
find_package(Qt6 REQUIRED COMPONENTS Core Gui)
find_package(PkgConfig REQUIRED)
pkg_check_modules(FFMPEG REQUIRED IMPORTED_TARGET libavformat libavcodec libswresample libavutil)
add_executable(hq_voice "{source}/ayu/hq_voice_convert.cpp" "{source}/test/test_hq_voice.cpp")
target_include_directories(hq_voice PRIVATE "{source}")
target_link_libraries(hq_voice PRIVATE Qt6::Core PkgConfig::FFMPEG)
add_executable(hq_graffiti "{source}/test/test_hq_graffiti.cpp")
target_include_directories(hq_graffiti PRIVATE "{source}")
target_link_libraries(hq_graffiti PRIVATE Qt6::Core Qt6::Gui)
qt_import_plugins(hq_graffiti INCLUDE Qt6::QWebpPlugin)
foreach(name IN ITEMS lock archive_policy)
    add_executable(hq_${{name}} "{source}/test/test_hq_${{name}}.cpp")
    target_include_directories(hq_${{name}} PRIVATE "{source}")
endforeach()
add_subdirectory("{source}/test/hq_archive_search" archive)
''', encoding='utf-8')
        configure = ['cmake', '-S', str(work), '-B', str(work / 'build'),
                     '-DCMAKE_BUILD_TYPE=Debug']
        if arguments.qt_prefix:
            configure.append(f'-DCMAKE_PREFIX_PATH={arguments.qt_prefix.resolve()}')
        subprocess.run(['nice', '-n', '10', *configure], env=environment, check=True)
        subprocess.run(['nice', '-n', '10', 'cmake', '--build', str(work / 'build'),
                        '--parallel', str(arguments.jobs)], env=environment, check=True)
        for name in ('hq_voice', 'hq_graffiti', 'hq_lock', 'hq_archive_policy',
                     'archive/hq_archive_search_test', 'archive/hq_archive_files_test',
                     'archive/hq_archive_budget_test', 'archive/hq_lock_storage_test',
                     'archive/hq_locked_export_test'):
            subprocess.run(['nice', '-n', '10', str(work / 'build' / name)],
                           env=environment, check=True, cwd=temporary)
            print(f'PASS {name} with a Unicode temporary path', flush=True)


if __name__ == '__main__':
    main()
