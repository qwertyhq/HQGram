#include "ayu/features/archive/hq_archive_search.h"

#include "ayu/libs/sqlite/sqlite3.h"

#include <algorithm>
#include <memory>

namespace Ayu::Archive {
namespace {

using Database = std::unique_ptr<sqlite3, decltype(&sqlite3_close)>;
using Statement = std::unique_ptr<sqlite3_stmt, decltype(&sqlite3_finalize)>;

QString Text(sqlite3_stmt *statement, int column) {
	return QString::fromUtf8(
		reinterpret_cast<const char*>(sqlite3_column_text(statement, column)),
		sqlite3_column_bytes(statement, column));
}

void Contains(sqlite3_context *context, int, sqlite3_value **values) {
	const auto text = QString::fromUtf8(
		reinterpret_cast<const char*>(sqlite3_value_text(values[0])),
		sqlite3_value_bytes(values[0]));
	const auto query = QString::fromUtf8(
		reinterpret_cast<const char*>(sqlite3_value_text(values[1])),
		sqlite3_value_bytes(values[1]));
	sqlite3_result_int(
		context,
		text.toCaseFolded().contains(query.toCaseFolded()));
}

void Visible(sqlite3_context *context, int, sqlite3_value **values) {
	const auto visibility = static_cast<const Visibility*>(sqlite3_user_data(context));
	const auto hidden = visibility
		&& visibility->closed(sqlite3_value_int64(values[0]));
	sqlite3_result_int(context, !hidden);
}

Database Open(
		const QString &path,
		QString &error,
		const Visibility *visibility = nullptr) {
	auto raw = static_cast<sqlite3*>(nullptr);
	const auto opened = sqlite3_open_v2(
		path.toUtf8().constData(),
		&raw,
		SQLITE_OPEN_READONLY,
		nullptr);
	auto result = Database(raw, sqlite3_close);
	if (opened != SQLITE_OK) {
		error = QString::fromUtf8(raw ? sqlite3_errmsg(raw) : "SQLite open failed");
		return Database(nullptr, sqlite3_close);
	}
	if (sqlite3_create_function_v2(
			raw,
			"hq_visible",
			1,
			SQLITE_UTF8 | SQLITE_DETERMINISTIC,
			const_cast<Visibility*>(visibility),
			Visible,
			nullptr,
			nullptr,
			nullptr) != SQLITE_OK
		|| sqlite3_busy_timeout(raw, 1000) != SQLITE_OK
		|| sqlite3_create_function_v2(
			raw,
			"hq_contains",
			2,
			SQLITE_UTF8 | SQLITE_DETERMINISTIC,
			nullptr,
			Contains,
			nullptr,
			nullptr,
			nullptr) != SQLITE_OK) {
		error = QString::fromUtf8(sqlite3_errmsg(raw));
		return Database(nullptr, sqlite3_close);
	}
	return result;
}

Statement Prepare(sqlite3 *db, const char *sql, QString &error) {
	auto raw = static_cast<sqlite3_stmt*>(nullptr);
	if (sqlite3_prepare_v2(db, sql, -1, &raw, nullptr) != SQLITE_OK) {
		error = QString::fromUtf8(sqlite3_errmsg(db));
	}
	return Statement(raw, sqlite3_finalize);
}

} // namespace

SearchResult Search(const QString &databasePath, const SearchQuery &query) {
	auto result = SearchResult();
	const auto db = Open(databasePath, result.error, &query.visibility);
	if (!db) {
		return result;
	}
	const auto count = Prepare(db.get(),
		"SELECT COUNT(*) FROM (SELECT userId, dialogId FROM DeletedMessage UNION ALL "
		"SELECT userId, dialogId FROM EditedMessage) WHERE userId = ?1 "
		"AND (?2 = 0 OR dialogId = ?2) AND NOT hq_visible(dialogId)",
		result.error);
	if (!count
		|| sqlite3_bind_int64(count.get(), 1, query.userId) != SQLITE_OK
		|| sqlite3_bind_int64(count.get(), 2, query.dialogId) != SQLITE_OK
		|| sqlite3_step(count.get()) != SQLITE_ROW) {
		result.error = QString::fromUtf8(sqlite3_errmsg(db.get()));
		return result;
	}
	result.skipped = sqlite3_column_int64(count.get(), 0);
	const auto statement = Prepare(db.get(),
		"SELECT fakeId, dialogId, fromId, messageId, date, text, edited, mediaPath, documentType FROM ("
		"SELECT fakeId, userId, dialogId, fromId, messageId, date, text, mediaPath, documentType, 0 AS edited FROM DeletedMessage "
		"UNION ALL SELECT fakeId, userId, dialogId, fromId, messageId, date, text, mediaPath, documentType, 1 AS edited FROM EditedMessage) "
		"WHERE userId = ?1 AND hq_visible(dialogId) AND (?2 = 0 OR dialogId = ?2) "
		"AND (?3 = 0 OR fromId = ?3) AND (?4 = 0 OR date >= ?4) "
		"AND (?5 = 0 OR date < ?5) AND hq_contains(text, ?6) "
		"ORDER BY date DESC, fakeId DESC, edited DESC LIMIT ?7 OFFSET ?8",
		result.error);
	if (!statement) {
		return result;
	}
	const auto raw = statement.get();
	const auto text = query.text.toUtf8();
	if (sqlite3_bind_int64(raw, 1, query.userId) != SQLITE_OK
		|| sqlite3_bind_int64(raw, 2, query.dialogId) != SQLITE_OK
		|| sqlite3_bind_int64(raw, 3, query.senderId) != SQLITE_OK
		|| sqlite3_bind_int64(raw, 4, query.dateFrom) != SQLITE_OK
		|| sqlite3_bind_int64(raw, 5, query.dateTill) != SQLITE_OK
		|| sqlite3_bind_text(raw, 6, text.constData(), text.size(), SQLITE_TRANSIENT) != SQLITE_OK
		|| sqlite3_bind_int(raw, 7, std::clamp(query.limit, 1, 200)) != SQLITE_OK
		|| sqlite3_bind_int(raw, 8, std::max(query.offset, 0)) != SQLITE_OK) {
		result.error = QString::fromUtf8(sqlite3_errmsg(db.get()));
		return result;
	}
	auto status = SQLITE_OK;
	while ((status = sqlite3_step(raw)) == SQLITE_ROW) {
		result.rows.push_back({
			.fakeId = sqlite3_column_int64(raw, 0),
			.dialogId = sqlite3_column_int64(raw, 1),
			.senderId = sqlite3_column_int64(raw, 2),
			.messageId = sqlite3_column_int(raw, 3),
			.date = sqlite3_column_int(raw, 4),
			.edited = sqlite3_column_int(raw, 6) != 0,
			.text = Text(raw, 5),
			.mediaPath = Text(raw, 7),
			.documentType = sqlite3_column_int(raw, 8),
		});
	}
	if (status != SQLITE_DONE) {
		result.rows.clear();
		result.error = QString::fromUtf8(sqlite3_errmsg(db.get()));
	}
	return result;
}

SenderResult Senders(
		const QString &databasePath,
		ID userId,
		ID dialogId,
		const Visibility &visibility) {
	auto result = SenderResult();
	const auto db = Open(databasePath, result.error, &visibility);
	if (!db) {
		return result;
	}
	const auto statement = Prepare(db.get(),
		"SELECT DISTINCT fromId FROM ("
		"SELECT userId, dialogId, fromId FROM DeletedMessage UNION ALL "
		"SELECT userId, dialogId, fromId FROM EditedMessage) "
		"WHERE userId = ?1 AND hq_visible(dialogId) AND (?2 = 0 OR dialogId = ?2) ORDER BY fromId",
		result.error);
	if (!statement) {
		return result;
	}
	const auto raw = statement.get();
	if (sqlite3_bind_int64(raw, 1, userId) != SQLITE_OK
		|| sqlite3_bind_int64(raw, 2, dialogId) != SQLITE_OK) {
		result.error = QString::fromUtf8(sqlite3_errmsg(db.get()));
		return result;
	}
	auto status = SQLITE_OK;
	while ((status = sqlite3_step(raw)) == SQLITE_ROW) {
		result.ids.push_back(sqlite3_column_int64(raw, 0));
	}
	if (status != SQLITE_DONE) {
		result.ids.clear();
		result.error = QString::fromUtf8(sqlite3_errmsg(db.get()));
	}
	return result;
}

} // namespace Ayu::Archive
