#!/usr/bin/env python3
import pathlib
import subprocess
import tempfile

root = pathlib.Path(__file__).resolve().parents[3]
qt = sorted((root.parent / 'Libraries/local').glob('Qt-*'))[-1]
with tempfile.TemporaryDirectory(prefix='hq-ai-send-') as name:
    work = pathlib.Path(name)
    (work / 'test.cpp').write_text('''
#include "ayu/ai/hq_ai_action_send_logic.h"
#include <cassert>
int main() {
    using namespace HqAi;
    const auto now = QDateTime(QDate(2026, 12, 29), QTime(18, 30));
    const auto send = QJsonObject{{"chat", "c1"}, {"text", "hi"},
        {"reply_to", QJsonValue()}, {"at", QJsonValue()}, {"attachments", QJsonArray()}};
    assert(ParseSendAction("send_message", send, now).error.isEmpty());
    auto bad = send;
    bad["text"] = QString(4097, 'x');
    assert(!ParseSendAction("send_message", bad, now).error.isEmpty());
    bad = send; bad["extra"] = true;
    assert(!ParseSendAction("send_message", bad, now).error.isEmpty());
    bad = send; bad["reply_to"] = 1.5;
    assert(!ParseSendAction("send_message", bad, now).error.isEmpty());
    bad = send; bad["at"] = "2026-12-29T18:29";
    assert(!ParseSendAction("send_message", bad, now).error.isEmpty());
    bad = send; bad["at"] = "2126-12-29T18:29";
    assert(!ParseSendAction("send_message", bad, now).error.isEmpty());
    bad = send; bad["chat"] = "c1 injected";
    assert(!ParseSendAction("send_message", bad, now).error.isEmpty());
    const auto remind = QJsonObject{{"text", "hello"}, {"at", "2026-12-29T17:00"}};
    const auto parsed = ParseSendAction("remind", remind, now);
    assert(parsed.error.isEmpty());
    assert(parsed.at == QDateTime(QDate(2026, 12, 30), QTime(9, 0)));
    assert(ParseSendAction("remind", {{"text", "hi"}, {"at", "tomorrow"}}, now).error.size());
    assert(ParseSendAction("send_message", {}, now).error.size());
    assert(ParseSendAction("send_message", send, now).text == "hi");
}
''')
    (work / 'CMakeLists.txt').write_text(f'''
cmake_minimum_required(VERSION 3.24)
project(hq_ai_send LANGUAGES CXX)
set(CMAKE_CXX_STANDARD 20)
find_package(Qt6 REQUIRED COMPONENTS Core)
add_executable(test test.cpp)
target_include_directories(test PRIVATE "{root}/Telegram/SourceFiles")
target_link_libraries(test PRIVATE Qt6::Core)
''')
    subprocess.run(['cmake', '-S', str(work), '-B', str(work / 'build'),
                    '-DCMAKE_BUILD_TYPE=Debug', '-DCMAKE_PREFIX_PATH=' + str(qt)], check=True)
    subprocess.run(['cmake', '--build', str(work / 'build'), '--parallel', '1'], check=True)
    subprocess.run([str(work / 'build/test')], check=True)
