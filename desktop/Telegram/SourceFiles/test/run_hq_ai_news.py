#!/usr/bin/env python3
import pathlib
import subprocess
import tempfile

root = pathlib.Path(__file__).resolve().parents[3]
source = root / 'Telegram/SourceFiles'
qt = sorted((root.parent / 'Libraries/local').glob('Qt-*'))[-1]
with tempfile.TemporaryDirectory(prefix='hq-ai-news-') as name:
    work = pathlib.Path(name)
    stubs = work / 'stubs'
    for path in ('api/api_news_feed.h', 'api/api_news_settings.h', 'apiwrap.h',
                 'data/data_channel.h', 'data/data_chat_filters.h',
                 'data/data_folder.h', 'data/data_session.h', 'history/history.h',
                 'history/history_item.h', 'main/main_session.h'):
        target = stubs / path
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text('#pragma once\n#include "test_hq_ai_news_fakes.h"\n')
    (work / 'CMakeLists.txt').write_text(f'''
cmake_minimum_required(VERSION 3.24)
project(hq_ai_news LANGUAGES CXX)
set(CMAKE_CXX_STANDARD 20)
find_package(Qt6 REQUIRED COMPONENTS Core)
add_executable(hq_ai_news "{source}/ayu/ai/hq_ai_news.cpp" "{source}/test/test_hq_ai_news.cpp")
target_include_directories(hq_ai_news PRIVATE "{stubs}" "{source}/test" "{source}")
target_link_libraries(hq_ai_news PRIVATE Qt6::Core)
''')
    subprocess.run(['cmake', '-S', str(work), '-B', str(work / 'build'),
                    f'-DCMAKE_PREFIX_PATH={qt}'], check=True)
    subprocess.run(['cmake', '--build', str(work / 'build'), '--parallel', '1'], check=True)
    subprocess.run([str(work / 'build/hq_ai_news')], check=True)
