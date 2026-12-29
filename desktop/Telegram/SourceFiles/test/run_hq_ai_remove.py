#!/usr/bin/env python3
import pathlib
import subprocess
import tempfile

root = pathlib.Path(__file__).resolve().parents[3]
source = root / 'Telegram/SourceFiles'
text = (source / 'ayu/ai/hq_ai_action_remove.cpp').read_text()
logic = text[text.index('QString RemoveArgsError('):text.index('QString Visible(')]
qt = sorted((root.parent / 'Libraries/local').glob('Qt-*'))[-1]
with tempfile.TemporaryDirectory(prefix='hq-ai-remove-') as name:
    work = pathlib.Path(name)
    (work / 'remove_logic.h').write_text(
        '#include <QtCore/QJsonArray>\n#include <QtCore/QJsonObject>\n'
        '#include <QtCore/QRegularExpression>\n#include <QtCore/QSet>\n#include <QtCore/QStringList>\n'
        'inline QString operator""_q(const char16_t *s, size_t n) '
        '{return QString::fromUtf16(s,n);}\n' + logic)
    (work / 'CMakeLists.txt').write_text(f'''
cmake_minimum_required(VERSION 3.24)
project(hq_ai_remove LANGUAGES CXX)
set(CMAKE_CXX_STANDARD 20)
find_package(Qt6 REQUIRED COMPONENTS Core)
add_executable(hq_ai_remove "{source}/test/test_hq_ai_remove.cpp")
target_include_directories(hq_ai_remove PRIVATE "{work}")
target_link_libraries(hq_ai_remove PRIVATE Qt6::Core)
''')
    subprocess.run(['cmake', '-S', str(work), '-B', str(work / 'build'),
                    '-DCMAKE_BUILD_TYPE=Debug', '-DCMAKE_PREFIX_PATH=' + str(qt)], check=True)
    subprocess.run(['cmake', '--build', str(work / 'build'), '--parallel', '1'], check=True)
    subprocess.run([str(work / 'build/hq_ai_remove')], check=True)
