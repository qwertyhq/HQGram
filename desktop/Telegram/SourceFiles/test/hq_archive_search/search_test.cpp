#include "ayu/features/archive/hq_archive_search.h"
#include "ayu/libs/sqlite/sqlite3.h"

#include <QtCore/QCoreApplication>
#include <QtCore/QCryptographicHash>
#include <QtCore/QFile>
#include <QtCore/QTemporaryDir>

#include <cassert>
#include <iostream>

namespace {

QByteArray Digest(const QString &path) {
	auto file = QFile(path);
	assert(file.open(QIODevice::ReadOnly));
	return QCryptographicHash::hash(file.readAll(), QCryptographicHash::Sha256);
}

void Execute(sqlite3 *db, const char *sql) {
	assert(sqlite3_exec(db, sql, nullptr, nullptr, nullptr) == SQLITE_OK);
}

} // namespace

int main(int argc, char **argv) {
	auto app = QCoreApplication(argc, argv);
	auto directory = QTemporaryDir();
	assert(directory.isValid());
	const auto original = directory.filePath("v1.db");
	const auto copy = directory.filePath("copy.db");
	auto db = static_cast<sqlite3*>(nullptr);
	assert(sqlite3_open(original.toUtf8().constData(), &db) == SQLITE_OK);
	Execute(db, "CREATE TABLE SchemaVersion(id INTEGER PRIMARY KEY, version INTEGER);"
		"INSERT INTO SchemaVersion VALUES(1,1);"
		"CREATE TABLE DeletedMessage(fakeId INTEGER PRIMARY KEY, userId INTEGER,"
		"dialogId INTEGER, fromId INTEGER, messageId INTEGER, date INTEGER, text TEXT, textEntities BLOB, mediaPath TEXT);"
		"CREATE TABLE EditedMessage(fakeId INTEGER PRIMARY KEY, userId INTEGER,"
		"dialogId INTEGER, fromId INTEGER, messageId INTEGER, date INTEGER, text TEXT, textEntities BLOB, mediaPath TEXT);"
		"INSERT INTO DeletedMessage VALUES(1,10,20,30,1,100,'ЁЖИК 100%_test',X'00FF10','/');"
		"INSERT INTO DeletedMessage VALUES(2,10,20,31,2,200,'Second',X'010203','/');"
		"INSERT INTO DeletedMessage VALUES(3,10,21,32,3,300,'ёжик elsewhere',X'FEFF','/');"
		"INSERT INTO DeletedMessage VALUES(4,11,20,33,4,400,'ёжик other account',X'00','/');"
		"INSERT INTO EditedMessage VALUES(1,10,20,30,1,150,'old ёжик version',X'EE','/');");
	assert(sqlite3_close(db) == SQLITE_OK);
	assert(QFile::copy(original, copy));
	const auto before = Digest(copy);

	auto query = Ayu::Archive::SearchQuery();
	query.userId = 10;
	auto result = Ayu::Archive::Search(copy, query);
	assert(result.error.isEmpty());
	assert(result.rows.size() == 4);
	assert(result.rows.front().date == 300);
	query.text = QString::fromUtf8("ЁжИк");
	result = Ayu::Archive::Search(copy, query);
	assert(result.rows.size() == 3);
	query.dialogId = 20;
	result = Ayu::Archive::Search(copy, query);
	assert(result.rows.size() == 2);
	assert(result.rows.front().edited);
	query.text = "%_";
	result = Ayu::Archive::Search(copy, query);
	assert(result.rows.size() == 1);
	query.text.clear();
	query.senderId = 31;
	result = Ayu::Archive::Search(copy, query);
	assert(result.rows.size() == 1 && result.rows.front().messageId == 2);
	query.senderId = 0;
	query.dateFrom = 100;
	query.dateTill = 200;
	result = Ayu::Archive::Search(copy, query);
	assert(result.rows.size() == 2);
	query.dateFrom = query.dateTill = 0;
	query.limit = 1;
	query.offset = 1;
	result = Ayu::Archive::Search(copy, query);
	assert(result.rows.size() == 1 && result.rows.front().date == 150);
	const auto senders = Ayu::Archive::Senders(copy, 10, 20);
	assert(senders.error.isEmpty());
	assert((senders.ids == std::vector<ID>{30, 31}));
	const auto allSenders = Ayu::Archive::Senders(copy, 10);
	assert((allSenders.ids == std::vector<ID>{30, 31, 32}));
	assert(Digest(copy) == before);
	assert(Digest(original) == before);
	assert(!Ayu::Archive::Search(directory.filePath("missing.db"), query).error.isEmpty());
	assert(!QFile::exists(directory.filePath("missing.db")));
	std::cout << "archive search tests passed\n";
}
