#include "core/update_hq_linux.h"
#include "core/update_hq_deb_paths.h"
#include "core/update_hq_verify.h"

#include <QtCore/QCryptographicHash>
#include <QtCore/QDir>
#include <QtCore/QElapsedTimer>
#include <QtCore/QFile>
#include <QtCore/QFileInfo>
#include <QtCore/QProcess>
#include <QtCore/QProcessEnvironment>
#include <QtCore/QTemporaryDir>
#include <QtCore/QThread>

#include <lzma.h>
#include <sys/file.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <fcntl.h>
#include <signal.h>
#include <unistd.h>

#include <algorithm>
#include <array>
#include <cerrno>
#include <cstdio>
#include <memory>

namespace Core::HQLinuxUpdate {
namespace {

constexpr auto kMaxBinary = qint64(1024) * 1024 * 1024;
constexpr auto kMaxArchive = qint64(512) * 1024 * 1024;
constexpr auto kWaitParent = 10 * 60 * 1000;
constexpr auto kWaitReady = 90 * 1000;
constexpr auto kWaitHelper = 180 * 1000;
constexpr auto kPoll = 100UL;
int InstanceLock = -1;

struct CloseDescriptor {
	void operator()(int *descriptor) const {
		if (*descriptor >= 0) {
			close(*descriptor);
		}
		delete descriptor;
	}
};

using Descriptor = std::unique_ptr<int, CloseDescriptor>;

QString Child(const QString &root, const char *name) {
	return root + QLatin1Char('/') + QString::fromLatin1(name);
}

bool PlainFile(const QString &path) {
	struct stat info = {};
	return lstat(QFile::encodeName(path).constData(), &info) == 0
		&& S_ISREG(info.st_mode)
		&& info.st_uid == geteuid();
}

bool PrivateRoot(const QString &path, const QString &target) {
	struct stat info = {};
	return QFileInfo(path).path() == QFileInfo(target).path()
		&& QFileInfo(path).fileName().startsWith(
			QLatin1StringView(".hqgram-update-"))
		&& QFileInfo(path).canonicalFilePath() == path
		&& lstat(QFile::encodeName(path).constData(), &info) == 0
		&& S_ISDIR(info.st_mode)
		&& info.st_uid == geteuid()
		&& (info.st_mode & 0777) == 0700;
}

bool Managed(const QString &target) {
	if (qEnvironmentVariableIsSet("FLATPAK_ID")
		|| qEnvironmentVariableIsSet("SNAP")
		|| qEnvironmentVariableIsSet("SNAP_NAME")
		|| QFileInfo::exists(QString::fromLatin1("/.flatpak-info"))) {
		return true;
	}
	for (const auto prefix : { "/usr/", "/bin/", "/sbin/", "/lib/",
			"/lib64/", "/snap/", "/nix/store/", "/app/" }) {
		if (target.startsWith(QLatin1StringView(prefix))) {
			return true;
		}
	}
	return false;
}

bool Writable(const QString &target) {
	const auto parent = QFileInfo(target).path();
	struct stat info = {};
	return !target.isEmpty()
		&& !Managed(target)
		&& QFileInfo(target).canonicalFilePath() == target
		&& PlainFile(target)
		&& stat(QFile::encodeName(parent).constData(), &info) == 0
		&& (info.st_mode & 0222)
		&& access(QFile::encodeName(parent).constData(), W_OK | X_OK) == 0;
}

Descriptor Lock(const QString &target, int operation, int *error = nullptr) {
	const auto path = Child(QFileInfo(target).path(), ".hqgram-update.lock");
	const auto descriptor = open(QFile::encodeName(path).constData(),
		O_RDWR | O_CREAT | O_NOFOLLOW | O_CLOEXEC, 0600);
	auto result = Descriptor(new int(descriptor));
	struct stat info = {};
	if (descriptor < 0
		|| fstat(descriptor, &info) != 0
		|| !S_ISREG(info.st_mode)
		|| info.st_uid != geteuid()
		|| (info.st_mode & 0777) != 0600
		|| flock(descriptor, operation | LOCK_NB) != 0) {
		if (error) {
			*error = errno;
		}
		return {};
	}
	return result;
}

bool SameFile(const QString &first, const QString &second) {
	struct stat a = {};
	struct stat b = {};
	return stat(QFile::encodeName(first).constData(), &a) == 0
		&& stat(QFile::encodeName(second).constData(), &b) == 0
		&& a.st_dev == b.st_dev
		&& a.st_ino == b.st_ino;
}

bool Other(const QString &target, qint64 ignored) {
	const auto processes = QDir(QString::fromLatin1("/proc")).entryList(
		QDir::Dirs | QDir::NoDotAndDotDot);
	for (const auto &name : processes) {
		auto valid = false;
		const auto pid = name.toLongLong(&valid);
		if (valid && pid != getpid() && pid != ignored
			&& SameFile(QString::fromLatin1("/proc/") + name
				+ QString::fromLatin1("/exe"), target)) {
			return true;
		}
	}
	return false;
}

bool Alive(qint64 pid) {
	if (pid <= 1 || (kill(pid_t(pid), 0) != 0 && errno != EPERM)) {
		return false;
	}
	auto status = QFile(QString::fromLatin1("/proc/")
		+ QString::number(pid) + QString::fromLatin1("/stat"));
	if (status.open(QIODevice::ReadOnly)) {
		const auto data = status.readAll();
		const auto end = data.lastIndexOf(')');
		if (end >= 0 && data.mid(end + 1).trimmed().startsWith('Z')) {
			return false;
		}
	}
	return true;
}

bool Write(const QString &path, const QByteArray &data) {
	auto file = QFile(path);
	return file.open(QIODevice::WriteOnly | QIODevice::NewOnly)
		&& file.write(data) == data.size()
		&& file.flush()
		&& fsync(file.handle()) == 0;
}

QByteArray Read(const QString &path, qint64 maximum) {
	if (!PlainFile(path)) {
		return {};
	}
	auto file = QFile(path);
	return file.size() <= maximum && file.open(QIODevice::ReadOnly)
		? file.read(maximum + 1)
		: QByteArray();
}

class TarStream {
public:
	explicit TarStream(QFile &input);
	~TarStream();
	[[nodiscard]] QByteArray read(qint64 size);
	[[nodiscard]] bool finished();

private:
	QFile &_input;
	lzma_stream _stream = LZMA_STREAM_INIT;
	std::array<uint8_t, 65536> _compressed;
	bool _valid = false;
	bool _end = false;

};

TarStream::TarStream(QFile &input) : _input(input) {
	_valid = lzma_stream_decoder(&_stream, 128 * 1024 * 1024, 0) == LZMA_OK;
}

TarStream::~TarStream() {
	lzma_end(&_stream);
}

QByteArray TarStream::read(qint64 size) {
	auto result = QByteArray(int(size), Qt::Uninitialized);
	_stream.next_out = reinterpret_cast<uint8_t*>(result.data());
	_stream.avail_out = size_t(size);
	while (_valid && !_end && _stream.avail_out) {
		if (!_stream.avail_in) {
			const auto count = _input.read(
				reinterpret_cast<char*>(_compressed.data()), _compressed.size());
			if (count < 0) {
				_valid = false;
				break;
			}
			_stream.next_in = _compressed.data();
			_stream.avail_in = size_t(count);
		}
		const auto status = lzma_code(&_stream,
			_input.atEnd() ? LZMA_FINISH : LZMA_RUN);
		if (status == LZMA_STREAM_END) {
			_end = true;
		} else if (status != LZMA_OK) {
			_valid = false;
		}
	}
	result.resize(int(size - qint64(_stream.avail_out)));
	return result;
}

bool TarStream::finished() {
	return _valid && _end && !_stream.avail_in && _input.atEnd();
}

std::optional<quint64> Octal(const QByteArray &bytes) {
	auto result = quint64(0);
	auto found = false;
	for (const auto character : bytes) {
		if (character == ' ' || character == '\0') {
			continue;
		}
		if (character < '0' || character > '7'
			|| result > (quint64(kMaxBinary) >> 3)) {
			return std::nullopt;
		}
		found = true;
		result = (result << 3) + quint64(character - '0');
	}
	return found ? std::optional(result) : std::nullopt;
}

bool Extract(const QString &archive, const QString &output, bool compare = false) {
	auto input = QFile(archive);
	if (!input.open(QIODevice::ReadOnly)) {
		return false;
	}
	auto stream = TarStream(input);
	auto found = false;
	auto directory = false;
	for (;;) {
		const auto header = stream.read(512);
		if (header.size() != 512) {
			return false;
		}
		if (header == QByteArray(512, '\0')) {
			if (!found || stream.read(512) != QByteArray(512, '\0')) {
				return false;
			}
			auto padding = qint64(0);
			for (;;) {
				const auto tail = stream.read(512);
				if (tail.isEmpty()) {
					return stream.finished();
				}
				padding += tail.size();
				if (padding > 65536 || tail != QByteArray(tail.size(), '\0')) {
					return false;
				}
			}
		}
		const auto checksum = Octal(header.mid(148, 8));
		const auto size = Octal(header.mid(124, 12));
		auto sum = quint64(0);
		for (auto i = 0; i != 512; ++i) {
			sum += (i >= 148 && i < 156) ? 32 : uchar(header[i]);
		}
		const auto name = header.first(100).split('\0').first();
		if (!checksum || *checksum != sum || !size
			|| *size > quint64(kMaxBinary)
			|| !header.mid(345, 155).split('\0').first().isEmpty()
			|| !header.mid(157, 100).split('\0').first().isEmpty()) {
			return false;
		}
		if (name == "HQGram/" && header[156] == '5'
			&& !directory && !*size) {
			directory = true;
			continue;
		}
		if (name != "HQGram/HQGram" || found || !*size
			|| (header[156] != '\0' && header[156] != '0')) {
			return false;
		}
		found = true;
		auto file = QFile(output);
		if (!file.open(compare ? QIODevice::ReadOnly
			: (QIODevice::WriteOnly | QIODevice::NewOnly))
			|| (compare && file.size() != qint64(*size))) {
			return false;
		}
		auto remaining = qint64(*size);
		while (remaining) {
			const auto amount = std::min(remaining, qint64(65536));
			const auto part = stream.read(amount);
			if (part.size() != amount
				|| (compare ? file.read(amount) != part : file.write(part) != amount)) {
				return false;
			}
			remaining -= amount;
		}
		const auto padding = (512 - qint64(*size % 512)) % 512;
		if (stream.read(padding).size() != padding) {
			return false;
		}
		if (!compare
			&& (!file.setPermissions(QFile::ReadOwner | QFile::WriteOwner
				| QFile::ExeOwner | QFile::ReadGroup | QFile::ExeGroup
				| QFile::ReadOther | QFile::ExeOther)
				|| !file.flush() || fsync(file.handle()) != 0)) {
			return false;
		}
	}
}

bool VerifyArchive(const QString &path, const HQAsset &asset) {
	if (!PlainFile(path) || asset.size > kMaxArchive) {
		return false;
	}
	auto file = QFile(path);
	auto hash = QCryptographicHash(QCryptographicHash::Sha256);
	return file.open(QIODevice::ReadOnly)
		&& file.size() <= kMaxArchive
		&& hash.addData(&file)
		&& VerifyHQFile(asset, file.size(), hash.result());
}

bool Rename(const QString &from, const QString &to) {
	return rename(QFile::encodeName(from).constData(),
		QFile::encodeName(to).constData()) == 0;
}

bool Start(const QString &target, const QStringList &arguments,
		const QString &ready, qint64 &pid) {
	auto environment = QProcessEnvironment::systemEnvironment();
	environment.remove(QString::fromLatin1("HQGRAM_UPDATE_READY"));
	if (!ready.isEmpty()) {
		environment.insert(QString::fromLatin1("HQGRAM_UPDATE_READY"), ready);
	}
	auto process = QProcess();
	process.setProgram(target);
	process.setArguments(arguments);
	process.setProcessEnvironment(environment);
	process.setWorkingDirectory(QFileInfo(target).path());
	process.setStandardInputFile(QProcess::nullDevice());
	process.setStandardOutputFile(QProcess::nullDevice());
	process.setStandardErrorFile(QProcess::nullDevice());
	return process.startDetached(&pid);
}

QByteArray ProcessStart(qint64 pid) {
	auto file = QFile(QString::fromLatin1("/proc/")
		+ QString::number(pid) + QString::fromLatin1("/stat"));
	if (!file.open(QIODevice::ReadOnly)) {
		return {};
	}
	const auto data = file.readAll();
	const auto end = data.lastIndexOf(')');
	const auto fields = data.mid(end + 1).simplified().split(' ');
	return end >= 0 && fields.size() > 19 ? fields[19] : QByteArray();
}

bool MatchesProcess(qint64 pid, const QByteArray &started,
		const QString &target) {
	return !started.isEmpty() && ProcessStart(pid) == started
		&& SameFile(QString::fromLatin1("/proc/") + QString::number(pid)
			+ QString::fromLatin1("/exe"), target)
		&& Alive(pid);
}

bool SignalProcess(int handle, qint64 pid, const QByteArray &started,
		const QString &target, int signal) {
	if (!MatchesProcess(pid, started, target)) {
		return false;
	}
	if (handle >= 0) {
#if defined SYS_pidfd_send_signal
		return syscall(SYS_pidfd_send_signal, handle, signal, nullptr, 0) == 0;
#else
		return false;
#endif
	}
	return kill(pid_t(pid), signal) == 0;
}

bool WaitReady(qint64 pid, const QString &ready, const QString &target) {
	const auto started = ProcessStart(pid);
	auto descriptor = -1;
#if defined SYS_pidfd_open
	descriptor = int(syscall(SYS_pidfd_open, pid_t(pid), 0));
#endif
	const auto handle = Descriptor(new int(descriptor));
	auto timer = QElapsedTimer();
	timer.start();
	while (timer.elapsed() < kWaitReady && MatchesProcess(pid, started, target)) {
		if (Read(ready, 64) == QByteArray::number(pid)) {
			return true;
		}
		QThread::msleep(kPoll);
	}
	if (SignalProcess(*handle, pid, started, target, SIGTERM)) {
		for (auto i = 0; i != 50 && MatchesProcess(pid, started, target); ++i) {
			QThread::msleep(kPoll);
		}
	}
	if (SignalProcess(*handle, pid, started, target, SIGKILL)) {
		for (auto i = 0; i != 50 && MatchesProcess(pid, started, target); ++i) {
			QThread::msleep(kPoll);
		}
	}
	return false;
}

int Replace(qint64 parent, const Prepared &prepared, int current,
		const QStringList &arguments) {
	const auto &target = prepared.target;
	const auto &root = prepared.root;
	if (parent <= 1 || target != ExecutablePath()
		|| !PrivateRoot(root, target) || !Writable(target)) {
		return 2;
	}
	const auto envelope = Read(Child(root, "manifest"), 65536);
	const auto manifest = VerifyHQManifest(envelope, current);
	if (!manifest || manifest->build <= current
		|| !VerifyArchive(Child(root, "archive"), manifest->linuxAsset)) {
		return 2;
	}
	const auto candidate = Child(root, "New");
	if (!PlainFile(candidate) || !Extract(Child(root, "archive"), candidate, true)
		|| !Write(Child(root, "helper-ready"), QByteArray::number(getpid()))) {
		return 2;
	}
	auto timer = QElapsedTimer();
	timer.start();
	while (Alive(parent)) {
		if (timer.elapsed() >= kWaitParent || Other(target, parent)
			|| !PrivateRoot(root, target)) {
			Cancel(prepared);
			return 3;
		}
		QThread::msleep(kPoll);
	}
	if (Read(Child(root, "commit"), 64) != QByteArray::number(parent)) {
		Cancel(prepared);
		return 3;
	}
	auto lock = Lock(target, LOCK_EX);
	if (Other(target, -1)) {
		Cancel(prepared);
		return 3;
	}
	if (!lock) {
		auto pid = qint64(0);
		const auto started = Start(target, arguments, {}, pid);
		Cancel(prepared);
		return started ? 4 : 5;
	}
	const auto previous = Child(root, "Previous");
	const auto linked = link(QFile::encodeName(target).constData(),
		QFile::encodeName(previous).constData()) == 0;
	if (!linked || !Rename(candidate, target)) {
		lock.reset();
		auto pid = qint64(0);
		const auto started = Start(target, arguments, {}, pid);
		Cancel(prepared);
		return started ? 4 : 5;
	}
	auto pid = qint64(0);
	const auto ready = Child(root, "ready");
	lock.reset();
	if (Start(target, arguments, ready, pid) && WaitReady(pid, ready, target)) {
		Cancel(prepared);
		return 0;
	}
	lock = Lock(target, LOCK_EX);
	if (!lock || Other(target, -1) || !Rename(previous, target)) {
		return 6;
	}
	lock.reset();
	const auto restarted = Start(target, arguments, {}, pid);
	if (restarted) {
		Cancel(prepared);
	}
	return restarted ? 7 : 8;
}

} // namespace

QString ExecutablePath() {
	auto buffer = QByteArray(65536, Qt::Uninitialized);
	const auto size = readlink("/proc/self/exe", buffer.data(), buffer.size());
	if (size > 0 && buffer.first(size) == QByteArray(kProgram) + " (deleted)") {
		return QString::fromLatin1(kProgram);
	}
	return size > 0 && size < buffer.size()
		? QFile::decodeName(buffer.first(size))
		: QString();
}

bool RegisterInstance(const QString &target) {
	if (InstanceLock >= 0 || !Writable(target)) {
		return true;
	}
	auto error = 0;
	auto lock = Lock(target, LOCK_SH, &error);
	if (!lock) {
		return error != EWOULDBLOCK && error != EAGAIN;
	}
	InstanceLock = *lock;
	*lock = -1;
	return true;
}

bool CanInstall(const QString &target) {
	return Writable(target) && !AnotherInstance(target);
}

bool AnotherInstance(const QString &target) {
	return Other(target, -1);
}

Prepared Prepare(const QString &archive, const QString &target,
		const QByteArray &envelope, int current) {
	const auto manifest = VerifyHQManifest(envelope, current);
	if (!manifest || manifest->build <= current
		|| !VerifyArchive(archive, manifest->linuxAsset)
		|| !CanInstall(target)) {
		return {};
	}
	auto staging = QTemporaryDir(Child(QFileInfo(target).path(),
		".hqgram-update-XXXXXX"));
	if (!staging.isValid()
		|| !QFile::copy(archive, Child(staging.path(), "archive"))
		|| !Write(Child(staging.path(), "manifest"), envelope)
		|| !VerifyArchive(Child(staging.path(), "archive"), manifest->linuxAsset)
		|| !Extract(Child(staging.path(), "archive"),
			Child(staging.path(), "New"))) {
		return {};
	}
	staging.setAutoRemove(false);
	return { staging.path(), target };
}

bool Launch(const Prepared &prepared, const QString &workdir,
		const QStringList &flags) {
	if (!CanInstall(prepared.target)
		|| prepared.target != ExecutablePath()
		|| !PrivateRoot(prepared.root, prepared.target)) {
		return false;
	}
	auto arguments = QStringList{
		QString::fromLatin1("-hqgram-update-helper"),
		QString::number(getpid()), prepared.root,
		QString::fromLatin1("-workdir"), workdir,
	};
	for (const auto &flag : flags) {
		if (flag == QLatin1StringView("-many")
			|| flag == QLatin1StringView("-startintray")) {
			arguments.push_back(flag);
		}
	}
	auto pid = qint64(0);
	if (!Start(prepared.target, arguments, {}, pid)) {
		return false;
	}
	auto timer = QElapsedTimer();
	timer.start();
	while (timer.elapsed() < kWaitHelper && Alive(pid)) {
		if (Read(Child(prepared.root, "helper-ready"), 64)
			== QByteArray::number(pid)) {
			return true;
		}
		QThread::msleep(kPoll);
	}
	return false;
}

bool Commit(const Prepared &prepared) {
	return PrivateRoot(prepared.root, prepared.target)
		&& Write(Child(prepared.root, "commit"), QByteArray::number(getpid()));
}

void Cancel(const Prepared &prepared) {
	if (PrivateRoot(prepared.root, prepared.target)) {
		QDir(prepared.root).removeRecursively();
	}
}

void ConfirmStarted() {
	const auto ready = qEnvironmentVariable("HQGRAM_UPDATE_READY");
	qunsetenv("HQGRAM_UPDATE_READY");
	const auto root = QFileInfo(ready).path();
	if (QFileInfo(ready).fileName() == QLatin1StringView("ready")
		&& PrivateRoot(root, ExecutablePath())
		&& PlainFile(Child(root, "Previous"))
		&& !SameFile(Child(root, "Previous"), ExecutablePath())) {
		Write(ready, QByteArray::number(getpid()));
	}
}

std::optional<int> RunHelper(int argc, char **argv, int current) {
	if (argc < 2 || QByteArray(argv[1]) != "-hqgram-update-helper") {
		return std::nullopt;
	}
	if (argc < 6 || argc > 8 || QByteArray(argv[4]) != "-workdir"
		|| !QFileInfo(QFile::decodeName(argv[5])).isAbsolute()) {
		return 2;
	}
	auto valid = false;
	const auto parent = QByteArray(argv[2]).toLongLong(&valid);
	if (!valid) {
		return 2;
	}
	auto arguments = QStringList();
	for (auto i = 4; i != argc; ++i) {
		const auto argument = QFile::decodeName(argv[i]);
		if (i >= 6 && (arguments.contains(argument)
			|| (argument != QLatin1StringView("-many")
				&& argument != QLatin1StringView("-startintray")))) {
			return 2;
		}
		arguments.push_back(argument);
	}
	return Replace(parent, { QFile::decodeName(argv[3]), ExecutablePath() },
		current, arguments);
}

} // namespace Core::HQLinuxUpdate
