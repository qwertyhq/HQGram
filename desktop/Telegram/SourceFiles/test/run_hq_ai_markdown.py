#!/usr/bin/env python3
import argparse
import json
import pathlib
import shlex
import subprocess
import sys
import tempfile


parser = argparse.ArgumentParser()
parser.add_argument('--build-dir', type=pathlib.Path, required=True)
arguments = parser.parse_args()
root = pathlib.Path(__file__).resolve().parents[3]
source = root / 'Telegram/SourceFiles'
build = arguments.build_dir.resolve()
qt = sorted((root.parent / 'Libraries/local').glob('Qt-*'))[-1]
saved = build / 'compile_commands.json'
commands = json.loads(saved.read_text() if saved.exists() else subprocess.run(
    ['ninja', '-C', str(build), '-t', 'compdb'],
    check=True, capture_output=True, text=True).stdout)
command = next(entry for entry in commands
               if entry['file'].endswith('/boxes/about_box.cpp')
               and ' -c ' in entry['command'])
compile_args = shlex.split(command['command'])
if '-include-pch' in compile_args:
    compile_args = compile_args[:compile_args.index('-include-pch') - 1]
else:
    compile_args = compile_args[:compile_args.index('-o')]
compile_args = [argument.replace(str(build.parent / 'Telegram') + '/',
                                 str(root / 'Telegram') + '/')
                for argument in compile_args
                if not argument.startswith(('-DLANG_KEYS_SUBSET', '-DNDEBUG'))]
compile_args += ['-UNDEBUG', '-I' + str(root.parent / 'Libraries/local/include/tmarkdown')]
files = ['ayu/ai/hq_ai_markdown.cpp', 'test/test_hq_ai_markdown.cpp',
         'test/test_hq_ai_markdown_fakes.cpp', 'iv/iv_rich_page.cpp', 'iv/iv_rich_page_quote.cpp']
files += ['iv/markdown/iv_markdown_' + name + '.cpp'
          for name in ('parse', 'parse_convert', 'parse_finalize', 'parse_validate',
                       'math', 'document', 'prepare_serialize')]
files += ['../lib_ui/ui/text/text_entity.cpp']
with tempfile.TemporaryDirectory(prefix='hq-ai-markdown-') as name:
    work = pathlib.Path(name)
    objects = []
    for relative in files:
        obj = work / (pathlib.Path(relative).stem + '.o')
        objects.append(obj)
        subprocess.run(compile_args + ['-include', str(source / 'stdafx.h'),
                       '-ffunction-sections', '-fdata-sections',
                       '-c', str(source / relative), '-o', str(obj)],
                       cwd=build, check=True)
    linker_option = '-Wl,-dead_strip' if sys.platform == 'darwin' else '-Wl,--gc-sections'
    rust = root.parent / 'Libraries/local/lib/libtdesktop_rust.a'
    sources = ' '.join('"' + str(obj) + '"' for obj in objects)
    (work / 'CMakeLists.txt').write_text(f'''
cmake_minimum_required(VERSION 3.24)
project(hq_ai_markdown LANGUAGES CXX)
find_package(Qt6 REQUIRED COMPONENTS Core Gui Widgets Network)
add_executable(hq_ai_markdown {sources})
set_target_properties(hq_ai_markdown PROPERTIES LINKER_LANGUAGE CXX)
target_link_options(hq_ai_markdown PRIVATE {linker_option})
target_link_libraries(hq_ai_markdown PRIVATE
    Qt6::Core Qt6::Gui Qt6::Widgets Qt6::Network "{rust}")
''')
    subprocess.run(['cmake', '-S', str(work), '-B', str(work / 'build'),
                    '-DCMAKE_PREFIX_PATH=' + str(qt)], check=True)
    subprocess.run(['cmake', '--build', str(work / 'build'), '--parallel', '1'], check=True)
    subprocess.run([str(work / 'build/hq_ai_markdown')], check=True)
