#pragma once

#include "ayu/ai/hq_ai_action.h"

#include <QtCore/QByteArray>
#include <QtCore/QJsonArray>
#include <QtCore/QJsonObject>
#include <QtCore/QJsonDocument>
#include <QtCore/QString>
#include <QtCore/QVector>

#include <algorithm>
#include <optional>
#include <set>
#include <vector>

inline QString operator""_q(const char16_t *text, std::size_t count) {
	return QString::fromUtf16(text, count);
}

using FilterId = int;
using mtpPrime = quint32;
using mtpBuffer = std::vector<mtpPrime>;
struct MTPint { int v = 0; };
inline MTPint MTP_int(int value) { return { value }; }
inline int MTP_flags(int value) { return value; }
template <typename T> QVector<T> MTP_vector(QVector<T> value) { return value; }
struct MTPBool { bool value = true; };
inline bool mtpIsTrue(const MTPBool &value) { return value.value; }
namespace MTP { struct Error {}; }

struct MTPDialogFilter {
	QJsonObject value;
	void write(mtpBuffer &buffer) const {
		const auto bytes = QJsonDocument(value).toJson(QJsonDocument::Compact);
		buffer.push_back(bytes.size());
		for (auto i = 0; i < bytes.size(); i += sizeof(mtpPrime)) {
			auto word = mtpPrime(0);
			for (auto j = 0; j != sizeof(mtpPrime) && i + j < bytes.size(); ++j) {
				word |= mtpPrime(uchar(bytes[i + j])) << (8 * j);
			}
			buffer.push_back(word);
		}
	}
	bool read(const mtpPrime *&from, const mtpPrime *end) {
		if (from == end) return false;
		const auto size = *from++;
		if (size > (end - from) * sizeof(mtpPrime)) return false;
		auto bytes = QByteArray(int(size), Qt::Uninitialized);
		for (auto i = 0; i != size; ++i) bytes[i] = char((from[i / 4] >> (8 * (i % 4))) & 0xFF);
		from += (size + 3) / 4;
		value = QJsonDocument::fromJson(bytes).object();
		return !value.isEmpty();
	}
};

struct MTPmessages_UpdateDialogFilter {
	enum Flag { f_filter = 1 };
	using Flags = int;
	int flags = 0;
	MTPint id;
	MTPDialogFilter filter;
};
struct MTPmessages_UpdateDialogFiltersOrder { QVector<MTPint> order; };
struct MTPUpdateDialogFilterOrder { QVector<MTPint> order; };
inline MTPUpdateDialogFilterOrder MTP_updateDialogFilterOrder(QVector<MTPint> order) {
	return { std::move(order) };
}

namespace Main { class Session; }
class History {
public:
	Main::Session *owner = nullptr;
	int id = 0;
	bool allowed = true;
	bool secret = false;
	History *peer = this;
	bool isSecretChat() const { return secret; }
	Main::Session &session() { return *owner; }

};

namespace Dialogs {
struct Key {
	History *value = nullptr;
	History *history() const { return value; }
};
struct Row {
	History *value = nullptr;
	Key key() const { return {value}; }
};
struct MainList {
	std::vector<Row> storage;
	std::vector<Row*> rows;
	const std::vector<Row*> *indexed() const { return &rows; }
};
} // namespace Dialogs

namespace Data {
struct TextWithEntities { QString text; };
struct ChatFilterTitle { TextWithEntities text; bool isStatic = false; };
class Session;
class ChatFilter {
public:
	using Flags = int;
	ChatFilter() = default;
	ChatFilter(FilterId id, ChatFilterTitle title, QString icon,
			std::optional<quint8> color, Flags flags,
			std::set<History*> always, std::vector<History*> pinned,
			std::set<History*> never)
	: _id(id), _title(title), _icon(icon), _color(color), _flags(flags)
	, _always(std::move(always)), _pinned(std::move(pinned)), _never(std::move(never)) {}
	FilterId id() const { return _id; }
	const TextWithEntities &titleText() const { return _title.text; }
	bool staticTitle() const { return _title.isStatic; }
	ChatFilterTitle title() const { return _title; }
	QString iconEmoji() const { return _icon; }
	std::optional<quint8> colorIndex() const { return _color; }
	Flags flags() const { return _flags; }
	bool chatlist() const { return _flags & 256; }
	bool contains(History *history) const {
		return !_never.contains(history) && ((_flags & 4) || _always.contains(history));
	}
	bool hasMyLinks() const { return _flags & 512; }
	const auto &always() const { return _always; }
	const auto &pinned() const { return _pinned; }
	const auto &never() const { return _never; }
	ChatFilter withTitle(ChatFilterTitle title) const {
		auto result = *this;
		result._title = title;
		return result;
	}
	ChatFilter withoutSecretChats() const {
		auto result = *this;
		const auto secret = [](History *history) { return history->secret; };
		std::erase_if(result._always, secret);
		std::erase_if(result._pinned, secret);
		std::erase_if(result._never, secret);
		return result;
	}
	void keepLocalPins(const ChatFilter &local) {
		for (auto i = size_t(0); i < local.pinned().size(); ++i) {
			const auto history = local.pinned()[i];
			if (history->secret) {
				_pinned.insert(_pinned.begin() + std::min(i, _pinned.size()), history);
				_always.insert(history);
			}
		}
	}
	MTPDialogFilter tl() const;
	static ChatFilter FromTL(const MTPDialogFilter &filter, Session *session);

private:
	FilterId _id = 0;
	ChatFilterTitle _title;
	QString _icon;
	std::optional<quint8> _color;
	Flags _flags = 0;
	std::set<History*> _always;
	std::vector<History*> _pinned;
	std::set<History*> _never;

};
class ChatFilters {
public:
	bool ready = true;
	std::vector<ChatFilter> filters{ ChatFilter() };
	std::vector<History*> *known = nullptr;
	Dialogs::MainList shown;
	Dialogs::MainList *chatsList(int id) {
		shown = {};
		for (const auto &filter : filters) {
			if (filter.id() != id || !known) continue;
			for (const auto history : *known) if (filter.contains(history)) shown.storage.push_back({history});
		}
		for (auto &row : shown.storage) shown.rows.push_back(&row);
		return &shown;
	}
	bool loaded() const { return ready; }
	const auto &list() const { return filters; }
	void set(ChatFilter filter) {
		for (auto &old : filters) if (old.id() == filter.id()) { old = filter; return; }
		filters.push_back(filter);
	}
	void setFromServer(ChatFilter filter) {
		for (const auto &old : filters) {
			if (old.id() == filter.id()) filter.keepLocalPins(old);
		}
		set(std::move(filter));
	}
	void remove(FilterId id) {
		std::erase_if(filters, [=](const auto &filter) { return filter.id() == id; });
	}
	void apply(const MTPUpdateDialogFilterOrder &order) {
		auto result = std::vector<ChatFilter>();
		for (const auto id : order.order) {
			for (const auto &filter : filters) if (filter.id() == id.v) result.push_back(filter);
		}
		filters = std::move(result);
	}

};
class Session {
public:
	ChatFilters filters;
	std::vector<History*> histories;
	Session() { filters.known = &histories; }
	struct HistoryPointer { History *value; History *get() const { return value; } };
	HistoryPointer history(History *value) { return {value}; }
	ChatFilters &chatsFilters() { return filters; }

};
class PremiumLimits {
public:
	explicit PremiumLimits(Main::Session *session) : _session(session) {}
	int dialogFiltersCurrent() const;
	int dialogFiltersChatsCurrent() const;

private:
	Main::Session *_session;

};
} // namespace Data

struct FolderRequest {
	int id = 0;
	bool remove = false;
	MTPDialogFilter filter;
	QVector<MTPint> order;
};
inline std::vector<FolderRequest> FolderRequests;
inline bool FolderFail = false;
inline bool FolderReply = true;
inline int FolderFailAt = -1;
inline std::function<void()> BeforeFolderReply;
struct FakeFolderRequest {
	FolderRequest value;
	std::function<void(const MTPBool&)> success;
	std::function<void(const MTP::Error&)> failure;
	template <typename Callback> FakeFolderRequest &done(Callback cb) { success = std::move(cb); return *this; }
	template <typename Callback> FakeFolderRequest &fail(Callback cb) { failure = std::move(cb); return *this; }
	int send() {
		FolderRequests.push_back(value);
		if (BeforeFolderReply) BeforeFolderReply();
		if (FolderFail || FolderRequests.size() == FolderFailAt) failure({});
		else success({ FolderReply });
		return FolderRequests.size();
	}
};
class FakeFolderApi {
public:
	FakeFolderRequest request(MTPmessages_UpdateDialogFilter method) {
		return { { method.id.v, !method.flags, method.filter, {} } };
	}
	FakeFolderRequest request(MTPmessages_UpdateDialogFiltersOrder method) {
		return { { 0, false, {}, method.order } };
	}

};
namespace Main {
class Session {
public:
	int folderLimit = 10;
	int chatsLimit = 100;
	Data::Session dataValue;
	FakeFolderApi apiValue;
	History *user() { return dataValue.histories.empty() ? nullptr : dataValue.histories.front(); }
	Data::Session &data() { return dataValue; }
	FakeFolderApi &api() { return apiValue; }

};
} // namespace Main
inline int Data::PremiumLimits::dialogFiltersCurrent() const { return _session->folderLimit; }
inline int Data::PremiumLimits::dialogFiltersChatsCurrent() const { return _session->chatsLimit; }

inline MTPDialogFilter Data::ChatFilter::tl() const {
	const auto ids = [](const auto &chats) {
		auto result = QJsonArray();
		for (const auto history : chats) {
			if (!history->secret) result.append(history->id);
		}
		return result;
	};
	return { { {"id", _id}, {"title", _title.text.text}, {"static", _title.isStatic},
		{"icon", _icon}, {"color", _color ? int(*_color) : -1}, {"flags", _flags},
		{"always", ids(_always)}, {"pinned", ids(_pinned)}, {"never", ids(_never)} } };
}
inline Data::ChatFilter Data::ChatFilter::FromTL(const MTPDialogFilter &filter, Session *session) {
	const auto value = filter.value;
	const auto find = [&](int id) -> History* {
		for (const auto history : session->histories) if (history->id == id) return history;
		std::abort();
	};
	auto always = std::set<History*>();
	for (const auto id : value["always"].toArray()) always.insert(find(id.toInt()));
	auto pinned = std::vector<History*>();
	for (const auto id : value["pinned"].toArray()) pinned.push_back(find(id.toInt()));
	auto never = std::set<History*>();
	for (const auto id : value["never"].toArray()) never.insert(find(id.toInt()));
	return ChatFilter(value["id"].toInt(), {{value["title"].toString()}, value["static"].toBool()},
		value["icon"].toString(), value["color"].toInt() < 0 ? std::nullopt
			: std::optional<quint8>(value["color"].toInt()), value["flags"].toInt(),
		std::move(always), std::move(pinned), std::move(never));
}
namespace HqAi {
struct ToolLabels {
	std::vector<History*> chats;
	History *history(const QString &label) const {
		const auto n = label.startsWith('c') ? label.mid(1).toInt() : 0;
		return n > 0 && n <= int(chats.size()) && label == u"c"_q + QString::number(n)
			? chats[n - 1] : nullptr;
	}
};
inline bool Allowed(History *history) { return history && history->allowed && !history->secret; }
inline QString ToolMessageText(QString text) {
	for (auto i = text.size(); i > 0; --i) {
		if (text[i - 1].category() == QChar::Other_Format || text[i - 1].category() == QChar::Other_Control) {
			text.remove(i - 1, 1);
		}
	}
	return text.trimmed();
}
inline QString Text(const char *en, const char *) { return QString::fromUtf8(en); }
QString PrepareFolder(Main::Session*, const ToolLabels&, ActionCard&);
void SubmitFolder(Main::Session*, ActionCard, ActionDone);
} // namespace HqAi

namespace Ui::Emoji {
struct Glyph {};
inline const Glyph *Find(QStringView text, int *length) {
	static const auto glyph = Glyph();
	if (QStringList{u"💼"_q, u"🙂"_q, u"🚀"_q}.contains(text.toString())) {
		*length = text.size();
		return &glyph;
	}
	return nullptr;
}
} // namespace Ui::Emoji
