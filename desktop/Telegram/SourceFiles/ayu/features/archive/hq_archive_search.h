#pragma once

#include "ayu/data/entities.h"

#include <QtCore/QString>

#include <set>

namespace Ayu::Archive {

// The closed chats, or the opened ones if the list could not be read.
struct Visibility {
	std::set<ID> dialogs;
	bool failed = false;

	[[nodiscard]] bool closed(ID dialogId) const {
		return failed != dialogs.contains(dialogId);
	}
};

struct SearchQuery {
	Visibility visibility;
	ID userId = 0;
	ID dialogId = 0;
	ID senderId = 0;
	qint64 dateFrom = 0;
	qint64 dateTill = 0;
	QString text;
	int limit = 100;
	int offset = 0;
};

struct SearchRow {
	ID fakeId = 0;
	ID dialogId = 0;
	ID senderId = 0;
	int messageId = 0;
	int date = 0;
	bool edited = false;
	QString text;
	QString mediaPath;
	int documentType = 0;
};

struct SearchResult {
	qint64 skipped = 0;
	std::vector<SearchRow> rows;
	QString error;
};

struct SenderResult {
	std::vector<ID> ids;
	QString error;
};

[[nodiscard]] SearchResult Search(
	const QString &databasePath,
	const SearchQuery &query);
[[nodiscard]] SenderResult Senders(
	const QString &databasePath,
	ID userId,
	ID dialogId = 0,
	const Visibility &visibility = {});

} // namespace Ayu::Archive
