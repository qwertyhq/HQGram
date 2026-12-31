#!/usr/bin/env python3
import argparse
import pathlib
import subprocess
import tempfile


def main():
    root = pathlib.Path(__file__).resolve().parents[3]
    source = root / 'Telegram/SourceFiles'
    candidates = sorted((root.parent / 'Libraries/local').glob('Qt-*'))
    parser = argparse.ArgumentParser()
    parser.add_argument('--qt-prefix', type=pathlib.Path,
                        default=candidates[-1] if candidates else None)
    arguments = parser.parse_args()
    if not arguments.qt_prefix:
        parser.error('--qt-prefix is required')
    with tempfile.TemporaryDirectory(prefix='hq-ai-sort-') as directory:
        work = pathlib.Path(directory)
        stubs = work / 'stubs'
        for name in ('ayu/ai/hq_ai_account.h', 'ayu/ai/hq_ai_text.h',
                     'ayu/hq_lock.h', 'base/invoke_queued.h',
                     'data/data_peer.h', 'data/data_session.h',
                     'data/data_changes.h', 'history/history.h',
                     'history/history_item.h', 'main/main_account.h',
                     'main/main_domain.h', 'main/main_session.h'):
            path = stubs / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text('#pragma once\n#include "test_hq_ai_dialog_fakes.h"\n')
        tools = (source / 'ayu/ai/hq_ai_tools.cpp').read_text()
        text = tools[tools.index('QString ToolText('):tools.index('ToolArguments ParseToolArguments(')]
        (work / 'text.cpp').write_text('#include "ayu/ai/hq_ai_tools.h"\n'
                                       '#include <QtCore/QRegularExpression>\n'
                                       'namespace HqAi {\n' + text + '}\n')
        (stubs / 'ayu/ai/hq_ai_background.h').write_text(
            (source / 'test/test_hq_ai_background_fakes.h').read_text())
        (work / 'CMakeLists.txt').write_text(f'''
cmake_minimum_required(VERSION 3.24)
project(hq_ai_sort LANGUAGES CXX)
set(CMAKE_CXX_STANDARD 20)
find_package(Qt6 REQUIRED COMPONENTS Core)
add_executable(hq_ai_sort text.cpp
    "{source}/ayu/ai/hq_ai_sort.cpp"
    "{source}/test/test_hq_ai_sort.cpp")
target_include_directories(hq_ai_sort PRIVATE
    "{stubs}" "{source}/test" "{source}"
    "{root}/Telegram/lib_rpl" "{root}/Telegram/lib_base"
    "{root}/Telegram/ThirdParty/GSL/include")
target_compile_options(hq_ai_sort PRIVATE -Wno-deprecated-this-capture -UNDEBUG)
target_link_libraries(hq_ai_sort PRIVATE Qt6::Core)
''')
        subprocess.run(['cmake', '-S', str(work), '-B', str(work / 'build'),
                        '-DCMAKE_BUILD_TYPE=Debug',
                        f'-DCMAKE_PREFIX_PATH={arguments.qt_prefix}'], check=True)
        subprocess.run(['cmake', '--build', str(work / 'build'),
                        '--parallel', '1'], check=True)
        subprocess.run([str(work / 'build/hq_ai_sort')], check=True, timeout=180)


if __name__ == '__main__':
    main()
