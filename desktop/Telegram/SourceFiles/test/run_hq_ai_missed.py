#!/usr/bin/env python3
import argparse
import pathlib
import subprocess
import tempfile


def main():
    root = pathlib.Path(__file__).resolve().parents[3]
    source = root / 'Telegram/SourceFiles'
    parser = argparse.ArgumentParser()
    versions = sorted((root.parent / 'Libraries/local').glob('Qt-*'))
    parser.add_argument('--qt-prefix', type=pathlib.Path, default=versions[-1] if versions else None)
    args = parser.parse_args()
    if not args.qt_prefix:
        parser.error('--qt-prefix is required')
    with tempfile.TemporaryDirectory(prefix='hq-ai-missed-') as directory:
        work = pathlib.Path(directory)
        stubs = work / 'stubs'
        for name in ('ayu/ai/hq_ai_account.h', 'ayu/ai/hq_ai_text.h',
                     'ayu/ai/hq_ai_digest.h', 'ayu/ai/hq_ai_news.h', 'ayu/hq_lock.h', 'base/invoke_queued.h',
                     'data/data_chat_filters.h', 'data/data_chat.h', 'data/data_channel.h',
                     'data/data_changes.h', 'data/data_peer.h',
                     'data/data_session.h', 'data/data_user.h', 'history/history.h',
                     'history/history_item.h', 'history/history_item_components.h',
                     'main/main_session.h'):
            path = stubs / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text('#pragma once\n#include "test_hq_ai_missed_fakes.h"\n')
        (work / 'CMakeLists.txt').write_text(f'''
cmake_minimum_required(VERSION 3.24)
project(hq_ai_missed LANGUAGES CXX)
set(CMAKE_CXX_STANDARD 20)
find_package(Qt6 REQUIRED COMPONENTS Core)
add_executable(hq_ai_missed
    "{source}/ayu/ai/hq_ai_digest_run.cpp"
    "{source}/test/test_hq_ai_missed_runtime.cpp")
target_include_directories(hq_ai_missed PRIVATE
    "{stubs}" "{source}/test" "{source}"
    "{root}/Telegram/lib_rpl" "{root}/Telegram/lib_base"
    "{root}/Telegram/ThirdParty/GSL/include")
target_compile_options(hq_ai_missed PRIVATE -Wno-deprecated-this-capture -UNDEBUG)
target_link_libraries(hq_ai_missed PRIVATE Qt6::Core)
''')
        subprocess.run(['cmake', '-S', str(work), '-B', str(work / 'build'),
                        '-DCMAKE_BUILD_TYPE=Debug', f'-DCMAKE_PREFIX_PATH={args.qt_prefix}'], check=True)
        subprocess.run(['cmake', '--build', str(work / 'build'), '--parallel', '1'], check=True)
        subprocess.run([str(work / 'build/hq_ai_missed')], check=True, timeout=180)


if __name__ == '__main__':
    main()
