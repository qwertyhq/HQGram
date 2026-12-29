#!/usr/bin/env python3
import argparse
import pathlib
import subprocess
import tempfile

root = pathlib.Path(__file__).resolve().parents[3]
source = root / 'Telegram/SourceFiles'
qt = sorted((root.parent / 'Libraries/local').glob('Qt-*'))[-1]
parser = argparse.ArgumentParser()
parser.add_argument('--red', action='store_true')
arguments = parser.parse_args()
with tempfile.TemporaryDirectory(prefix='hq-ai-folder-') as name:
    work = pathlib.Path(name)
    stubs = work / 'stubs'
    for rel in ('apiwrap.h', 'ayu/ai/hq_ai_tools.h', 'ayu/ai/hq_ai_text.h',
                'data/data_chat_filters.h', 'data/data_premium_limits.h', 'data/data_user.h',
                'ui/emoji_config.h',
                'data/data_session.h', 'dialogs/dialogs_main_list.h', 'dialogs/dialogs_row.h',
                'history/history.h', 'main/main_session.h',
                'mtproto/mtproto_response.h'):
        target = stubs / rel
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text('#pragma once\n#include "test_hq_ai_action_folder_fakes.h"\n')
    production = source / 'ayu/ai/hq_ai_action_folder.cpp'
    if arguments.red:
        production = work / 'unimplemented.cpp'
        production.write_text('''#include "test_hq_ai_action_folder_fakes.h"
namespace HqAi {
QString PrepareFolder(Main::Session*, const ToolLabels&, ActionCard&) { return {}; }
void SubmitFolder(Main::Session*, ActionCard, ActionDone done) { done({true}); }
}
''')
    (work / 'CMakeLists.txt').write_text(f'''
cmake_minimum_required(VERSION 3.24)
project(hq_ai_action_folder LANGUAGES CXX)
set(CMAKE_CXX_STANDARD 20)
find_package(Qt6 REQUIRED COMPONENTS Core)
add_executable(test "{production}" "{source}/test/test_hq_ai_action_folder.cpp")
target_include_directories(test PRIVATE "{stubs}" "{source}/test" "{source}")
target_link_libraries(test PRIVATE Qt6::Core)
''')
    subprocess.run(['cmake', '-S', str(work), '-B', str(work / 'build'),
                    '-DCMAKE_BUILD_TYPE=Debug', '-DCMAKE_PREFIX_PATH=' + str(qt)], check=True)
    subprocess.run(['cmake', '--build', str(work / 'build'), '--parallel', '1'], check=True)
    subprocess.run([str(work / 'build/test')], check=True)
