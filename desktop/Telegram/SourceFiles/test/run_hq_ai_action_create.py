#!/usr/bin/env python3
import pathlib
import subprocess
import tempfile

root = pathlib.Path(__file__).resolve().parents[3]
source = root / 'Telegram/SourceFiles'
qt = sorted((root.parent / 'Libraries/local').glob('Qt-*'))[-1]
code = (source / 'ayu/ai/hq_ai_action_create.cpp').read_text()
pure = code[code.index('QString NormalizeCreateArguments'):code.index('QString PeerKey')]
tools = (source / 'ayu/ai/hq_ai_tools.cpp').read_text()
text = tools[tools.index('QString ToolMessageText'):tools.index('ToolArguments ParseToolArguments')]
with tempfile.TemporaryDirectory(prefix='hq-ai-create-') as name:
    work = pathlib.Path(name)
    (work / 'create_logic.cpp').write_text('''
#include <QtCore/QJsonArray>
#include <QtCore/QJsonObject>
#include <QtCore/QRegularExpression>
#include <QtCore/QSet>
#include <QtCore/QStringList>
#include <array>
#include <algorithm>
namespace HqAi {
''' + text + '\nnamespace {\n' + pure + '\n}\n}\n')
    (work / 'CMakeLists.txt').write_text(f'''
cmake_minimum_required(VERSION 3.24)
project(hq_ai_create LANGUAGES CXX)
set(CMAKE_CXX_STANDARD 20)
find_package(Qt6 REQUIRED COMPONENTS Core)
add_executable(hq_ai_create "{source}/test/test_hq_ai_action_create.cpp")
target_include_directories(hq_ai_create PRIVATE "{source}" "{work}")
target_link_libraries(hq_ai_create PRIVATE Qt6::Core)
''')
    subprocess.run(['cmake', '-S', str(work), '-B', str(work / 'build'),
                    '-DCMAKE_BUILD_TYPE=Debug', '-DCMAKE_PREFIX_PATH=' + str(qt)], check=True)
    subprocess.run(['cmake', '--build', str(work / 'build'), '--parallel', '1'], check=True)
    subprocess.run([str(work / 'build/hq_ai_create')], check=True)
