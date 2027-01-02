#include "stdafx.h"
#undef LOG
#define LOG(...)                                                                     \
	do {                                                                             \
	} while (false)
#include "ayu/data/ayu_database.cpp"
#include "ayu/features/archive/hq_archive_budget.h"
#include <QtCore/QTemporaryDir>
#include <cstdlib>
#include <iostream>
#define CHECK(...)                                                                   \
	do {                                                                             \
		if (!(__VA_ARGS__)) {                                                        \
			std::cerr << #__VA_ARGS__ << '\n';                                       \
			std::abort();                                                            \
		}                                                                            \
	} while (false)

namespace {
std::vector<ID> cleanup;
void Drain(const QString& root) {
	for (const auto userId : cleanup) {
		const auto references = AyuDatabase::getAttachmentPaths(userId);
		CHECK(references);
		Ayu::Archive::Budget::Prune(root + '/' + QString::number(userId),
									*references);
	}
	cleanup.clear();
}
}
namespace Ayu::Archive {
void CleanupAttachments(ID userId) {
	cleanup.push_back(userId);
}
}
namespace base::unixtime {
TimeId now() {
	return 100;
}
}
int main(int argc, char** argv) {
	auto app = QCoreApplication(argc, argv);
	const auto previous = QDir::currentPath();
	auto temp = QTemporaryDir();
	CHECK(temp.isValid());
	CHECK(QDir::setCurrent(temp.path()));
	CHECK(QDir().mkpath("tdata/hq-archive/10"));
	CHECK(QDir().mkpath("tdata/hq-archive/11"));
	auto otherInstance = QLockFile("tdata/ayudata.lock");
	CHECK(otherInstance.tryLock());
	CHECK(!AyuDatabase::available());
	CHECK(!AyuDatabase::getAttachmentPaths(10));
	CHECK(!QFile::exists("tdata/ayudata.db"));
	otherInstance.unlock();

	const auto damaged = QByteArray(512, 'x');
	CHECK(Ayu::Archive::Budget::Copy({}, "tdata/ayudata.db", damaged));
	CHECK(Ayu::Archive::Budget::Copy({}, "tdata/hq-archive/10/hq-p7.jpg", QByteArray("saved")));
	CHECK(AyuDatabase::available());
	const auto dirs = QDir("tdata").entryList({ "ayudata_corrupt_*" }, QDir::Dirs);
	CHECK(dirs.size() == 1);
	const auto saved = QString::fromLatin1("tdata/") + dirs.front();
	auto old = QFile(saved + "/ayudata.db");
	CHECK(old.open(QIODevice::ReadOnly));
	CHECK(old.readAll() == damaged);
	old.close();
	CHECK(QFile::exists(saved + "/hq-archive/10/hq-p7.jpg"));
	CHECK(QDir().mkpath("tdata/hq-archive/10"));
	CHECK(QDir().mkpath("tdata/hq-archive/11"));
	const auto root = QDir("tdata/hq-archive").absolutePath();
	const auto shared = root + QString::fromLatin1("/10/hq-d1.mp4");
	CHECK(Ayu::Archive::Budget::Copy({}, shared, QByteArray("video")));
	auto deleted = DeletedMessage();
	deleted.userId = 10;
	deleted.dialogId = 20;
	deleted.messageId = 1;
	deleted.mediaPath = shared.toStdString();
	deleted.text = "kept text";
	auto edited = EditedMessage();
	static_cast<AyuMessageBase&>(edited) = deleted;
	AyuDatabase::addDeletedMessage(deleted);
	AyuDatabase::addEditedMessage(edited);
	AyuDatabase::removeDeletedMessage(10, 20, 1);
	Drain(root);
	CHECK(QFile::exists(shared));
	AyuDatabase::removeEditedMessage(1);
	Drain(root);
	CHECK(!QFile::exists(shared));
	CHECK(Ayu::Archive::Budget::Copy({}, shared, QByteArray("video")));
	AyuDatabase::addDeletedMessage(deleted);
	AyuDatabase::clearDeletedMessages(10, 20, 0);
	Drain(root);
	CHECK(!QFile::exists(shared));
	CHECK(Ayu::Archive::Budget::Copy({}, shared, QByteArray("video")));
	AyuDatabase::addDeletedMessage(deleted);
	AyuDatabase::addEditedMessage(edited);
	auto other = deleted;
	other.userId = 11;
	const auto otherAttachment = root + QString::fromLatin1("/11/hq-d1.mp4");
	CHECK(Ayu::Archive::Budget::Copy({}, otherAttachment, QByteArray("other account")));
	other.mediaPath = otherAttachment.toStdString();
	AyuDatabase::addDeletedMessage(other);
	auto db = static_cast<sqlite3*>(nullptr);
	CHECK(sqlite3_open("tdata/ayudata.db", &db) == SQLITE_OK);
	const auto execute = [&](const char *sql) {
		CHECK(sqlite3_exec(db, sql, nullptr, nullptr, nullptr) == SQLITE_OK);
	};
	execute("BEGIN IMMEDIATE");
	CHECK(!AyuDatabase::clearAccountArchive(10));
	CHECK(cleanup.empty());
	CHECK(QFile::exists(shared));
	execute("ROLLBACK");
	CHECK(AyuDatabase::hasDeletedMessages(10, 20, 0));
	CHECK(AyuDatabase::hasRevisions(10, 20, 1));
	CHECK(AyuDatabase::clearAccountArchive(10));
	const auto paths = AyuDatabase::getAttachmentPaths(10);
	CHECK(paths && paths->empty());
	CHECK(Ayu::Archive::Budget::Prune(root + "/10", *paths));
	CHECK(!QFile::exists(shared));
	CHECK(!AyuDatabase::hasDeletedMessages(10, 20, 0));
	CHECK(!AyuDatabase::hasRevisions(10, 20, 1));
	CHECK(AyuDatabase::hasDeletedMessages(11, 20, 0));
	CHECK(QFile::exists(otherAttachment));
	auto first = RegexFilter();
	first.id = { 'a' };
	first.text = "one";
	auto second = first;
	second.id = { 'b' };
	second.text = "two";
	execute("CREATE TRIGGER reject_second BEFORE INSERT ON RegexFilter "
		"WHEN NEW.text = 'two' BEGIN SELECT RAISE(ABORT, 'second'); END");
	CHECK(!AyuDatabase::importFilters({ first, second }, {}, {}, {}, {}));
	CHECK(AyuDatabase::getAllRegexFilters().empty());
	execute("DROP TRIGGER reject_second");
	CHECK(sqlite3_exec(database->handle, "PRAGMA max_page_count=1",
		nullptr, nullptr, nullptr) == SQLITE_OK);
	auto large = second;
	large.text.assign(1024 * 1024, 'x');
	CHECK(!AyuDatabase::importFilters({ first, large }, {}, {}, {}, {}));
	CHECK(AyuDatabase::getAllRegexFilters().empty());
	CHECK(AyuDatabase::hasDeletedMessages(11, 20, 0));
	CHECK(QFile::exists(otherAttachment));
	CHECK(sqlite3_exec(database->handle, "PRAGMA max_page_count=100000",
		nullptr, nullptr, nullptr) == SQLITE_OK);
	CHECK(AyuDatabase::importFilters({ first, second }, {}, {}, {}, {}));
	CHECK(AyuDatabase::getCount() == 2);
	first.text = "updated";
	CHECK(AyuDatabase::importFilters({}, { second.id }, { first }, {}, {}));
	CHECK(AyuDatabase::getAllRegexFilters() == std::vector<RegexFilter>{ first });

	auto photo = deleted;
	photo.messageId = 2;
	photo.topicId = 18;
	photo.text.clear();
	photo.mediaPath.clear();
	photo.documentType = int(ArchiveMedia::Photo);
	CHECK(AyuDatabase::addDeletedMessages({ deleted, photo }));
	const auto topic = AyuDatabase::getDeletedMessages(10, 20, 18, 0, 0, 10);
	CHECK(topic.size() == 1 && topic.front().documentType == int(ArchiveMedia::Photo));

	database.reset();
	execute("PRAGMA journal_mode=DELETE");
	execute("BEGIN EXCLUSIVE");
	CHECK(!AyuDatabase::available());
	CHECK(!AyuDatabase::getAttachmentPaths(11));
	CHECK(QFile::exists(otherAttachment));
	execute("ROLLBACK");
	CHECK(AyuDatabase::hasDeletedMessages(11, 20, 0));
	database.reset();
	execute("UPDATE SchemaVersion SET version=99 WHERE id=1");
	CHECK(!AyuDatabase::available());
	CHECK(!AyuDatabase::getAttachmentPaths(11));
	execute("UPDATE SchemaVersion SET version=0 WHERE id=1");
	CHECK(AyuDatabase::hasDeletedMessages(11, 20, 0));
	CHECK(AyuDatabase::getAllRegexFilters() == std::vector<RegexFilter>{ first });
	CHECK(QDir("tdata").entryList({ "ayudata_corrupt_*" }, QDir::Dirs) == dirs);
	CHECK(sqlite3_close(db) == SQLITE_OK);
	database.reset();
	databaseLock.reset();
	CHECK(QDir::setCurrent(previous));
	std::cout << "archive database deletion tests passed\n";
}
