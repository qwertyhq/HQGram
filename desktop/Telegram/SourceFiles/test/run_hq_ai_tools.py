#!/usr/bin/env python3
import pathlib
import subprocess
import tempfile

FAKES = r'''#pragma once
#include "ayu/ai/hq_ai_tools.h"
#include <QtCore/QRegularExpression>
#include <algorithm>
#include <array>
#include <map>
#include <set>
#include <vector>
#include <functional>
#include <ranges>
#include <memory>
#include <utility>

template <typename T> using not_null = T;
namespace ranges {
using std::ranges::find;
template <typename Range, typename Value>
bool contains(const Range &range, const Value &value) { return find(range, value) != std::end(range); }
}
inline QString operator""_q(const char16_t *value, std::size_t count) {
 return QString::fromUtf16(value, int(count));
}
struct MsgId {
 std::int64_t bare = 0;
 MsgId(std::int64_t value = 0) : bare(value) {}
 auto operator<=>(const MsgId &) const = default;
};
struct HistoryMessageEdited { int date = 0; };
struct PeerData;
struct UserData;
struct ChannelData;
namespace Main { class Session; }
namespace Ayu { inline bool UseRussian() { return false; } }
struct Text { QString text; };
struct PeerData {
 QString title;
 QString description;
 const QString &about() const { return description; }
 UserData *user = nullptr;
 ChannelData *channel = nullptr;
 bool broadcast = false;
 bool self = false;
 UserData *asUser() const { return user; }
 ChannelData *asChannel() const { return channel; }
 bool isBroadcast() const { return broadcast; }
 bool isSelf() const { return self; }
 QString name() const { return title; }
};
struct UserData : PeerData {
 bool bot = false;
 bool contact = false;
 bool isBot() const { return bot; }
 bool isContact() const { return contact; }
};
struct ChannelData : PeerData {
 bool member = false;
 QString handle;
 bool amIn() const { return member; }
 bool isForbidden() const { return false; }
 QString username() const { return handle; }
};
class HistoryItem {
public:
 MsgId id;
 History *source = nullptr;
 PeerData *sender = nullptr;
 QString text;
 int when = 100;
 bool allowed = true;
 bool scheduled = false;
 HistoryMessageEdited revision;
 template <typename T> const T *Get() const { return revision.date ? &revision : nullptr; }
 Text originalText() const { return {text}; }
 Text notificationText() const { return {text}; }
 PeerData *author() const { return sender; }
 int date() const { return when; }
};
namespace HistoryView {
struct Element {
 HistoryItem *item = nullptr;
 HistoryItem *data() const { return item; }
};
}
struct HistoryBlock { std::vector<HistoryView::Element*> messages; };
namespace Dialogs {
struct Row {
 History *value = nullptr;
 const Row &key() const { return *this; }
 History *history() const { return value; }
};
struct MainList {
 std::vector<Row*> rows;
 const std::vector<Row*> *indexed() const { return &rows; }
};
}
namespace Data {
struct Folder {
 static constexpr int kId = 1;
 Dialogs::MainList rows;
 Dialogs::MainList *chatsList() { return &rows; }
};
struct ChatFilter {
 int number = 0;
 Text title;
 std::set<History*> chats;
 int id() const { return number; }
 Text titleText() const { return title; }
 bool contains(History *history) const { return chats.contains(history); }
};
struct Filters {
 std::vector<ChatFilter> values;
 const std::vector<ChatFilter> &list() const { return values; }
};
struct Session {
 Dialogs::MainList rows;
 Folder archive;
 Filters filters;
 std::vector<UserData*> contacts;
 std::map<UserData*, History*> users;
 std::map<std::pair<PeerData*, std::int64_t>, HistoryItem*> messages;
 Dialogs::MainList *chatsList() { return &rows; }
 Folder *folderLoaded(int) { return &archive; }
 Filters &chatsFilters() { return filters; }
 template <typename Callback> void enumerateUsers(Callback callback) {
  for (const auto user : contacts) callback(user);
 }
 struct Pointer { History *value; History *get() const { return value; } };
 Pointer history(UserData *user) { return {users.at(user)}; }
 HistoryItem *message(PeerData *peer, MsgId id) {
  const auto found = messages.find({peer, id.bare});
  return found == messages.end() ? nullptr : found->second;
 }
};
}
namespace Main {
class Session {
public:
 Data::Session storage;
 bool complete = true;
 Data::Session &data() { return storage; }
};
}
class History {
public:
 PeerData *peer = nullptr;
 Main::Session *parent = nullptr;
 bool allowed = true;
 bool bottom = false;
 bool top = false;
 bool silent = false;
 int unread = 0;
 int time = 0;
 Data::Folder *archive = nullptr;
 HistoryItem *last = nullptr;
 std::vector<HistoryBlock*> blocks;
 Main::Session &session() { return *parent; }
 bool loadedAtBottom() const { return bottom; }
 bool loadedAtTop() const { return top; }
 HistoryItem *lastServerMessage() const { return last; }
 int unreadCount() const { return unread; }
 int chatListTimeId() const { return time; }
 bool muted() const { return silent; }
 Data::Folder *folder() const { return archive; }
 HistoryItem *chatListMessage() const { return last; }
};
namespace HqAi {
inline constexpr auto kMaxChats = 5000;
bool ChatListComplete(Main::Session *session);
}
'''

root = pathlib.Path(__file__).resolve().parents[3]
source = root / 'Telegram/SourceFiles'
qt = sorted((root.parent / 'Libraries/local').glob('Qt-*'))[-1]
with tempfile.TemporaryDirectory(prefix='hq-ai-tools-') as name:
    work = pathlib.Path(name)
    code = (source / 'ayu/ai/hq_ai_tools.cpp').read_text()
    logic = code[code.index('namespace HqAi {'):code.index('class ToolReader::Impl')]
    (work / 'logic.cpp').write_text('''#include "ayu/ai/hq_ai_tools.h"
#include <QtCore/QRegularExpression>
#include <algorithm>
''' + logic + '\n} // namespace HqAi\n')
    stubs = work / 'stubs'
    (work / 'test_hq_ai_tools_fakes.h').write_text(FAKES)
    for path in ('ayu/ai/hq_ai_chat_list.h', 'ayu/ai/hq_ai_chat_list_logic.h', 'ayu/ai/hq_ai_text.h',
                 'data/data_folder.h', 'data/data_channel.h',
                 'data/data_chat_filters.h', 'data/data_session.h', 'data/data_user.h',
                 'dialogs/dialogs_main_list.h', 'dialogs/dialogs_row.h',
                 'history/history.h', 'history/history_item.h', 'history/history_item_components.h',
                 'history/view/history_view_element.h', 'main/main_session.h'):
        target = stubs / path
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text('#pragma once\n#include "test_hq_ai_tools_fakes.h"\n')
    (stubs / 'ayu/ai/hq_ai_background.h').write_text(
            (source / 'test/test_hq_ai_background_fakes.h').read_text())
    (work / 'CMakeLists.txt').write_text(f'''
cmake_minimum_required(VERSION 3.24)
project(hq_ai_tools LANGUAGES CXX)
set(CMAKE_CXX_STANDARD 20)
find_package(Qt6 REQUIRED COMPONENTS Core)
add_executable(hq_ai_tools logic.cpp "{source}/test/test_hq_ai_tools.cpp")
target_include_directories(hq_ai_tools PRIVATE "{source}")
target_link_libraries(hq_ai_tools PRIVATE Qt6::Core)
add_executable(hq_ai_tools_runtime "{source}/ayu/ai/hq_ai_tools.cpp"
    "{source}/test/test_hq_ai_tools.cpp")
target_compile_definitions(hq_ai_tools_runtime PRIVATE HQ_AI_TOOL_RUNTIME)
target_include_directories(hq_ai_tools_runtime PRIVATE "{stubs}" "{work}" "{source}")
target_link_libraries(hq_ai_tools_runtime PRIVATE Qt6::Core)
''')
    subprocess.run(['cmake', '-S', str(work), '-B', str(work / 'build'),
                    f'-DCMAKE_PREFIX_PATH={qt}'], check=True)
    subprocess.run(['nice', '-n', '10', 'cmake', '--build', str(work / 'build'),
                    '--parallel', '1'], check=True)
    subprocess.run([str(work / 'build/hq_ai_tools')], check=True)
    subprocess.run([str(work / 'build/hq_ai_tools_runtime')], check=True)
