#pragma once

#include "ayu/data/entities.h"

#include <QtCore/QString>

namespace Ayu::Archive {

struct SearchQuery {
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
};

struct SearchResult {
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
	ID dialogId = 0);

} // namespace Ayu::Archive
