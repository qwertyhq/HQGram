#include <QtCore/QCoreApplication>
#include <QtCore/QDir>
#include <QtCore/QFile>
#include <QtCore/QTemporaryDir>
#include <functional>
#include <cassert>
#include <iostream>

template <typename Signature>
using Fn = std::function<Signature>;

#include "core/update_hq_win.cpp"

namespace {

void Write(const QString &name) {
	auto file = QFile(name);
	assert(file.open(QIODevice::WriteOnly));
	assert(file.write("test") == 4);
}

} // namespace

int main(int argc, char **argv) {
	const auto app = QCoreApplication(argc, argv);
	const auto temporary = QTemporaryDir();
	assert(temporary.isValid());
	const auto root = temporary.path();
	const auto installed = root + QString::fromLatin1("/HQGram Desktop");
	const auto portable = root + QString::fromLatin1("/portable");
	assert(QDir().mkpath(installed));
	assert(QDir().mkpath(portable));
	const auto executable = installed + QString::fromLatin1("/HQGram.exe");
	const auto uninstall = installed + QString::fromLatin1("/unins000.exe");
	Write(executable);
	Write(uninstall);
	Write(portable + QString::fromLatin1("/HQGram.exe"));
	const auto quoted = QString::fromLatin1("\"") + uninstall + QString::fromLatin1("\"");
	assert(Core::RegisteredDirectory(executable, installed, quoted) == QFileInfo(installed).canonicalFilePath());
	assert(Core::RegisteredDirectory(executable, installed + QDir::separator(), quoted) == QFileInfo(installed).canonicalFilePath());
	assert(Core::RegisteredDirectory(executable, installed, uninstall) == QFileInfo(installed).canonicalFilePath());
	assert(Core::RegisteredDirectory(executable, installed, quoted + QString::fromLatin1(" /SILENT")).isEmpty());
	assert(Core::RegisteredDirectory(executable, installed, quoted + QString::fromLatin1("evil")).isEmpty());
	assert(Core::RegisteredDirectory(executable, portable, quoted).isEmpty());
	assert(Core::RegisteredDirectory(portable + QString::fromLatin1("/HQGram.exe"), installed, quoted).isEmpty());
	assert(Core::RegisteredDirectory(executable, installed, QString()).isEmpty());
	assert(Core::RegisteredDirectory(executable, QString(), quoted).isEmpty());
	const auto foreign = installed + QString::fromLatin1("/foreign.exe");
	Write(foreign);
	assert(Core::RegisteredDirectory(executable, installed, foreign).isEmpty());
	assert(QFile::remove(uninstall));
	assert(Core::RegisteredDirectory(executable, installed, quoted).isEmpty());
	const auto work = root + QString::fromLatin1("/profile & settings");
	const auto arguments = Core::InstallerArguments(installed, work, 1234);
	assert(arguments == QStringList({
		QString::fromLatin1("/SILENT"),
		QString::fromLatin1("/SP-"),
		QString::fromLatin1("/SUPPRESSMSGBOXES"),
		QString::fromLatin1("/NOCANCEL"),
		QString::fromLatin1("/NORESTART"),
		QString::fromLatin1("/HQRESTART=1"),
		QString::fromLatin1("/HQWAITPID=1234"),
		QString::fromLatin1("/HQWORKDIR=") + QDir::toNativeSeparators(work),
		QString::fromLatin1("/DIR=") + QDir::toNativeSeparators(installed),
	}));
	assert(!arguments.contains(QString::fromLatin1("/HQMANY=1")));
	assert(Core::InstallerArguments(installed, work, 1234, true).contains(
		QString::fromLatin1("/HQMANY=1")));
	const auto ready = QString::fromLatin1("Local\\HQGramUpdate-test");
	assert(Core::InstallerArguments(installed, work, 1234, false, ready).back()
		== QString::fromLatin1("/HQREADY=") + ready);
	const auto cancel = QString::fromLatin1("Local\\HQGramCancel-test");
	assert(Core::InstallerArguments(installed, work, 1234, false, ready, cancel).back()
		== QString::fromLatin1("/HQCANCEL=") + cancel);
	std::cout << "Windows installed-copy and installer argument tests passed\n";
}
