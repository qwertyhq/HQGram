#!/usr/bin/env python3
"""Exercise HQGram settings with Qt Core, without launching the client."""
import argparse
from pathlib import Path
import subprocess
import tempfile


root = Path(__file__).resolve().parents[3]
source = root / 'Telegram/SourceFiles'
settings = (source / 'ayu/ayu_settings.cpp').read_text(encoding='utf-8')
prefixes = sorted((root.parent / 'Libraries/local').glob('Qt-*'))
parser = argparse.ArgumentParser()
parser.add_argument('--qt-prefix', type=Path, default=prefixes[-1] if prefixes else None)
options = parser.parse_args()


def section(start, end):
    offset = settings.index(start)
    return settings[offset:settings.index(end, offset)]


with tempfile.TemporaryDirectory(prefix='hq-settings-') as name:
    work = Path(name)
    (work / 'settings.inc').write_text(''.join((
        'namespace {\n',
        section('bool InvalidSettingsValue', 'void GhostModeAccountSettings::setSendReadStories('),
        section('void to_json(nlohmann::json &j, const GhostMode', 'void MessageShotSettings::'),
        section('void to_json(nlohmann::json &j, const MessageShot', 'AyuSettings::AyuSettings()'),
        section('AyuSettings &AyuSettings::getInstance()', 'void AyuSettings::reset()'),
        section('GhostModeAccountSettings &AyuSettings::ghost(uint64', 'GhostModeAccountSettings &AyuSettings::ghost()'),
        section('void AyuSettings::validate()', 'void AyuSettings::setSaveDeletedMessages('),
        settings[settings.index('void to_json(nlohmann::json &j, const AyuSettings'):],
    )), encoding='utf-8')
    (work / 'CMakeLists.txt').write_text(f'''
cmake_minimum_required(VERSION 3.24)
project(hq_settings LANGUAGES CXX)
set(CMAKE_CXX_STANDARD 20)
find_package(QT NAMES Qt6 Qt5 REQUIRED COMPONENTS Core)
find_package(Qt${{QT_VERSION_MAJOR}} REQUIRED COMPONENTS Core)
add_executable(hq_settings "{source.as_posix()}/test/test_hq_settings.cpp")
target_include_directories(hq_settings PRIVATE "." "{source.as_posix()}"
    "{root.as_posix()}/Telegram/lib_rpl" "{root.as_posix()}/Telegram/lib_base"
    "{root.as_posix()}/Telegram/lib_ui" "{root.as_posix()}/Telegram/ThirdParty/GSL/include")
target_link_libraries(hq_settings PRIVATE Qt${{QT_VERSION_MAJOR}}::Core)
enable_testing()
foreach(scenario missing damaged partial unreadable legacy newer ghost global)
    add_test(NAME ${{scenario}} COMMAND hq_settings ${{scenario}})
endforeach()
''', encoding='utf-8')
    build = work / 'build'
    configure = ['cmake', '-S', work, '-B', build, '-DCMAKE_BUILD_TYPE=Debug']
    if options.qt_prefix:
        configure.append(f'-DCMAKE_PREFIX_PATH={options.qt_prefix}')
    subprocess.run(configure, check=True)
    subprocess.run(['cmake', '--build', build, '--config', 'Debug', '--parallel', '1'], check=True)
    subprocess.run(['ctest', '--test-dir', build, '-C', 'Debug', '--output-on-failure'], check=True)
