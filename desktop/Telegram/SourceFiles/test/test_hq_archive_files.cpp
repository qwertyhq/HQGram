#include "ayu/features/archive/hq_archive_budget.h"
#include <QtCore/QCoreApplication>
#include <QtCore/QDir>
#include <QtCore/QFile>
#include <QtCore/QFileInfo>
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

int main(int argc, char** argv) {
	auto app = QCoreApplication(argc, argv);
	auto temp = QTemporaryDir();
	const auto root = temp.path();
	const auto one = Ayu::Archive::Budget::FileName(
		123, QString::fromUtf8("../../evil/name.EXE"), false);
	CHECK(one == QString::fromLatin1("hq-d123.exe"));
	CHECK(one == Ayu::Archive::Budget::FileName(
					 123, QString::fromLatin1("different.exe"), false));
	CHECK(Ayu::Archive::Budget::FileName(123, {}, true) ==
		  QString::fromLatin1("hq-p123.jpg"));
	CHECK(Ayu::Archive::Budget::FileName(123, QString::fromLatin1("unsafe.e xe"),
										 false) == QString::fromLatin1("hq-d123"));
	const auto reusable = root + '/' + one;
	CHECK(Ayu::Archive::Budget::Copy({}, reusable, QByteArray("original")));
	CHECK(Ayu::Archive::Budget::Copy({}, reusable, QByteArray("replacement")));
	CHECK(Ayu::Archive::Budget::Copy({}, reusable));

	const auto nameless = root + QString::fromLatin1("/hq-d124");
	CHECK(Ayu::Archive::Budget::Copy({}, nameless, QByteArray("unknown extension")));
	CHECK(Ayu::Archive::Budget::Path(
			  root, Ayu::Archive::Budget::FileName(123, {}, false)) == reusable);
	CHECK(Ayu::Archive::Budget::Path(
			  root, Ayu::Archive::Budget::FileName(
						123, QString::fromLatin1("changed.jpg"), false)) == reusable);
	CHECK(Ayu::Archive::Budget::Path(
			  root, Ayu::Archive::Budget::FileName(
						124, QString::fromLatin1("now.mp4"), false)) == nameless);
	auto stored = QFile(reusable);
	CHECK(stored.open(QIODevice::ReadOnly));
	CHECK(stored.readAll() == QByteArray("original"));
	stored.close();
	CHECK(!Ayu::Archive::Budget::Copy(root + QString::fromLatin1("/missing"),
									  root + QString::fromLatin1("/hq-failed")));
	CHECK(!QFile::exists(root + QString::fromLatin1("/hq-failed")));
	auto shared = root + QString::fromLatin1("/hq-shared.jpg");
	auto orphan = root + QString::fromLatin1("/hq-orphan.jpg");
	auto foreign = root + QString::fromLatin1("/keep.txt");
	CHECK(Ayu::Archive::Budget::Copy({}, shared, QByteArray("shared")));
	CHECK(Ayu::Archive::Budget::Copy({}, orphan, QByteArray("orphan")));
	CHECK(Ayu::Archive::Budget::Copy({}, foreign, QByteArray("foreign")));
	Ayu::Archive::Budget::Prune(root, {shared, shared});
	CHECK(QFile::exists(shared));
	Ayu::Archive::Budget::Prune(root, {shared});
	CHECK(QFile::exists(shared));
	CHECK(!QFile::exists(orphan));
	CHECK(QFile::exists(foreign));
	Ayu::Archive::Budget::Prune(root, {});
	CHECK(!QFile::exists(shared));
	const auto moved = root + QString::fromLatin1("/moved/10");
	CHECK(QDir().mkpath(moved));
	const auto modern = moved + QString::fromLatin1("/hq-d777.mp4");
	const auto legacy = moved + QString::fromLatin1("/hq-20_30_40_777.bin");
	const auto movedOrphan = moved + QString::fromLatin1("/hq-p778.jpg");
	CHECK(Ayu::Archive::Budget::Copy({}, modern, QByteArray("modern")));
	CHECK(Ayu::Archive::Budget::Copy({}, legacy, QByteArray("legacy")));
	CHECK(Ayu::Archive::Budget::Copy({}, movedOrphan, QByteArray("orphan")));
	const auto oldModern = QString::fromLatin1("/old-user/profile/tdata/hq-archive/10/hq-d777.mp4");
	const auto oldLegacy = QString::fromLatin1("/old-user/profile/tdata/hq-archive/10/hq-20_30_40_777.bin");
	Ayu::Archive::Budget::Prune(moved, { oldModern, oldLegacy });
	CHECK(QFile::exists(modern));
	CHECK(QFile::exists(legacy));
	CHECK(!QFile::exists(movedOrphan));

	CHECK(Ayu::Archive::Budget::Resolve(moved, oldModern) == QFileInfo(modern).canonicalFilePath());
	CHECK(Ayu::Archive::Budget::Resolve(moved, oldLegacy) == QFileInfo(legacy).canonicalFilePath());
	CHECK(Ayu::Archive::Budget::Resolve(moved,
		QString::fromLatin1("C:\\Users\\old\\tdata\\hq-archive\\10\\hq-d777.mp4")) == QFileInfo(modern).canonicalFilePath());
	CHECK(Ayu::Archive::Budget::Resolve(moved, movedOrphan).isEmpty());
	CHECK(Ayu::Archive::Budget::Resolve(moved, {}).isEmpty());
	CHECK(Ayu::Archive::Budget::Resolve(moved, foreign).isEmpty());
	const auto link = moved + QString::fromLatin1("/hq-link.mp4");
	CHECK(QFile::link(foreign, link));
	CHECK(Ayu::Archive::Budget::Resolve(moved, link).isEmpty());
	Ayu::Archive::Budget::Prune(moved, { oldModern, oldLegacy });
	CHECK(QFileInfo(link).isSymLink());
	CHECK(QFile::exists(foreign));

	const auto original = root + QString::fromLatin1("/before/tdata/hq-archive/10");
	CHECK(QDir().mkpath(original));
	const auto saved = original + QString::fromLatin1("/hq-p999.jpg");
	CHECK(Ayu::Archive::Budget::Copy({}, saved, QByteArray("photo")));
	CHECK(QDir(root).rename(QString::fromLatin1("before"), QString::fromLatin1("after")));
	const auto relocated = root + QString::fromLatin1("/after/tdata/hq-archive/10");
	Ayu::Archive::Budget::Prune(relocated, { saved });
	CHECK(!QFile::exists(saved));
	CHECK(!Ayu::Archive::Budget::Resolve(relocated, saved).isEmpty());

}
