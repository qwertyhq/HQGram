#include "core/update_hq_linux.h"
#include "core/update_hq_cache.h"
#include "core/update_hq_deb.h"

#include <QtCore/QCoreApplication>
#include <QtCore/QDir>
#include <QtCore/QFile>
#include <QtCore/QFileInfo>
#include <QtCore/QTextStream>
#include <QtCore/QThread>

#include <sys/resource.h>
#include <signal.h>

namespace {

void Write(const QString &path, const QByteArray &data) {
	auto file = QFile(path);
	if (!file.open(QIODevice::WriteOnly) || file.write(data) != data.size()) {
		std::abort();
	}
}

} // namespace

int main(int argc, char **argv) {
	using namespace Core::HQLinuxUpdate;
	if (const auto result = RunPackageInstaller(argc, argv, 7540300)) {
		return *result;
	}
	if (argc == 3 && QByteArray(argv[1]) == "pkexec") {
		return int(InstallPackage(QFile::decodeName(argv[2])));
	}
	if (argc == 3 && QByteArray(argv[1]) == "restart") {
		using namespace Qt::StringLiterals;
		SchedulePackageRestart(QFile::decodeName(argv[2]),
			{ u"-many"_s, u"-url"_s, u"-startintray"_s });
		RestartPackageIfRequested();
		return 3;
	}
	if (argc == 3 && QByteArray(argv[1]) == "cache") {
		const auto manifest = Core::ReadHQCache(QFile::decodeName(argv[2]), 7540300);
		if (!manifest) {
			return 3;
		}
		QTextStream(stdout) << Core::HQCacheDetails::PlatformAsset(*manifest).name;
		return 0;
	}
	if (const auto result = Core::HQLinuxUpdate::RunHelper(argc, argv, 7540300)) {
		return *result;
	}
	auto app = QCoreApplication(argc, argv);
	const auto args = app.arguments();
	if (args.size() == 2 && args[1] == QLatin1StringView("hold")) {
		if (!Core::HQLinuxUpdate::RegisterInstance(
			Core::HQLinuxUpdate::ExecutablePath())) {
			return 2;
		}
		QThread::sleep(20);
		return 0;
	}
	if (args.size() >= 3 && args[1] == QLatin1StringView("-workdir")) {
		const auto work = args[2];
		const auto crash = QFileInfo::exists(work + QString::fromLatin1("/crash"));
		const auto noReady = QFileInfo::exists(
			work + QString::fromLatin1("/no-ready"));
		if (crash && qEnvironmentVariableIsSet("HQGRAM_UPDATE_READY")) {
			return 99;
		}
		if (!Core::HQLinuxUpdate::RegisterInstance(
			Core::HQLinuxUpdate::ExecutablePath())) {
			return 2;
		}
		Write(work + QString::fromLatin1("/started"), work.toUtf8());
		if (noReady && qEnvironmentVariableIsSet("HQGRAM_UPDATE_READY")) {
			signal(SIGTERM, SIG_IGN);
			signal(SIGXFSZ, SIG_IGN);
			auto limit = rlimit{ 0, 0 };
			if (setrlimit(RLIMIT_FSIZE, &limit) != 0) {
				return 2;
			}
			Core::HQLinuxUpdate::ConfirmStarted();
			QThread::sleep(200);
			return 3;
		}
		if (crash || noReady) {
			Write(work + QString::fromLatin1("/rolled-back"), {});
		} else {
			Core::HQLinuxUpdate::ConfirmStarted();
			Write(work + QString::fromLatin1("/confirmed"), {});
		}
		QThread::sleep(1);
		return 0;
	}
	if (args.size() != 5) {
		return 2;
	}
	auto envelope = QFile(args[3]);
	if (!envelope.open(QIODevice::ReadOnly)) {
		return 2;
	}
	const auto target = QFileInfo(args[0]).canonicalFilePath();
	const auto prepared = Core::HQLinuxUpdate::Prepare(
		args[2], target, envelope.readAll(), 7540300);
	if (prepared.root.isEmpty()) {
		return 3;
	}
	if (args[1] == QLatin1StringView("update")) {
		return Core::HQLinuxUpdate::Launch(prepared, args[4], {})
			&& Core::HQLinuxUpdate::Commit(prepared) ? 0 : 4;
	}
	if (args[1] == QLatin1StringView("no-consent")) {
		return Core::HQLinuxUpdate::Launch(prepared, args[4], {}) ? 0 : 4;
	}
	if (args[1] == QLatin1StringView("cancel")) {
		if (!Core::HQLinuxUpdate::Launch(prepared, args[4], {})) {
			return 4;
		}
		Core::HQLinuxUpdate::Cancel(prepared);
		return 0;
	}
	QTextStream(stdout) << prepared.root << Qt::endl;
	return 0;
}
