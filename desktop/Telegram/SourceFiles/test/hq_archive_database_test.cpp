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
	auto temp = QTemporaryDir();
	CHECK(temp.isValid());
	CHECK(QDir::setCurrent(temp.path()));
	CHECK(QDir().mkpath("tdata/hq-archive/10"));
	CHECK(QDir().mkpath("tdata/hq-archive/11"));
	AyuDatabase::initialize();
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
	AyuDatabase::clearAccountArchive(10);
	Drain(root);
	CHECK(!QFile::exists(shared));
	CHECK(!AyuDatabase::hasDeletedMessages(10, 20, 0));
	CHECK(!AyuDatabase::hasRevisions(10, 20, 1));
	CHECK(AyuDatabase::hasDeletedMessages(11, 20, 0));
	CHECK(QFile::exists(otherAttachment));
	std::cout << "archive database deletion tests passed\n";
}
