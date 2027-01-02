// This is the source code of AyuGram for Desktop.
//
// We do not and cannot prevent the use of our code,
// but be respectful and credit the original author.
//
// Copyright @Radolyn, 2026
#include "ayu/data/ayu_database.h"

#include "ayu/data/entities.h"
#include "ayu/features/archive/hq_archive_policy.h"
#include "ayu/libs/sqlite/sqlite_orm.h"
#include "base/unixtime.h"

#include <QtCore/QDir>
#include <QtCore/QLockFile>
#include <QtCore/QTemporaryFile>
#include <QtCore/QUuid>
#include <mutex>
#include <stdexcept>

using namespace sqlite_orm;

namespace {

constexpr auto kLatestVersion = 1;

std::mutex databaseMutex;

auto schema = make_storage(
	"./tdata/ayudata.db",
	make_table<SchemaVersion>(
		"SchemaVersion",
		make_column("id", &SchemaVersion::id, primary_key()),
		make_column("version", &SchemaVersion::version)
	),
	make_index(
		"idx_deleted_message_userId_dialogId_topicId_messageId",
		column<DeletedMessage>(&DeletedMessage::userId),
		column<DeletedMessage>(&DeletedMessage::dialogId),
		column<DeletedMessage>(&DeletedMessage::topicId),
		column<DeletedMessage>(&DeletedMessage::messageId)),
	make_index(
		"idx_edited_message_userId_dialogId_messageId",
		column<EditedMessage>(&EditedMessage::userId),
		column<EditedMessage>(&EditedMessage::dialogId),
		column<EditedMessage>(&EditedMessage::messageId)),
	make_table<DeletedMessage>(
		"DeletedMessage",
		make_column("fakeId", &DeletedMessage::fakeId, primary_key().autoincrement()),
		make_column("userId", &DeletedMessage::userId),
		make_column("dialogId", &DeletedMessage::dialogId),
		make_column("groupedId", &DeletedMessage::groupedId),
		make_column("peerId", &DeletedMessage::peerId),
		make_column("fromId", &DeletedMessage::fromId),
		make_column("topicId", &DeletedMessage::topicId),
		make_column("messageId", &DeletedMessage::messageId),
		make_column("date", &DeletedMessage::date),
		make_column("flags", &DeletedMessage::flags),
		make_column("editDate", &DeletedMessage::editDate),
		make_column("views", &DeletedMessage::views),
		make_column("fwdFlags", &DeletedMessage::fwdFlags),
		make_column("fwdFromId", &DeletedMessage::fwdFromId),
		make_column("fwdName", &DeletedMessage::fwdName),
		make_column("fwdDate", &DeletedMessage::fwdDate),
		make_column("fwdPostAuthor", &DeletedMessage::fwdPostAuthor),
		make_column("replyFlags", &DeletedMessage::replyFlags),
		make_column("replyMessageId", &DeletedMessage::replyMessageId),
		make_column("replyPeerId", &DeletedMessage::replyPeerId),
		make_column("replyTopId", &DeletedMessage::replyTopId),
		make_column("replyForumTopic", &DeletedMessage::replyForumTopic),
		make_column("replySerialized", &DeletedMessage::replySerialized),
		make_column("entityCreateDate", &DeletedMessage::entityCreateDate),
		make_column("text", &DeletedMessage::text),
		make_column("textEntities", &DeletedMessage::textEntities),
		make_column("mediaPath", &DeletedMessage::mediaPath),
		make_column("hqThumbPath", &DeletedMessage::hqThumbPath),
		make_column("documentType", &DeletedMessage::documentType),
		make_column("documentSerialized", &DeletedMessage::documentSerialized),
		make_column("thumbsSerialized", &DeletedMessage::thumbsSerialized),
		make_column("documentAttributesSerialized", &DeletedMessage::documentAttributesSerialized),
		make_column("mimeType", &DeletedMessage::mimeType)
	),
	make_table<EditedMessage>(
		"EditedMessage",
		make_column("fakeId", &EditedMessage::fakeId, primary_key().autoincrement()),
		make_column("userId", &EditedMessage::userId),
		make_column("dialogId", &EditedMessage::dialogId),
		make_column("groupedId", &EditedMessage::groupedId),
		make_column("peerId", &EditedMessage::peerId),
		make_column("fromId", &EditedMessage::fromId),
		make_column("topicId", &EditedMessage::topicId),
		make_column("messageId", &EditedMessage::messageId),
		make_column("date", &EditedMessage::date),
		make_column("flags", &EditedMessage::flags),
		make_column("editDate", &EditedMessage::editDate),
		make_column("views", &EditedMessage::views),
		make_column("fwdFlags", &EditedMessage::fwdFlags),
		make_column("fwdFromId", &EditedMessage::fwdFromId),
		make_column("fwdName", &EditedMessage::fwdName),
		make_column("fwdDate", &EditedMessage::fwdDate),
		make_column("fwdPostAuthor", &EditedMessage::fwdPostAuthor),
		make_column("replyFlags", &EditedMessage::replyFlags),
		make_column("replyMessageId", &EditedMessage::replyMessageId),
		make_column("replyPeerId", &EditedMessage::replyPeerId),
		make_column("replyTopId", &EditedMessage::replyTopId),
		make_column("replyForumTopic", &EditedMessage::replyForumTopic),
		make_column("replySerialized", &EditedMessage::replySerialized),
		make_column("entityCreateDate", &EditedMessage::entityCreateDate),
		make_column("text", &EditedMessage::text),
		make_column("textEntities", &EditedMessage::textEntities),
		make_column("mediaPath", &EditedMessage::mediaPath),
		make_column("hqThumbPath", &EditedMessage::hqThumbPath),
		make_column("documentType", &EditedMessage::documentType),
		make_column("documentSerialized", &EditedMessage::documentSerialized),
		make_column("thumbsSerialized", &EditedMessage::thumbsSerialized),
		make_column("documentAttributesSerialized", &EditedMessage::documentAttributesSerialized),
		make_column("mimeType", &EditedMessage::mimeType)
	),
	make_table<DeletedDialog>(
		"DeletedDialog",
		make_column("fakeId", &DeletedDialog::fakeId, primary_key().autoincrement()),
		make_column("userId", &DeletedDialog::userId),
		make_column("dialogId", &DeletedDialog::dialogId),
		make_column("peerId", &DeletedDialog::peerId),
		make_column("folderId", &DeletedDialog::folderId),
		make_column("topMessage", &DeletedDialog::topMessage),
		make_column("lastMessageDate", &DeletedDialog::lastMessageDate),
		make_column("flags", &DeletedDialog::flags),
		make_column("entityCreateDate", &DeletedDialog::entityCreateDate)
	),
	make_table<RegexFilter>(
		"RegexFilter",
		make_column("id", &RegexFilter::id, primary_key()),
		make_column("text", &RegexFilter::text),
		make_column("enabled", &RegexFilter::enabled),
		make_column("reversed", &RegexFilter::reversed),
		make_column("caseInsensitive", &RegexFilter::caseInsensitive),
		make_column("dialogId", &RegexFilter::dialogId)
	),
	make_table<RegexFilterGlobalExclusion>(
		"RegexFilterGlobalExclusion",
		make_column("fakeId", &RegexFilterGlobalExclusion::fakeId, primary_key().autoincrement()),
		make_column("dialogId", &RegexFilterGlobalExclusion::dialogId),
		make_column("filterId", &RegexFilterGlobalExclusion::filterId)
	),
	make_table<SpyMessageRead>(
		"SpyMessageRead",
		make_column("fakeId", &SpyMessageRead::fakeId, primary_key().autoincrement()),
		make_column("userId", &SpyMessageRead::userId),
		make_column("dialogId", &SpyMessageRead::dialogId),
		make_column("messageId", &SpyMessageRead::messageId),
		make_column("entityCreateDate", &SpyMessageRead::entityCreateDate)
	),
	make_table<SpyMessageContentsRead>(
		"SpyMessageContentsRead",
		make_column("fakeId", &SpyMessageContentsRead::fakeId, primary_key().autoincrement()),
		make_column("userId", &SpyMessageContentsRead::userId),
		make_column("dialogId", &SpyMessageContentsRead::dialogId),
		make_column("messageId", &SpyMessageContentsRead::messageId),
		make_column("entityCreateDate", &SpyMessageContentsRead::entityCreateDate)
	)
);

using StorageBase = decltype(schema);

struct StorageType final : StorageBase {
	StorageType() : StorageBase(schema) {
		on_open = [this](sqlite3 *db) { handle = db; };
	}

	sqlite3 *handle = nullptr;
};

std::unique_ptr<QLockFile> databaseLock;
std::unique_ptr<StorageType> database;

template <typename Callback>
void Transaction(StorageType &storage, Callback callback) {
	// SQLite can roll back automatically on disk errors, bypassing ORM transaction bookkeeping.
	const auto db = storage.handle;
	const auto execute = [&](const char *sql) {
		const auto code = sqlite3_exec(db, sql, nullptr, nullptr, nullptr);
		if (code != SQLITE_OK) {
			throw std::system_error(code, get_sqlite_error_category(), sqlite3_errmsg(db));
		}
	};
	execute("BEGIN");
	try {
		callback();
		execute("COMMIT");
	} catch (...) {
		if (!sqlite3_get_autocommit(db)) {
			sqlite3_exec(db, "ROLLBACK", nullptr, nullptr, nullptr);
		}
		throw;
	}
}

void OpenDatabase() {
	auto opened = std::make_unique<StorageType>();
	opened->open_forever();
	const auto version = opened->table_exists("SchemaVersion")
		? opened->get_pointer<SchemaVersion>(1)
		: nullptr;
	if (version && version->version > kLatestVersion) {
		throw std::runtime_error("Unsupported archive version");
	}
	auto backup = QTemporaryFile(u"./tdata/ayudata_backup_XXXXXX.db"_q);
	auto rebuilding = false;
	for (const auto &entry : opened->sync_schema_simulate(true)) {
		if (entry.second == sync_schema_result::dropped_and_recreated) {
			rebuilding = true;
			if (!backup.open()) {
				throw std::runtime_error("Cannot create archive backup");
			}
			backup.close();
			const auto path = backup.fileName().toStdString();
			if (opened->make_backup_to(path).step(-1) != SQLITE_DONE) {
				throw std::runtime_error("Archive backup failed");
			}
			break;
		}
	}
	Transaction(*opened, [&] {
		const auto deleted = (rebuilding && opened->table_exists("DeletedMessage"))
			? opened->count<DeletedMessage>()
			: 0;
		const auto edited = (rebuilding && opened->table_exists("EditedMessage"))
			? opened->count<EditedMessage>()
			: 0;
		opened->sync_schema(true);
		if (rebuilding && (opened->count<DeletedMessage>() != deleted
			|| opened->count<EditedMessage>() != edited)) {
			throw std::runtime_error("Archive migration lost messages");
		}
		if (!version || version->version < kLatestVersion) {
			opened->replace(SchemaVersion{ 1, kLatestVersion });
		}
	});
	backup.setAutoRemove(false);
	try {
		opened->pragma.journal_mode(journal_mode::WAL);
	} catch (const std::exception &ex) {
		LOG(("Failed to enable WAL: %1").arg(ex.what()));
	}
	database = std::move(opened);
}

bool QuarantineArchive() {
	auto dir = QDir(u"./tdata"_q);
	const auto target = u"ayudata_corrupt_"_q
		+ QUuid::createUuid().toString(QUuid::WithoutBraces);
	if (!dir.mkdir(target)) {
		return false;
	}
	// Move the database last so a partial move cannot trigger orphan cleanup.
	for (const auto &name : { u"hq-archive"_q, u"ayudata.db-shm"_q,
			u"ayudata.db-wal"_q, u"ayudata.db-journal"_q, u"ayudata.db"_q }) {
		if (dir.exists(name) && !dir.rename(name, target + '/' + name)) {
			return false;
		}
	}
	return true;
}

StorageType &Database() {
	if (database && sqlite3_get_autocommit(database->handle)) {
		return *database;
	}
	database.reset();
	if (!databaseLock) {
		databaseLock = std::make_unique<QLockFile>(u"./tdata/ayudata.lock"_q);
		databaseLock->setStaleLockTime(0);
	}
	if (!databaseLock->isLocked() && !databaseLock->tryLock()) {
		throw std::runtime_error("Archive in use");
	}
	try {
		OpenDatabase();
	} catch (const std::system_error &ex) {
		const auto code = ex.code().value() & 0xFF;
		if (ex.code().category() != get_sqlite_error_category()
			|| (code != SQLITE_CORRUPT && code != SQLITE_NOTADB)
			|| !QuarantineArchive()) {
			throw;
		}
		OpenDatabase();
	}
	return *database;
}

} // namespace

namespace AyuDatabase {

bool available() {
	std::lock_guard lock(databaseMutex);
	try {
		Database();
		return true;
	} catch (const std::exception &ex) {
		LOG(("Database initialization failed: %1").arg(ex.what()));
		return false;
	}
}

void initialize() {
	if (!available()) {
		LOG(("Archive unavailable, will retry on next use."));
	}
}

bool addEditedMessage(const EditedMessage &message) {
	std::lock_guard lock(databaseMutex);
	try {
		auto &storage = Database();
		storage.insert(message);
		return true;
	} catch (const std::exception &ex) {
		LOG(("Failed to save EditedMessage: %1").arg(ex.what()));
		return false;
	}
}

std::vector<EditedMessage> getEditedMessages(
		ID userId,
		ID dialogId,
		ID messageId,
		ID minId,
		ID maxId,
		int totalLimit) {
	std::lock_guard lock(databaseMutex);
	try {
		auto &storage = Database();
		return storage.get_all<EditedMessage>(
			where(
				column<EditedMessage>(&EditedMessage::userId) == userId
				and column<EditedMessage>(&EditedMessage::dialogId) == dialogId
				and column<EditedMessage>(&EditedMessage::messageId) == messageId
				and (column<EditedMessage>(&EditedMessage::fakeId) > minId or minId == 0)
				and (column<EditedMessage>(&EditedMessage::fakeId) < maxId or maxId == 0)
			),
			order_by(column<EditedMessage>(&EditedMessage::fakeId)).desc(),
			limit(totalLimit)
		);
	} catch (const std::exception &ex) {
		LOG(("Failed to get edited messages: %1").arg(ex.what()));
		return {};
	}
}

bool hasRevisions(ID userId, ID dialogId, ID messageId) {
	std::lock_guard lock(databaseMutex);
	try {
		auto &storage = Database();
		return !storage.select(
			columns(column<EditedMessage>(&EditedMessage::messageId)),
			where(
				column<EditedMessage>(&EditedMessage::userId) == userId
				and column<EditedMessage>(&EditedMessage::dialogId) == dialogId
				and column<EditedMessage>(&EditedMessage::messageId) == messageId
			),
			limit(1)
		).empty();
	} catch (const std::exception &ex) {
		LOG(("Failed to check if message has revisions: %1").arg(ex.what()));
		return false;
	}
}

void removeEditedMessage(ID fakeId) {
	std::lock_guard lock(databaseMutex);
	try {
		auto &storage = Database();
		const auto users = storage.select(
			column<EditedMessage>(&EditedMessage::userId),
			where(column<EditedMessage>(&EditedMessage::fakeId) == fakeId));
		storage.remove_all<EditedMessage>(
			where(column<EditedMessage>(&EditedMessage::fakeId) == fakeId)
		);
		for (const auto userId : users) {
			Ayu::Archive::CleanupAttachments(userId);
		}
	} catch (const std::exception &ex) {
		LOG(("Failed to remove edited message: %1").arg(ex.what()));
	}
}

bool addDeletedMessages(const std::vector<DeletedMessage> &messages) {
	std::lock_guard lock(databaseMutex);
	try {
		auto &storage = Database();
		Transaction(storage, [&] {
			for (const auto &message : messages) {
				storage.insert(message);
			}
		});
		return true;
	} catch (const std::exception &ex) {
		LOG(("Failed to archive deleted messages: %1").arg(ex.what()));
		return false;
	}
}

bool addDeletedMessage(const DeletedMessage &message) {
	std::lock_guard lock(databaseMutex);
	try {
		auto &storage = Database();
		storage.insert(message);
		return true;
	} catch (const std::exception &ex) {
		LOG(("Failed to save DeletedMessage: %1").arg(ex.what()));
		return false;
	}
}

std::vector<DeletedMessage> getDeletedMessages(
		ID userId,
		ID dialogId,
		ID topicId,
		ID minId,
		ID maxId,
		int totalLimit,
		const std::string &searchQuery) {
	std::lock_guard lock(databaseMutex);
	try {
		auto &storage = Database();
		if (searchQuery.empty()) {
			return storage.get_all<DeletedMessage>(
				where(
					column<DeletedMessage>(&DeletedMessage::userId) == userId
					and column<DeletedMessage>(&DeletedMessage::dialogId) == dialogId
					and (column<DeletedMessage>(&DeletedMessage::topicId) == topicId or topicId == 0)
					and (column<DeletedMessage>(&DeletedMessage::messageId) > minId or minId == 0)
					and (column<DeletedMessage>(&DeletedMessage::messageId) < maxId or maxId == 0)
				),
				order_by(column<DeletedMessage>(&DeletedMessage::messageId)).desc(),
				limit(totalLimit)
			);
		}

		auto escaped = std::string();
		escaped.reserve(searchQuery.size());
		for (const auto c : searchQuery) {
			if (c == '%' || c == '_' || c == '\\') {
				escaped += '\\';
			}
			escaped += c;
		}
		const auto pattern = "%" + escaped + "%";
		return storage.get_all<DeletedMessage>(
			where(
				column<DeletedMessage>(&DeletedMessage::userId) == userId
				and column<DeletedMessage>(&DeletedMessage::dialogId) == dialogId
				and (column<DeletedMessage>(&DeletedMessage::topicId) == topicId or topicId == 0)
				and (column<DeletedMessage>(&DeletedMessage::messageId) > minId or minId == 0)
				and (column<DeletedMessage>(&DeletedMessage::messageId) < maxId or maxId == 0)
				and like(column<DeletedMessage>(&DeletedMessage::text), pattern, "\\")
			),
			order_by(column<DeletedMessage>(&DeletedMessage::messageId)).desc(),
			limit(totalLimit)
		);
	} catch (const std::exception &ex) {
		LOG(("Failed to get deleted messages: %1").arg(ex.what()));
		return {};
	}
}

bool hasDeletedMessages(ID userId, ID dialogId, ID topicId) {
	std::lock_guard lock(databaseMutex);
	try {
		auto &storage = Database();
		return !storage.select(
			columns(column<DeletedMessage>(&DeletedMessage::dialogId)),
			where(
				column<DeletedMessage>(&DeletedMessage::userId) == userId
				and column<DeletedMessage>(&DeletedMessage::dialogId) == dialogId
				and (column<DeletedMessage>(&DeletedMessage::topicId) == topicId or topicId == 0)
			),
			limit(1)
		).empty();
	} catch (const std::exception &ex) {
		LOG(("Failed to check if dialog has deleted message: %1").arg(ex.what()));
		return false;
	}
}

void removeDeletedMessage(ID userId, ID dialogId, ID messageId) {
	std::lock_guard lock(databaseMutex);
	try {
		auto &storage = Database();
		storage.remove_all<DeletedMessage>(
			where(
				column<DeletedMessage>(&DeletedMessage::userId) == userId
				and column<DeletedMessage>(&DeletedMessage::dialogId) == dialogId
				and column<DeletedMessage>(&DeletedMessage::messageId) == messageId
			)
		);
		Ayu::Archive::CleanupAttachments(userId);
	} catch (const std::exception &ex) {
		LOG(("Failed to remove deleted message: %1").arg(ex.what()));
	}
}

void clearDeletedMessages(ID userId, ID dialogId, ID topicId) {
	std::lock_guard lock(databaseMutex);
	try {
		auto &storage = Database();
		storage.remove_all<DeletedMessage>(
			where(
				column<DeletedMessage>(&DeletedMessage::userId) == userId
				and column<DeletedMessage>(&DeletedMessage::dialogId) == dialogId
				and (column<DeletedMessage>(&DeletedMessage::topicId) == topicId or topicId == 0)
			)
		);
		Ayu::Archive::CleanupAttachments(userId);
	} catch (const std::exception &ex) {
		LOG(("Failed to clear deleted messages: %1").arg(ex.what()));
	}
}

bool clearAccountArchive(ID userId) {
	std::lock_guard lock(databaseMutex);
	try {
		auto &storage = Database();
		Transaction(storage, [&] {
			storage.remove_all<DeletedMessage>(
				where(column<DeletedMessage>(&DeletedMessage::userId) == userId));
			storage.remove_all<EditedMessage>(
				where(column<EditedMessage>(&EditedMessage::userId) == userId));
		});
		return true;
	} catch (const std::exception &ex) {
		LOG(("Failed to clear account archive: %1").arg(ex.what()));
		return false;
	}
}

std::optional<QStringList> getAttachmentPaths(ID userId) {
	std::lock_guard lock(databaseMutex);
	try {
		auto &storage = Database();
		auto result = QStringList();
		for (const auto &path : storage.select(
				column<DeletedMessage>(&DeletedMessage::mediaPath),
				where(column<DeletedMessage>(&DeletedMessage::userId) == userId))) {
			result.push_back(QString::fromStdString(path));
		}
		for (const auto &path : storage.select(
				column<EditedMessage>(&EditedMessage::mediaPath),
				where(column<EditedMessage>(&EditedMessage::userId) == userId))) {
			result.push_back(QString::fromStdString(path));
		}
		return result;
	} catch (const std::exception &ex) {
		LOG(("Failed to get archive attachments: %1").arg(ex.what()));
		return std::nullopt;
	}
}

template<typename T>
std::vector<T> getAllT() {
	std::lock_guard lock(databaseMutex);
	try {
		auto &storage = Database();
		return storage.get_all<T>();
	} catch (const std::exception &ex) {
		LOG(("Failed to get all: %1").arg(ex.what()));
		return {};
	}
}

std::vector<RegexFilter> getAllRegexFilters() {
	return getAllT<RegexFilter>();
}

std::vector<RegexFilterGlobalExclusion> getAllFiltersExclusions() {
	return getAllT<RegexFilterGlobalExclusion>();
}

std::vector<RegexFilter> getExcludedByDialogId(ID dialogId) {
	std::lock_guard lock(databaseMutex);
	try {
		auto &storage = Database();
		return storage.get_all<RegexFilter>(
			where(in(
				&RegexFilter::id,
				storage.select(
					columns(&RegexFilterGlobalExclusion::filterId),
					where(is_equal(
						&RegexFilterGlobalExclusion::dialogId,
						dialogId))))));
	} catch (const std::exception &ex) {
		LOG(("Failed to get excluded by dialog id: %1").arg(ex.what()));
		return {};
	}
}

int getCount() {
	std::lock_guard lock(databaseMutex);
	try {
		auto &storage = Database();
		return storage.count<RegexFilter>();
	} catch (const std::exception &ex) {
		LOG(("Failed to get count: %1").arg(ex.what()));
		return 0;
	}
}

RegexFilter getById(std::vector<char> id) {
	std::lock_guard lock(databaseMutex);
	try {
		auto &storage = Database();
		return storage.get<RegexFilter>(std::move(id));
	} catch (const std::exception &ex) {
		LOG(("Failed to get filters by id: %1").arg(ex.what()));
		return {};
	}
}

std::vector<RegexFilter> getShared() {
	std::lock_guard lock(databaseMutex);
	try {
		auto &storage = Database();
		return storage.get_all<RegexFilter>(
			where(is_null(column<RegexFilter>(&RegexFilter::dialogId)))
		);
	} catch (const std::exception &ex) {
		LOG(("Failed to get shared filters: %1").arg(ex.what()));
		return {};
	}
}

std::vector<RegexFilter> getByDialogId(ID dialogId) {
	std::lock_guard lock(databaseMutex);
	try {
		auto &storage = Database();
		return storage.get_all<RegexFilter>(
			where(column<RegexFilter>(&RegexFilter::dialogId) == dialogId)
		);
	} catch (const std::exception &ex) {
		LOG(("Failed to get filters by dialog id: %1").arg(ex.what()));
		return {};
	}
}

void addRegexFilter(const RegexFilter &filter) {
	std::lock_guard lock(databaseMutex);
	try {
		auto &storage = Database();
		storage.replace(filter);
	} catch (const std::exception &ex) {
		LOG(("Failed to save RegexFilter: %1").arg(ex.what()));
	}
}

void addRegexExclusion(const RegexFilterGlobalExclusion &exclusion) {
	std::lock_guard lock(databaseMutex);
	try {
		auto &storage = Database();
		storage.insert(exclusion);
	} catch (const std::exception &ex) {
		LOG(("Failed to save RegexFilterGlobalExclusion: %1").arg(ex.what()));
	}
}

void updateRegexFilter(const RegexFilter &filter) {
	std::lock_guard lock(databaseMutex);
	try {
		auto &storage = Database();
		storage.update_all(
			set(
				c(&RegexFilter::text) = filter.text,
				c(&RegexFilter::enabled) = filter.enabled,
				c(&RegexFilter::reversed) = filter.reversed,
				c(&RegexFilter::caseInsensitive) = filter.caseInsensitive,
				c(&RegexFilter::dialogId) = filter.dialogId
			),
			where(c(&RegexFilter::id) == filter.id)
		);
	} catch (const std::exception &ex) {
		LOG(("Failed to update regex filter for some reason: %1").arg(ex.what()));
	}
}

void deleteFilter(const std::vector<char> &id) {
	std::lock_guard lock(databaseMutex);
	try {
		auto &storage = Database();
		storage.remove_all<RegexFilter>(
			where(column<RegexFilter>(&RegexFilter::id) == id)
		);
	} catch (const std::exception &ex) {
		LOG(("Failed to delete regex filter for some reason: %1").arg(ex.what()));
	}
}

void deleteExclusionsByFilterId(const std::vector<char> &id) {
	std::lock_guard lock(databaseMutex);
	try {
		auto &storage = Database();
		storage.remove_all<RegexFilterGlobalExclusion>(
			where(column<RegexFilterGlobalExclusion>(&RegexFilterGlobalExclusion::filterId) == id)
		);
	} catch (const std::exception &ex) {
		LOG(("Failed to delete regex filter exclusion by filter id for some reason: %1").arg(ex.what()));
	}
}

void deleteExclusion(ID dialogId, std::vector<char> filterId) {
	std::lock_guard lock(databaseMutex);
	try {
		auto &storage = Database();
		storage.remove_all<RegexFilterGlobalExclusion>(
			where(
				column<RegexFilterGlobalExclusion>(&RegexFilterGlobalExclusion::filterId) == filterId
				and column<RegexFilterGlobalExclusion>(&RegexFilterGlobalExclusion::dialogId) == dialogId
			)
		);
	} catch (const std::exception &ex) {
		LOG(("Failed to delete regex filter exclusion for some reason: %1").arg(ex.what()));
	}
}

void deleteAllFilters() {
	std::lock_guard lock(databaseMutex);
	try {
		auto &storage = Database();
		storage.remove_all<RegexFilter>();
	} catch (const std::exception &ex) {
		LOG(("Failed to delete all regex filter for some reason: %1").arg(ex.what()));
	}
}

void deleteAllExclusions() {
	std::lock_guard lock(databaseMutex);
	try {
		auto &storage = Database();
		storage.remove_all<RegexFilterGlobalExclusion>();
	} catch (const std::exception &ex) {
		LOG(("Failed to delete all regex filter exclusions for some reason: %1").arg(ex.what()));
	}
}

bool hasFilters() {
	std::lock_guard lock(databaseMutex);
	try {
		auto &storage = Database();
		return !storage.select(
			columns(column<RegexFilter>(&RegexFilter::id)),
			limit(1)
		).empty();
	} catch (const std::exception &ex) {
		LOG(("Failed to check if there's any filters: %1").arg(ex.what()));
		return false;
	}
}

bool hasPerDialogFilters() {
	std::lock_guard lock(databaseMutex);
	try {
		auto &storage = Database();
		return !storage.select(
				columns(column<RegexFilter>(&RegexFilter::id)),
				where(is_not_null(column<RegexFilter>(&RegexFilter::dialogId))),
				limit(1)
			).empty()
			|| !storage.select(
				columns(column<RegexFilterGlobalExclusion>(&RegexFilterGlobalExclusion::fakeId)),
				limit(1)
			).empty();
	} catch (const std::exception &ex) {
		LOG(("Failed to check if there's any filters: %1").arg(ex.what()));
		return false;
	}
}

bool importFilters(
		const std::vector<RegexFilter> &newFilters,
		const std::vector<std::vector<char>> &removeFiltersById,
		const std::vector<RegexFilter> &filtersOverrides,
		const std::vector<RegexFilterGlobalExclusion> &newExclusions,
		const std::vector<RegexFilterGlobalExclusion> &removeExclusions) {
	std::lock_guard lock(databaseMutex);
	try {
		auto &storage = Database();
		Transaction(storage, [&] {
			for (const auto &filter : newFilters) {
				storage.replace(filter);
			}
			for (const auto &id : removeFiltersById) {
				storage.remove_all<RegexFilterGlobalExclusion>(
					where(c(&RegexFilterGlobalExclusion::filterId) == id));
				storage.remove<RegexFilter>(id);
			}
			for (const auto &filter : filtersOverrides) {
				storage.update(filter);
			}
			for (const auto &exclusion : newExclusions) {
				storage.insert(exclusion);
			}
			for (const auto &exclusion : removeExclusions) {
				using Exclusion = RegexFilterGlobalExclusion;
				storage.remove_all<Exclusion>(where(
					c(&Exclusion::filterId) == exclusion.filterId
					and c(&Exclusion::dialogId) == exclusion.dialogId));
			}
		});
		return true;
	} catch (const std::exception &ex) {
		LOG(("Failed to import filters: %1").arg(ex.what()));
		return false;
	}
}

} // namespace AyuDatabase
