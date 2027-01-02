#!/usr/bin/env python3
import argparse
import os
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
    with tempfile.TemporaryDirectory(prefix='hq-ai-dialog-') as directory:
        work = pathlib.Path(directory)
        stubs = work / 'stubs'
        for name in ('ayu/ai/hq_ai_account.h', 'ayu/ai/hq_ai_text.h',
                     'window/window_session_controller.h', 'ayu/hq_lock.h', 'base/invoke_queued.h',
                     'data/data_peer.h', 'data/data_session.h', 'data/data_chat_filters.h',
                     'data/data_changes.h', 'history/history.h',
                     'history/history_item.h', 'main/main_account.h',
                     'main/main_domain.h', 'main/main_session.h'):
            path = stubs / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text('#pragma once\n#include "test_hq_ai_dialog_fakes.h"\n')
        (stubs / 'ayu/ai/hq_ai_background.h').write_text(
            (source / 'test/test_hq_ai_background_fakes.h').read_text())
        (work / 'CMakeLists.txt').write_text(f'''
cmake_minimum_required(VERSION 3.24)
project(hq_ai_dialog LANGUAGES CXX)
set(CMAKE_CXX_STANDARD 20)
find_package(Qt6 REQUIRED COMPONENTS Core)
add_executable(hq_ai_dialog "{source}/test/test_hq_ai_dialog.cpp")
target_include_directories(hq_ai_dialog PRIVATE "{source}")
target_link_libraries(hq_ai_dialog PRIVATE Qt6::Core)
add_executable(hq_ai_action_messages "{source}/test/test_hq_ai_action_messages.cpp")
target_include_directories(hq_ai_action_messages PRIVATE "{source}")
add_executable(hq_ai_send_files "{source}/test/test_hq_ai_send_files.cpp")
target_include_directories(hq_ai_send_files PRIVATE "{source}")
target_link_libraries(hq_ai_send_files PRIVATE Qt6::Core)
add_executable(hq_ai_organize "{source}/test/test_hq_ai_organize.cpp")
target_include_directories(hq_ai_organize PRIVATE "{source}")
target_link_libraries(hq_ai_organize PRIVATE Qt6::Core)
foreach(name digest action_digest digest_run)
    add_executable(hq_ai_${{name}} "{source}/test/test_hq_ai_${{name}}.cpp")
    target_include_directories(hq_ai_${{name}} PRIVATE "{source}")
    target_link_libraries(hq_ai_${{name}} PRIVATE Qt6::Core)
endforeach()
add_executable(hq_ai_mascot "{source}/test/test_hq_ai_mascot.cpp")
target_include_directories(hq_ai_mascot PRIVATE "{source}"
    "{root}/Telegram/lib_rpl" "{root}/Telegram/lib_base"
    "{root}/Telegram/ThirdParty/GSL/include")
add_executable(hq_ai_dialog_runtime
    "{source}/ayu/ai/hq_ai_sort.cpp"
    "{source}/ayu/ai/hq_ai_digest.cpp"
    "{source}/ayu/ai/hq_ai_dialog.cpp"
    "{source}/ayu/ai/hq_ai_action.cpp"
    "{source}/test/test_hq_ai_dialog_runtime.cpp")
target_include_directories(hq_ai_dialog_runtime PRIVATE
    "{stubs}" "{source}/test" "{source}"
    "{root}/Telegram/lib_rpl" "{root}/Telegram/lib_base"
    "{root}/Telegram/ThirdParty/GSL/include")
target_compile_options(hq_ai_dialog_runtime PRIVATE -Wno-deprecated-this-capture)
target_link_libraries(hq_ai_dialog_runtime PRIVATE Qt6::Core)
''')
        subprocess.run(['cmake', '-S', str(work), '-B', str(work / 'build'),
                        '-DCMAKE_BUILD_TYPE=Debug',
                        f'-DCMAKE_PREFIX_PATH={arguments.qt_prefix}'], check=True)
        prefix = [] if os.name == 'nt' else ['nice', '-n', '10']
        subprocess.run(prefix + ['cmake', '--build', str(work / 'build'),
                                '--parallel', '1'], check=True)
        for name in ('hq_ai_dialog', 'hq_ai_digest', 'hq_ai_action_digest', 'hq_ai_digest_run', 'hq_ai_send_files', 'hq_ai_organize', 'hq_ai_action_messages', 'hq_ai_mascot', 'hq_ai_dialog_runtime'):
            subprocess.run(prefix + [str(work / f'build/{name}')], check=True)


if __name__ == '__main__':
    main()
