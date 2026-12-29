#!/usr/bin/env python3
import pathlib
import subprocess
import tempfile

root = pathlib.Path(__file__).resolve().parents[3]
source = root / 'Telegram/SourceFiles'
qt = sorted((root.parent / 'Libraries/local').glob('Qt-*'))[-1]
with tempfile.TemporaryDirectory(prefix='hq-ai-action-digest-') as name:
    work = pathlib.Path(name)
    stubs = work / 'stubs'
    for path in ('ayu/ai/hq_ai_digest.h', 'ayu/ai/hq_ai_account.h',
                 'ayu/ai/hq_ai_text.h', 'data/data_chat_filters.h',
                 'data/data_channel.h', 'data/data_peer.h', 'data/data_session.h',
                 'dialogs/dialogs_main_list.h', 'dialogs/dialogs_row.h',
                 'history/history.h', 'main/main_session.h'):
        target = stubs / path
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text('#pragma once\n#include "test_hq_ai_action_digest_fakes.h"\n')
    (work / 'CMakeLists.txt').write_text(f'''
cmake_minimum_required(VERSION 3.24)
project(hq_ai_action_digest LANGUAGES CXX)
set(CMAKE_CXX_STANDARD 20)
find_package(Qt6 REQUIRED COMPONENTS Core)
add_executable(hq_ai_action_digest_runtime
    "{source}/ayu/ai/hq_ai_action_digest.cpp"
    "{source}/test/test_hq_ai_action_digest_runtime.cpp")
target_include_directories(hq_ai_action_digest_runtime PRIVATE
    "{stubs}" "{source}/test" "{source}")
target_link_libraries(hq_ai_action_digest_runtime PRIVATE Qt6::Core)
''')
    subprocess.run(['cmake', '-S', str(work), '-B', str(work / 'build'),
                    f'-DCMAKE_PREFIX_PATH={qt}'], check=True)
    subprocess.run(['cmake', '--build', str(work / 'build'), '--parallel', '1'], check=True)
    subprocess.run([str(work / 'build/hq_ai_action_digest_runtime')], check=True)
