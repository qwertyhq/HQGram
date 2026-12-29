#include "core/update_hq_deb.h"
#include "core/update_hq_deb_paths.h"
#include "core/update_hq_linux.h"
#include "core/update_hq_verify.h"

#include <QtCore/QCryptographicHash>
#include <QtCore/QDir>
#include <QtCore/QFile>
#include <QtCore/QProcess>
#include <QtCore/QTemporaryDir>

#include <algorithm>
#include <cerrno>
#include <charconv>
#include <fcntl.h>
#include <signal.h>
#include <sys/stat.h>
#include <unistd.h>

namespace Core::HQLinuxUpdate {
namespace {

using namespace Qt::StringLiterals;

constexpr auto kMaxPackage = qint64(512) * 1024 * 1024;
constexpr auto kMaxManifest = 64 * 1024;

volatile sig_atomic_t Interrupted = 0;
QStringList RestartArguments;

void Interrupt(int) {
	Interrupted = 1;
}

bool TrustedProgram() {
	struct stat info = {};
	return ExecutablePath() == QLatin1StringView(kProgram)
		&& lstat(kProgram, &info) == 0
		&& S_ISREG(info.st_mode)
		&& !info.st_uid
		&& !(info.st_mode & 0022);
}

bool CopyFile(int directory, uid_t owner, const QString &name,
		const QString &destination, qint64 limit, bool exact) {
	const auto fd = openat(directory, QFile::encodeName(name).constData(),
		O_RDONLY | O_NOFOLLOW | O_NONBLOCK | O_CLOEXEC | O_NOCTTY);
	auto source = QFile();
	if (fd < 0) {
		return false;
	}
	struct stat info = {};
	if (fstat(fd, &info) != 0 || !S_ISREG(info.st_mode)
		|| info.st_uid != owner || info.st_size <= 0 || info.st_size > limit
		|| (exact && info.st_size != limit)
		|| !source.open(fd, QIODevice::ReadOnly, QFileDevice::AutoCloseHandle)) {
		close(fd);
		return false;
	}
	auto copy = QFile(destination);
	if (!copy.open(QIODevice::WriteOnly | QIODevice::NewOnly)) {
		return false;
	}
	auto left = qint64(info.st_size);
	while (left > 0 && !Interrupted) {
		const auto chunk = source.read(std::min(left, qint64(65536)));
		if (chunk.isEmpty() || copy.write(chunk) != chunk.size()) {
			return false;
		}
		left -= chunk.size();
	}
	return !left && copy.flush();
}

struct Command {
	int code = -1;
	QByteArray output;
	QByteArray error;
};

Command Run(const char *program, const QStringList &arguments) {
	if (Interrupted) {
		return {};
	}
	auto environment = QProcessEnvironment();
	environment.insert(u"PATH"_s, u"/usr/sbin:/usr/bin:/sbin:/bin"_s);
	environment.insert(u"LC_ALL"_s, u"C.UTF-8"_s);
	environment.insert(u"DEBIAN_FRONTEND"_s, u"noninteractive"_s);
	auto process = QProcess();
	process.setProcessEnvironment(environment);
	process.setWorkingDirectory(u"/"_s);
	process.setStandardInputFile(QProcess::nullDevice());
	process.start(QString::fromLatin1(program), arguments);
	if (!process.waitForFinished(-1)
		|| process.exitStatus() != QProcess::NormalExit) {
		return {};
	}
	return {
		process.exitCode(),
		process.readAllStandardOutput().trimmed(),
		process.readAllStandardError(),
	};
}

QByteArray InstalledVersion() {
	const auto query = Run(kQuery, {
		u"-W"_s, u"-f=${Status}\\n${Version}"_s, u"hqgram"_s,
	});
	const auto fields = query.output.split('\n');
	return !query.code && fields.size() == 2
			&& fields.front().endsWith(" ok installed")
		? fields.back()
		: QByteArray();
}

// The owner may be upgrading the package by hand right now.
QByteArray SettledVersion() {
	auto result = InstalledVersion();
	for (auto i = 0; result.isEmpty() && i != 60 && !Interrupted; ++i) {
		sleep(1);
		result = InstalledVersion();
	}
	return result;
}

bool NotOlder(const QByteArray &installed, const QString &version) {
	return !installed.isEmpty() && !Run(kDpkg, {
		u"--compare-versions"_s, QString::fromLatin1(installed), u"ge"_s, version,
	}).code;
}

PackageResult InstallCopy(const QString &path, const QString &version) {
	const auto field = [&](const QString &name, const QByteArray &expected) {
		const auto result = Run(kFields, { u"--field"_s, path, name });
		return !result.code && result.output == expected;
	};
	if (!field(u"Package"_s, "hqgram")
		|| !field(u"Architecture"_s, "amd64")
		|| !field(u"Version"_s, version.toLatin1())) {
		return PackageResult::Invalid;
	}
	const auto installed = SettledVersion();
	if (installed.isEmpty()) {
		return PackageResult::Failed;
	} else if (NotOlder(installed, version)) {
		return PackageResult::AlreadyInstalled;
	}
	const auto apt = access(kApt, F_OK) == 0;
	if (!apt && errno != ENOENT) {
		return PackageResult::Failed;
	}
	const auto result = apt
		? Run(kApt, {
			u"install"_s, u"-y"_s, u"--no-remove"_s, u"--no-install-recommends"_s,
			u"-o"_s, u"Dpkg::Lock::Timeout=60"_s,
			u"-o"_s, u"DPkg::Options::=--force-confold"_s, path,
		})
		: Run(kDpkg, { u"--install"_s, path });
	if (NotOlder(SettledVersion(), version)) {
		return result.code
			? PackageResult::AlreadyInstalled
			: PackageResult::Installed;
	}
	const auto error = result.error.toLower();
	return (error.contains("could not get lock")
		|| error.contains("unable to acquire the dpkg")
		|| error.contains("is locked by another process")
		|| error.contains("lock was locked by")
		|| error.contains("frontend lock is locked")
		|| error.contains("unable to lock directory"))
		? PackageResult::Busy
		: PackageResult::Failed;
}

PackageResult Stage(int directory, uid_t owner, int current) {
	auto stage = QTemporaryDir(QString::fromLatin1(kStage));
	if (!stage.isValid()) {
		return PackageResult::Failed;
	}
	const auto name = u"manifest.json"_s;
	auto file = QFile(stage.filePath(name));
	if (!CopyFile(directory, owner, name, file.fileName(), kMaxManifest, false)
		|| !file.open(QIODevice::ReadOnly)) {
		return PackageResult::Invalid;
	}
	const auto manifest = VerifyHQManifest(file.readAll(), 0);
	if (!manifest) {
		return PackageResult::Invalid;
	} else if (manifest->build <= current) {
		// The package was upgraded while the old program was still running.
		return PackageResult::AlreadyInstalled;
	}
	const auto &asset = manifest->linuxDeb;
	const auto path = stage.filePath(asset.name);
	auto package = QFile(path);
	auto hash = QCryptographicHash(QCryptographicHash::Sha256);
	if (asset.name.isEmpty() || asset.size > kMaxPackage
		|| !CopyFile(directory, owner, asset.name, path, asset.size, true)
		|| !package.open(QIODevice::ReadOnly) || !hash.addData(&package)
		|| !VerifyHQFile(asset, package.size(), hash.result())) {
		return PackageResult::Invalid;
	}
	return InstallCopy(path, asset.name.section('-', 1, 2));
}

} // namespace

bool IsPackage() {
	return TrustedProgram() && access(kList, F_OK) == 0;
}

std::optional<int> RunPackageInstaller(int argc, char **argv, int current) {
	if (argc < 2 || QByteArray(argv[1]) != "-hqgram-install-package") {
		return std::nullopt;
	}
	const auto uid = qgetenv("PKEXEC_UID");
	auto owner = uid_t();
	const auto end = uid.constData() + uid.size();
	const auto parsed = std::from_chars(uid.constData(), end, owner);
	struct stat self = {};
	struct stat program = {};
	if (argc != 3 || argv[2][0] != '/' || geteuid() != 0
		|| parsed.ec != std::errc() || parsed.ptr != end || owner == uid_t(-1)
		|| !TrustedProgram() || stat("/proc/self/exe", &self) != 0
		|| stat(kProgram, &program) != 0 || self.st_dev != program.st_dev
		|| self.st_ino != program.st_ino) {
		return int(PackageResult::Invalid);
	}
	for (const auto number : { SIGINT, SIGHUP, SIGTERM, SIGQUIT, SIGXFSZ }) {
		signal(number, Interrupt);
	}
	const auto directory = open(argv[2],
		O_RDONLY | O_DIRECTORY | O_NOFOLLOW | O_NONBLOCK | O_CLOEXEC);
	if (directory < 0) {
		return int(PackageResult::Invalid);
	}
	const auto result = Stage(directory, owner, current);
	close(directory);
	return int(result);
}

PackageResult InstallPackage(const QString &directory) {
	auto process = QProcess();
	process.setStandardInputFile(QProcess::nullDevice());
	process.start(QString::fromLatin1(kPkexec), {
		u"--disable-internal-agent"_s, QString::fromLatin1(kProgram),
		u"-hqgram-install-package"_s, QDir(directory).absolutePath(),
	});
	if (!process.waitForStarted()) {
		return PackageResult::NoAgent;
	}
	return process.waitForFinished(-1)
			&& process.exitStatus() == QProcess::NormalExit
		? PackageResult(process.exitCode())
		: PackageResult::Failed;
}

void SchedulePackageRestart(const QString &workdir, const QStringList &flags) {
	RestartArguments = { u"-workdir"_s, workdir };
	for (const auto &flag : { u"-many"_s, u"-startintray"_s }) {
		if (flags.contains(flag)) {
			RestartArguments.push_back(flag);
		}
	}
}

void RestartPackageIfRequested() {
	if (RestartArguments.isEmpty()) {
		return;
	}
	auto args = QList<QByteArray>{ QByteArray(kProgram) };
	for (const auto &arg : RestartArguments) {
		args.push_back(QFile::encodeName(arg));
	}
	auto pointers = QList<char*>();
	for (auto &arg : args) {
		pointers.push_back(arg.data());
	}
	pointers.push_back(nullptr);
	execv(kProgram, pointers.data());
}

} // namespace Core::HQLinuxUpdate
