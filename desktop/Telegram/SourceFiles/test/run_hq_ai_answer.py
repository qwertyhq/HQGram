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
    with tempfile.TemporaryDirectory(prefix='hq-ai-answer-') as directory:
        work = pathlib.Path(directory)
        stubs = work / 'stubs'
        files = {
            'lang/lang_keys.h': '',
            'ayu/ai/hq_ai_text.h': '''
#include <QtCore/QString>
#include <cstdlib>
using namespace Qt::StringLiterals;
#define Unexpected(text) std::abort()
[[nodiscard]] inline QString operator""_q(const char16_t *text, std::size_t size) {
    return QString::fromUtf16(text, qsizetype(size));
}
namespace HqAi {
[[nodiscard]] inline QString Text(const char *, const char *ru) {
    return QString::fromUtf8(ru);
}
}
''',
        }
        for name, text in files.items():
            path = stubs / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text('#pragma once\n' + text)
        (work / 'CMakeLists.txt').write_text(f'''
cmake_minimum_required(VERSION 3.24)
project(hq_ai_answer LANGUAGES CXX)
set(CMAKE_CXX_STANDARD 20)
find_package(Qt6 REQUIRED COMPONENTS Core)
add_executable(hq_ai_answer
    "{source}/ayu/ai/hq_ai_answer.cpp"
    "{source}/test/test_hq_ai_answer.cpp")
target_include_directories(hq_ai_answer PRIVATE
    "{stubs}" "{source}/test" "{source}"
    "{root}/Telegram/lib_rpl" "{root}/Telegram/lib_base"
    "{root}/Telegram/ThirdParty/GSL/include")
target_compile_options(hq_ai_answer PRIVATE -include "{stubs}/ayu/ai/hq_ai_text.h" -Wno-deprecated-this-capture -UNDEBUG)
target_link_libraries(hq_ai_answer PRIVATE Qt6::Core)
''')
        subprocess.run(['cmake', '-S', str(work), '-B', str(work / 'build'),
                        '-DCMAKE_BUILD_TYPE=Debug',
                        f'-DCMAKE_PREFIX_PATH={arguments.qt_prefix}'], check=True)
        subprocess.run(['cmake', '--build', str(work / 'build'),
                        '--parallel', '1'], check=True)
        subprocess.run([str(work / 'build/hq_ai_answer')], check=True, timeout=180)


if __name__ == '__main__':
    main()
