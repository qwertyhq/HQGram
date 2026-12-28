#!/usr/bin/env python3
import argparse
import pathlib
import shlex
import subprocess
import tempfile


def main():
    parser = argparse.ArgumentParser()
    root = pathlib.Path(__file__).resolve().parents[3]
    parser.add_argument('--build-dir', type=pathlib.Path, default=root / 'out')
    args = parser.parse_args()
    build = args.build_dir.resolve()
    target = 'Telegram/CMakeFiles/Telegram.dir/SourceFiles/boxes/about_box.cpp.o'
    command = subprocess.check_output(
        ['ninja', '-t', 'commands', target], cwd=build, text=True).splitlines()[-1]
    compile_args = [part for part in shlex.split(command)
                    if not part.startswith('-DLANG_KEYS_SUBSET')]
    for flag in ['-MD', '-MT', '-MF', '-o', '-c']:
        index = compile_args.index(flag)
        del compile_args[index:index + (1 if flag == '-MD' else 2)]
    source = root / 'Telegram/SourceFiles'
    with tempfile.TemporaryDirectory(prefix='hq-archive-database-') as name:
        work = pathlib.Path(name)
        obj = work / 'database.o'
        result = subprocess.run(compile_args + [
            '-O1', '-c', str(source / 'test/hq_archive_database_test.cpp'),
            '-o', str(obj)], cwd=build)
        if result.returncode:
            return result.returncode
        (work / 'CMakeLists.txt').write_text(f'''cmake_minimum_required(VERSION 3.24)
project(hq_archive_database LANGUAGES C CXX)
set(CMAKE_CXX_STANDARD 20)
find_package(Qt6 REQUIRED COMPONENTS Core)
add_executable(hq_archive_database "{obj}"
    "{source}/ayu/features/archive/hq_archive_budget.cpp"
    "{source}/ayu/libs/sqlite/sqlite3.c")
set_source_files_properties("{obj}" PROPERTIES EXTERNAL_OBJECT TRUE GENERATED TRUE)
target_include_directories(hq_archive_database PRIVATE "{source}")
target_link_libraries(hq_archive_database PRIVATE Qt6::Core)
''')
        qt = sorted((root.parent / 'Libraries/local').glob('Qt-*'))[-1]
        for command in [
            ['cmake', '-S', str(work), '-B', str(work / 'build'),
             f'-DCMAKE_PREFIX_PATH={qt}'],
            ['cmake', '--build', str(work / 'build'), '--parallel', '1'],
            [str(work / 'build/hq_archive_database')],
        ]:
            result = subprocess.run(command)
            if result.returncode:
                return result.returncode
    return 0


if __name__ == '__main__':
    raise SystemExit(main())
