#!/usr/bin/env python3
"""Run the verifier and its tests unchanged from the two published trees."""

import argparse
import hashlib
import os
from pathlib import Path
import subprocess
import tempfile


PREVIOUS = {
    7540300: 'e42df78d9b6459f5a1b58dacd0ce95b4dc0de6cb',
    7540400: '47e751e81b9e912ed827c1ea2a2987c9f738adf0',
}


def main():
    root = Path(__file__).resolve().parents[3]
    candidates = sorted((root.parent / 'Libraries/local').glob('Qt-*'))
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--qt-prefix', type=Path,
                        default=candidates[-1] if candidates else None)
    parser.add_argument('--openssl-prefix', type=Path)
    arguments = parser.parse_args()
    os.environ.pop('TZ', None)
    for build, revision in PREVIOUS.items():
        print('Testing', build, flush=True)
        check(root, arguments, revision)


def check(root, arguments, revision):
    with tempfile.TemporaryDirectory(prefix='hq-update-previous-') as name:
        work = Path(name)
        include = work / 'include/core'
        include.mkdir(parents=True)
        for original, destination in (
                ('core/update_hq_verify.cpp', work / 'previous_verify.cpp'),
                ('core/update_hq_verify.h', include / 'update_hq_verify.h'),
                ('test/test_hq_update_verify.cpp', work / 'previous_test_hq_update_verify.cpp')):
            data = subprocess.run(
                ['git', 'show', revision + ':Telegram/SourceFiles/' + original],
                cwd=root, check=True, capture_output=True).stdout
            destination.write_bytes(data)
            print('Unchanged', original, hashlib.sha256(data).hexdigest(), flush=True)
        private = work / 'private.pem'
        foreign = work / 'foreign.pem'
        public = work / 'public.pem'
        for path in (private, foreign):
            subprocess.run(['openssl', 'genpkey', '-algorithm', 'RSA',
                            '-pkeyopt', 'rsa_keygen_bits:2048', '-out', str(path)],
                           check=True, capture_output=True)
            path.chmod(0o600)
        subprocess.run(['openssl', 'pkey', '-in', str(private), '-pubout',
                        '-out', str(public)], check=True, capture_output=True)
        (include / 'update_hq_key.h').write_text(
            '#pragma once\nnamespace Core {\n'
            'inline constexpr char kHQPublicKey[] = R"key(' + public.read_text()
            + ')key";\n}\n', encoding='ascii')
        test = root / 'Telegram/SourceFiles/test/test_hq_update_previous.cpp'
        (work / 'CMakeLists.txt').write_text(f'''
cmake_minimum_required(VERSION 3.24)
project(hq_update_previous LANGUAGES CXX)
set(CMAKE_CXX_STANDARD 20)
find_package(Qt6 REQUIRED COMPONENTS Core)
find_package(OpenSSL REQUIRED COMPONENTS Crypto)
add_executable(hq_update_previous "{work}/previous_verify.cpp" "{test}")
target_include_directories(hq_update_previous PRIVATE "{work}/include" "{work}")
target_link_libraries(hq_update_previous PRIVATE Qt6::Core OpenSSL::Crypto)
''', encoding='utf-8')
        command = ['cmake', '-S', str(work), '-B', str(work / 'build'),
                   '-DCMAKE_BUILD_TYPE=Debug']
        if arguments.qt_prefix:
            command.append(f'-DCMAKE_PREFIX_PATH={arguments.qt_prefix}')
        if arguments.openssl_prefix:
            command.append(f'-DOPENSSL_ROOT_DIR={arguments.openssl_prefix}')
        subprocess.run(command, check=True)
        subprocess.run(['cmake', '--build', str(work / 'build'), '--parallel', '2'],
                       check=True)
        subprocess.run([str(work / 'build/hq_update_previous'), str(private), str(foreign)],
                       check=True)


if __name__ == '__main__':
    main()
