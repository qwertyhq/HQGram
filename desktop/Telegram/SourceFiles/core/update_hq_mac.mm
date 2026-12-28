#include "core/update_hq_install.h"

#include "base/platform/mac/base_utilities_mac.h"
#include "settings.h"
#include "crl/crl_async.h"
#include "crl/crl_on_main.h"

#include <QtCore/QCoreApplication>
#include <QtCore/QDir>
#include <QtCore/QDirIterator>
#include <QtCore/QFile>
#include <QtCore/QFileInfo>
#include <QtCore/QProcess>
#include <QtCore/QTemporaryDir>
#include <AppKit/AppKit.h>
#include <sys/xattr.h>
#include <unistd.h>
#include <cerrno>

namespace Core {
namespace {

QString PreparedRoot;
QString PreparedTarget;
int PreparedBuild = 0;
quint64 Generation = 0;

QString BundlePath() {
	return QFileInfo(QCoreApplication::applicationDirPath()
		+ u"/../.."_q).canonicalFilePath();
}

bool Run(const QString &program, const QStringList &arguments) {
	auto process = QProcess();
	process.setProcessChannelMode(QProcess::ForwardedErrorChannel);
	process.start(program, arguments);
	if (!process.waitForStarted()) {
		return false;
	}
	if (!process.waitForFinished(180000)) {
		process.kill();
		process.waitForFinished();
		return false;
	}
	return process.exitStatus() == QProcess::NormalExit
		&& process.exitCode() == 0;
}

bool OtherInstance(const QString &target) {
	@autoreleasepool {
		for (NSRunningApplication *app in [[NSWorkspace sharedWorkspace] runningApplications]) {
			if (app.processIdentifier != getpid()
				&& QFileInfo(Platform::NS2QString(app.bundleURL.path))
					.canonicalFilePath() == target) {
				return true;
			}
		}
	}
	return false;
}

bool ValidBundle(const QString &bundle, int build) {
	@autoreleasepool {
		const auto info = [NSDictionary dictionaryWithContentsOfFile:
			Platform::Q2NSString(bundle + u"/Contents/Info.plist"_q)];
		return [info[@"CFBundleIdentifier"] isEqualToString:@"com.hqgram.desktop"]
			&& [info[@"CFBundleVersion"]
				isEqualToString:Platform::Q2NSString(QString::number(build))]
			&& Run(u"/usr/bin/codesign"_q,
				{ u"--verify"_q, u"--deep"_q, u"--strict"_q, bundle });
	}
}

bool PrepareVerifiedCopy(const QString &bundle) {
	// LSFileQuarantineEnabled also applies to files created by ditto.
	const auto clear = [](const QString &path) {
		return removexattr(
			QFile::encodeName(path).constData(),
			"com.apple.quarantine",
			XATTR_NOFOLLOW) == 0 || errno == ENOATTR;
	};
	auto files = QDirIterator(bundle,
		QDir::AllEntries | QDir::Hidden | QDir::System | QDir::NoDotAndDotDot,
		QDirIterator::Subdirectories);
	while (files.hasNext()) {
		if (!clear(files.next())) {
			return false;
		}
	}
	return clear(bundle);
}

QString Prepare(const QString &image, const QString &target, int build) {
	auto staging = QTemporaryDir(QFileInfo(target).path()
		+ u"/.hqgram-update-XXXXXX"_q);
	if (!staging.isValid()) {
		return {};
	}
	const auto root = staging.path();
	const auto mount = root + u"/mount"_q;
	const auto source = mount + u"/HQGram.app"_q;
	const auto copied = root + u"/New.app"_q;
	if (!QDir().mkdir(mount)) {
		return {};
	}
	const auto attached = Run(u"/usr/bin/hdiutil"_q, {
		u"attach"_q, u"-nobrowse"_q, u"-readonly"_q, u"-noautoopen"_q,
		u"-mountpoint"_q, mount, image,
	});
	const auto prepared = attached
		&& !QFileInfo(source).isSymLink()
		&& ValidBundle(source, build)
		&& Run(u"/usr/bin/ditto"_q, { u"--noqtn"_q, source, copied })
		&& ValidBundle(copied, build)
		&& PrepareVerifiedCopy(copied);
	const auto detached = !attached
		|| Run(u"/usr/bin/hdiutil"_q, { u"detach"_q, mount })
		|| Run(u"/usr/bin/hdiutil"_q, { u"detach"_q, u"-force"_q, mount });
	if (!prepared || !detached) {
		if (!detached) {
			staging.setAutoRemove(false);
		}
		return {};
	}
	QDir().rmdir(mount);
	staging.setAutoRemove(false);
	return root;
}

} // namespace

bool HQAnotherInstance() {
	return OtherInstance(BundlePath());
}

void HQConfirmInstall() {
	const auto ready = qEnvironmentVariable("HQGRAM_UPDATE_READY");
	qunsetenv("HQGRAM_UPDATE_READY");
	if (ready.isEmpty()) {
		return;
	}
	const auto file = QFileInfo(ready);
	const auto root = file.dir().absolutePath();
	const auto parent = QFileInfo(BundlePath()).path();
	if (file.fileName() != u"ready"_q
		|| QFileInfo(root).path() != parent
		|| !QFileInfo(root).fileName().startsWith(u".hqgram-update-"_q)
		|| QFileInfo(root).canonicalFilePath() != root) {
		return;
	}
	auto output = QFile(ready);
	if (output.open(QIODevice::WriteOnly | QIODevice::NewOnly)) {
		output.write(QByteArray::number(getpid()));
	}
}

bool HQCanInstall() {
	const auto target = BundlePath();
	const auto parent = QFileInfo(target).path();
	return !target.isEmpty()
		&& !target.startsWith(u"/Volumes/"_q)
		&& !target.contains(u"/AppTranslocation/"_q)
		&& access(QFile::encodeName(target).constData(), W_OK) == 0
		&& access(QFile::encodeName(parent).constData(), W_OK) == 0
		&& !OtherInstance(target);
}

void HQPrepareMac(const QString &path, int build, Fn<void(bool)> done) {
	HQCancelPrepared();
	if (!HQCanInstall()) {
		done(false);
		return;
	}
	const auto generation = Generation;
	const auto target = BundlePath();
	crl::async([=, done = std::move(done)] {
		const auto root = Prepare(path, target, build);
		crl::on_main([=, done = std::move(done)] {
			if (generation != Generation) {
				if (!root.isEmpty()) {
					crl::async([=] { QDir(root).removeRecursively(); });
				}
				return;
			}
			PreparedRoot = root;
			PreparedTarget = target;
			PreparedBuild = build;
			done(!root.isEmpty());
		});
	});
}

bool HQLaunchInstaller(const QString &path) {
	if (!HQCanInstall() || PreparedRoot.isEmpty()) {
		return false;
	}
	const auto helper = PreparedTarget + u"/Contents/Helpers/HQGramUpdater"_q;
	auto arguments = QStringList{
		QString::number(getpid()),
		PreparedTarget,
		PreparedRoot,
		QString::number(PreparedBuild),
		u"-workdir"_q,
		cWorkingDir(),
	};
	const auto original = QCoreApplication::arguments();
	for (const auto &flag : { u"-many"_q, u"-startintray"_q }) {
		if (original.contains(flag)) {
			arguments.push_back(flag);
		}
	}
	if (!QFileInfo::exists(path) || !QProcess::startDetached(helper, arguments)) {
		return false;
	}
	PreparedRoot.clear();
	PreparedTarget.clear();
	return true;
}

void HQCancelPrepared() {
	++Generation;
	if (!PreparedRoot.isEmpty()) {
		const auto root = std::exchange(PreparedRoot, QString());
		crl::async([=] { QDir(root).removeRecursively(); });
	}
	PreparedTarget.clear();
	PreparedBuild = 0;
}

} // namespace Core
