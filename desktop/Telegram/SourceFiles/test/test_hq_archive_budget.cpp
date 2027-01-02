#include "ayu/features/archive/hq_archive_budget.h"

#include <QtCore/QCoreApplication>
#include <QtCore/QDir>
#include <QtCore/QFile>
#include <QtCore/QTemporaryDir>
#include <cassert>
#include <chrono>
#include <filesystem>
#include <iostream>

namespace {

void WriteFile(const QString &path, int size, int age) {
	auto file = QFile(path);
	assert(file.open(QIODevice::WriteOnly));
	assert(file.write(QByteArray(size, 'x')) == size);
	assert(file.flush());
	file.close();
	std::filesystem::last_write_time(
		path.toStdString(),
		std::filesystem::file_time_type::clock::now()
			- std::chrono::hours(24 * age));
}

} // namespace

int main(int argc, char **argv) {
	auto app = QCoreApplication(argc, argv);
	auto temporary = QTemporaryDir();
	assert(temporary.isValid());
	const auto root = temporary.path() + QString::fromLatin1("/archive");
	assert(QDir().mkpath(root));
	const auto oldest = root + QString::fromLatin1("/hq-old.bin");
	const auto middle = root + QString::fromLatin1("/hq-middle.bin");
	const auto newest = root + QString::fromLatin1("/hq-new.bin");
	const auto foreign = root + QString::fromLatin1("/keep.txt");
	const auto text = temporary.path() + QString::fromLatin1("/ayudata.db");
	WriteFile(oldest, 5, 3);
	WriteFile(middle, 7, 2);
	WriteFile(newest, 9, 1);
	WriteFile(foreign, 30, 5);
	WriteFile(text, 100, 5);
	const auto link = root + QString::fromLatin1("/hq-link.bin");
	assert(QFile::link(text, link));
#ifndef Q_OS_WIN
	const auto linked = temporary.path() + QString::fromLatin1("/linked");
	assert(QFile::link(root, linked));
	assert(!Ayu::Archive::Budget::Prune(linked, {}));
	assert(Ayu::Archive::Budget::Resolve(linked, oldest).isEmpty());
	Ayu::Archive::Budget::Enforce(linked, 1);
	assert(QFile::exists(oldest));
#endif
	assert(Ayu::Archive::Budget::Size(root) == 21);
	Ayu::Archive::Budget::Enforce(root, 0);
	assert(Ayu::Archive::Budget::Size(root) == 21);
	Ayu::Archive::Budget::Enforce(root, 10);
	assert(!QFile::exists(oldest));
	assert(!QFile::exists(middle));
	assert(QFile::exists(newest));
	assert(QFile::exists(foreign));
	assert(QFileInfo(text).size() == 100);
	assert(QFile::exists(link));
	assert(Ayu::Archive::Budget::Size(root) == 9);
	const auto copied = root + QString::fromLatin1("/hq-copy.bin");
	assert(Ayu::Archive::Budget::Copy(text, copied));
	assert(QFileInfo(copied).size() == 100);
	const auto missing = root + QString::fromLatin1("/hq-missing.bin");
	assert(!Ayu::Archive::Budget::Copy(text + QString::fromLatin1("-missing"), missing));
	assert(!QFile::exists(missing));
	assert(!Ayu::Archive::Budget::Copy(missing, copied, {}, true));
	assert(QFileInfo(copied).size() == 100);
	assert(Ayu::Archive::Budget::Copy(newest, copied, {}, true));
	assert(QFileInfo(copied).size() == 9);
	const auto memory = root + QString::fromLatin1("/hq-memory.bin");
	assert(Ayu::Archive::Budget::Copy({}, memory, QByteArray("photo bytes")));
	assert(QFileInfo(memory).size() == 11);
	assert(!Ayu::Archive::Budget::Copy({}, root + QString::fromLatin1("/hq-empty.bin")));
	assert(!Ayu::Archive::Budget::Copy(text, link));
	Ayu::Archive::Budget::Enforce(root, 1);
	assert(Ayu::Archive::Budget::Size(root) == 0);
	assert(QFileInfo(text).size() == 100);
	std::cout << "Archive budget tests passed\n";
}
