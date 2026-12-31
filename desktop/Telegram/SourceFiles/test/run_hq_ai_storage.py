#!/usr/bin/env python3
"""Exercise the actual domain methods on a synthetic local key in a temporary directory."""
import argparse
from pathlib import Path
import shlex
import subprocess
import tempfile

root = Path(__file__).resolve().parents[3]
source = root / 'Telegram/SourceFiles'
parser = argparse.ArgumentParser()
parser.add_argument('--build-dir', type=Path, default=root / 'out')
build = parser.parse_args().build_dir.resolve()
target = 'Telegram/CMakeFiles/Telegram.dir/SourceFiles/boxes/about_box.cpp.o'
command = subprocess.check_output(['ninja', '-t', 'commands', target],
                                  cwd=build, text=True).splitlines()[-1]
args = shlex.split(command)
args = [x.replace(str(build.parent / 'Telegram') + '/', str(root / 'Telegram') + '/')
        for x in args[:args.index('-include-pch') - 1]
        if not x.startswith('-DLANG_KEYS_SUBSET')]
domain = (source / 'storage/storage_domain.cpp').read_text()
utils = (source / 'storage/details/storage_file_utilities.cpp').read_text()
core = (source / 'core/utils.cpp').read_text()


def function(text, start):
    offset = text.index(start)
    return text[offset:text.index('\n}', offset) + 2] + '\n'


code = '''
#include "storage/details/storage_file_utilities.h"
#include "storage/serialize_common.h"
#include "base/random.h"
#include "mtproto/mtproto_auth_key.cpp"
#include <openssl/rand.h>
#include <QtCore/QSaveFile>
#include <QtCore/QTemporaryDir>
#undef LOG
#define LOG(message) do {} while (false)
void base::RandomFill(bytes::span data) {
    if (RAND_bytes(reinterpret_cast<unsigned char*>(data.data()), data.size()) != 1) abort();
}
''' + function(core, 'int32 *hashSha1(') + '''
namespace Storage::details {
''' + utils[utils.index('EncryptedDescriptor::EncryptedDescriptor()'):
            utils.index('FileWriteDescriptor::FileWriteDescriptor(')] + ''.join(
    function(utils, name) for name in ('bool CheckStreamStatus(',
                                        'QByteArray PrepareEncrypted(', 'bool DecryptLocal(')) + '''
}
using namespace Storage::details;
struct Domain {
    QTemporaryDir directory;
    QString _dataName = u"fixture"_q;
    MTP::AuthKeyPtr _localKey;
    QString BaseGlobalPath() const { return directory.path() + '/'; }
    QByteArray readAssistant() const;
    Fn<bool(const QByteArray&)> assistantWriter() const;
};
''' + function(domain, 'QByteArray Domain::readAssistant(') + function(
    domain, 'Fn<bool(const QByteArray&)> Domain::assistantWriter(') + '''
int main() {
    Domain domain;
    if (!domain.directory.isValid()) return 1;
    auto bytes = MTP::AuthKey::Data();
    base::RandomFill(bytes.data(), bytes.size());
    domain._localKey = std::make_shared<MTP::AuthKey>(bytes);
    const auto token = QByteArray("synthetic-secret@example.invalid test-access test-refresh");
    if (!domain.assistantWriter()(token) || domain.readAssistant() != token) return 2;
    auto file = QFile(domain.BaseGlobalPath() + u"hq_ai_fixture"_q);
    if (!file.open(QIODevice::ReadOnly)) return 3;
    const auto data = file.readAll();
    file.close();
    if (data.contains("test-access") || data.contains("example.invalid")) return 4;
    base::RandomFill(bytes.data(), bytes.size());
    domain._localKey = std::make_shared<MTP::AuthKey>(bytes);
    if (!domain.readAssistant().isEmpty()) return 5;
    if (!domain.assistantWriter()({}) || file.exists()) return 6;
}
'''
qt = sorted((root.parent / 'Libraries/local').glob('Qt-*'))[-1]
with tempfile.TemporaryDirectory(prefix='hq-ai-storage-') as name:
    work = Path(name)
    (work / 'test.cpp').write_text(code)
    obj = work / 'test.o'
    subprocess.run(['nice', '-n', '10'] + args + ['-include', source / 'stdafx.h',
                   '-O1', '-c', work / 'test.cpp', '-o', obj], cwd=build, check=True)
    (work / 'CMakeLists.txt').write_text(f'''
cmake_minimum_required(VERSION 3.24)
project(storage_test LANGUAGES CXX)
find_package(Qt6 REQUIRED COMPONENTS Core)
find_package(OpenSSL REQUIRED)
add_executable(storage_test "{obj}")
set_target_properties(storage_test PROPERTIES LINKER_LANGUAGE CXX)
target_link_libraries(storage_test PRIVATE Qt6::Core OpenSSL::Crypto)
target_link_options(storage_test PRIVATE -Wl,-dead_strip)
''')
    subprocess.run(['cmake', '-S', name, '-B', name, '-DCMAKE_BUILD_TYPE=Debug',
                    f'-DCMAKE_PREFIX_PATH={qt}'], check=True)
    subprocess.run(['nice', '-n', '10', 'cmake', '--build', name, '-j', '1'], check=True)
    subprocess.run([work / 'storage_test'], check=True)
