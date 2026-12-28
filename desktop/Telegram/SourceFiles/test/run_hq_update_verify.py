#!/usr/bin/env python3
import argparse
import pathlib
import subprocess
import tempfile


def main():
    parser = argparse.ArgumentParser()
    root = pathlib.Path(__file__).resolve().parents[3]
    candidates = sorted((root.parent / 'Libraries/local').glob('Qt-*'))
    parser.add_argument('--qt-prefix', type=pathlib.Path,
                        default=candidates[-1] if candidates else None)
    parser.add_argument('--openssl-prefix', type=pathlib.Path,
                        default=pathlib.Path('/opt/homebrew/opt/openssl@3'))
    arguments = parser.parse_args()
    if not arguments.qt_prefix:
        parser.error('--qt-prefix is required')
    source = root / 'Telegram/SourceFiles'
    with tempfile.TemporaryDirectory(prefix='hq-update-verify-') as name:
        work = pathlib.Path(name)
        private = work / 'test-private.pem'
        foreign = work / 'foreign-private.pem'
        public = work / 'test-public.pem'
        for path in [private, foreign]:
            subprocess.run(['openssl', 'genpkey', '-algorithm', 'RSA',
                            '-pkeyopt', 'rsa_keygen_bits:2048', '-out', str(path)],
                           check=True, stdout=subprocess.DEVNULL,
                           stderr=subprocess.DEVNULL)
            path.chmod(0o600)
        subprocess.run(['openssl', 'pkey', '-in', str(private), '-pubout',
                        '-out', str(public)], check=True)
        include = work / 'include/core'
        include.mkdir(parents=True)
        (include / 'update_hq_key.h').write_text(
            '#pragma once\nnamespace Core {\n'
            'inline constexpr char kHQPublicKey[] = R"key(' +
            public.read_text() + ')key";\n}\n')
        (work / 'CMakeLists.txt').write_text(f'''
cmake_minimum_required(VERSION 3.24)
project(hq_update_verify LANGUAGES CXX)
set(CMAKE_CXX_STANDARD 20)
find_package(Qt6 REQUIRED COMPONENTS Core)
find_package(OpenSSL REQUIRED COMPONENTS Crypto)
add_executable(hq_update_verify
    "{source}/core/update_hq_verify.cpp"
    "{source}/test/test_hq_update_verify.cpp")
target_include_directories(hq_update_verify PRIVATE "{work}/include" "{source}")
target_link_libraries(hq_update_verify PRIVATE Qt6::Core OpenSSL::Crypto)
add_executable(hq_update_cache
    "{source}/core/update_hq_verify.cpp"
    "{source}/test/test_hq_update_cache.cpp")
target_include_directories(hq_update_cache PRIVATE "{work}/include" "{source}")
target_link_libraries(hq_update_cache PRIVATE Qt6::Core OpenSSL::Crypto)
''')
        subprocess.run(['cmake', '-S', str(work), '-B', str(work / 'build'),
                        '-DCMAKE_BUILD_TYPE=Debug',
                        f'-DCMAKE_PREFIX_PATH={arguments.qt_prefix}',
                        f'-DOPENSSL_ROOT_DIR={arguments.openssl_prefix}'], check=True)
        subprocess.run(['cmake', '--build', str(work / 'build'), '--parallel', '2'],
                       check=True)
        subprocess.run([str(work / 'build/hq_update_verify'), str(private),
                        str(foreign)], check=True)
        subprocess.run([str(work / 'build/hq_update_cache'), str(private),
                        str(foreign)], check=True)


if __name__ == '__main__':
    main()
