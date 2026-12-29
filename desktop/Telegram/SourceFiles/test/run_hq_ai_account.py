#!/usr/bin/env python3
from pathlib import Path
import subprocess
import tempfile

root = Path(__file__).resolve().parents[3]
qt = sorted((root.parent / 'Libraries/local').glob('Qt-*'))[-1]
source = root / 'Telegram/SourceFiles'
with tempfile.TemporaryDirectory(prefix='hq-account-') as name:
    work = Path(name)
    (work / 'CMakeLists.txt').write_text(f'''
cmake_minimum_required(VERSION 3.24)
project(account LANGUAGES CXX)
set(CMAKE_CXX_STANDARD 20)
find_package(Qt6 REQUIRED COMPONENTS Core Network)
find_package(OpenSSL REQUIRED)
add_executable(account "{source}/ayu/ai/hq_ai_account.cpp"
    "{source}/test/test_hq_ai_account.cpp")
target_compile_definitions(account PRIVATE OPENSSL_SUPPRESS_DEPRECATED)
target_include_directories(account PRIVATE "{source}" "{root}/Telegram/lib_rpl" "{root}/Telegram/lib_base"
    "{root}/Telegram/ThirdParty/GSL/include")
target_link_libraries(account PRIVATE Qt6::Core Qt6::Network OpenSSL::Crypto)
''')
    subprocess.run(['cmake', '-S', name, '-B', name, '-DCMAKE_BUILD_TYPE=Debug',
                    f'-DCMAKE_PREFIX_PATH={qt}'], check=True)
    subprocess.run(['nice', '-n', '10', 'cmake', '--build', name, '-j', '1'], check=True)
    subprocess.run([work / 'account'], timeout=30, check=True)
