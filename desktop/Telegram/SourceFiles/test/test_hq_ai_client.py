#!/usr/bin/env python3
import json
import os
import re
import pathlib
import subprocess
import tempfile


def main():
    root = pathlib.Path(__file__).resolve().parents[3]
    source = root / 'Telegram/SourceFiles'
    schema_header = (source / 'ayu/ai/hq_ai_schema.h').read_text()
    schema = json.loads(re.search(r'R"schema\((.*?)\)schema"',
                                  schema_header, re.S).group(1))
    assert [tool['name'] for tool in schema['read']] == [
        'find_chats', 'sort_chats', 'preview_chats', 'read_messages', 'read_news', 'search_messages', 'scheduled_messages', 'app_state']
    canonical = root.parent.parent / 'ayugram-android/specs/assistant_tools.json'
    if canonical.exists():
        full = json.loads(canonical.read_text())
        assert schema == full
    qt = sorted((root.parent / 'Libraries/local').glob('Qt-*'))[-1]
    with tempfile.TemporaryDirectory(prefix='hq-ai-client-') as name:
        work = pathlib.Path(name)
        client = (source / 'ayu/ai/hq_ai_client.cpp').read_text()
        endpoint = 'u"https://api.openai.com"_q'
        assert client.count(endpoint) == 1
        client = client.replace(endpoint, 'HqAi::TestApiBase()')
        limit = 'constexpr auto kConnectTimeout = 30000;'
        assert client.count(limit) == 1
        client = client.replace(limit, 'constexpr auto kConnectTimeout = 700;')
        (work / 'hq_ai_client.cpp').write_text(client)
        stubs = work / 'stubs'
        (stubs / 'ayu/ai').mkdir(parents=True)
        (stubs / 'core').mkdir()
        (stubs / 'ayu/ai/hq_ai_account.h').write_text('''
#pragma once
#include <QtCore/QByteArray>
#include <QtCore/QString>
#include <functional>
class QObject;
namespace HqAi {
QString ModelSlug();
void SetModel(QString slug);
QString Effort();
void SetEffort(QString effort);
void WithToken(QObject *context,
    std::function<void(QByteArray, QString)> done);
}
''')
        (stubs / 'ayu/ai/hq_ai_text.h').write_text('''
#pragma once
#include <QtCore/QString>
namespace HqAi {
inline QString Text(const char *en, const char *) {
    return QString::fromUtf8(en);
}
}
''')
        (stubs / 'core/application.h').write_text('''
#pragma once
#include <QtNetwork/QNetworkProxy>
namespace MTP {
struct ProxyData {
    enum class Type { None, Socks5, Http };
    Type type = Type::None;
};
}
inline MTP::ProxyData ToDirectIpProxy(MTP::ProxyData value) { return value; }
inline QNetworkProxy ToNetworkProxy(MTP::ProxyData) { return {}; }
namespace Core {
struct Proxy {
    bool isEnabled() const { return false; }
    MTP::ProxyData selected() const { return {}; }
};
struct Settings { Proxy proxy() const { return {}; } };
struct AppObject { Settings settings() const { return {}; } };
inline AppObject App() { return {}; }
}
''')
        (stubs / 'core/core_settings.h').write_text('#pragma once\n')
        (work / 'test_endpoint.h').write_text('''
#include <QtCore/QString>
inline QString operator""_q(const char16_t *value, size_t size) {
    return QString::fromUtf16(value, size);
}
namespace HqAi { QString TestApiBase(); }
''')
        (work / 'CMakeLists.txt').write_text(f'''
cmake_minimum_required(VERSION 3.24)
project(hq_ai_client LANGUAGES CXX)
set(CMAKE_CXX_STANDARD 20)
find_package(Qt6 REQUIRED COMPONENTS Core Network)
add_executable(hq_ai_client "{work}/hq_ai_client.cpp"
    "{source}/ayu/ai/hq_ai_completions.cpp"
    "{source}/ayu/ai/hq_ai_endpoints.cpp"
    "{source}/test/test_hq_ai_client.cpp")
target_include_directories(hq_ai_client PRIVATE "{stubs}" "{source}"
    "{root}/Telegram/lib_rpl" "{root}/Telegram/lib_base"
    "{root}/Telegram/ThirdParty/GSL/include")
target_compile_options(hq_ai_client PRIVATE -include "{work}/test_endpoint.h")
target_link_libraries(hq_ai_client PRIVATE Qt6::Core Qt6::Network)
''')
        subprocess.run(['cmake', '-S', str(work), '-B', str(work / 'build'),
                        '-DCMAKE_BUILD_TYPE=Debug',
                        f'-DCMAKE_PREFIX_PATH={qt}'], check=True)
        prefix = [] if os.name == 'nt' else ['nice', '-n', '10']
        subprocess.run(prefix + ['cmake', '--build', str(work / 'build'),
                                '--parallel', '1'], check=True)
        subprocess.run(prefix + [str(work / 'build/hq_ai_client')], check=True)


if __name__ == '__main__':
    main()
