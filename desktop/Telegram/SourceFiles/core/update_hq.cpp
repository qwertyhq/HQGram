#include "core/update_hq.h"

#include "api/api_stories.h"
#include "apiwrap.h"
#include "boxes/abstract_box.h"
#include "calls/calls_instance.h"
#include "core/update_hq_install.h"
#ifdef HQGRAM_PORTABLE_LINUX
#include "core/launcher.h"
#include "core/update_hq_deb.h"
#include "core/update_hq_linux.h"
#endif // HQGRAM_PORTABLE_LINUX
#include "data/data_download_manager.h"
#include "data/data_histories.h"
#include "data/data_session.h"
#include "export/export_manager.h"
#include "main/main_account.h"
#include "main/main_domain.h"
#include "main/main_session.h"
#include "settings.h"
#include "ui/text/format_values.h"
#include "ui/text/text_utilities.h"
#include "core/application.h"
#include "core/core_settings.h"
#include "core/update_hq_verify.h"
#include "core/update_hq_cache.h"
#include "ui/boxes/confirm_box.h"
#include "ui/effects/animations.h"
#include "ui/layers/generic_box.h"
#include "ui/painter.h"
#include "ui/rp_widget.h"
#include "ui/toast/toast.h"
#include "ui/widgets/labels.h"

#include <QtCore/QCoreApplication>
#include <QtCore/QCryptographicHash>
#include <QtCore/QDateTime>
#include <QtCore/QDir>
#include <crl/crl_async.h>
#include <crl/crl_on_main.h>
#include <QtCore/QSaveFile>
#include <QtCore/QTimer>
#include <QtGui/QDesktopServices>
#include <QtNetwork/QNetworkAccessManager>
#include <QtNetwork/QNetworkReply>

#include <thread>

// AyuGram includes
#include "ayu/hq_build.h"
#include "ayu/hq_update_lang.h"

#include "styles/palette.h"
#include "styles/style_layers.h"


#if defined Q_OS_WIN || defined Q_OS_MACOS || defined HQGRAM_PORTABLE_LINUX
namespace Core {
namespace {

constexpr auto kEnabled = std::string_view("hq.updates.enabled");
constexpr auto kLast = std::string_view("hq.updates.last");
constexpr auto kDay = 86400;
constexpr auto kHour = 3600;
constexpr auto kAttempts = 5;
constexpr auto kCheckTimeout = 10000;
constexpr auto kDownloadTimeout = 15000;
constexpr auto kRetryDelay = crl::time(2000);
constexpr auto kProgressRefresh = crl::time(100);
constexpr auto kLoadingPeriod = crl::time(1400);
constexpr auto kResultDuration = crl::time(4000);
constexpr auto kEnvelopeLimit = 64 * 1024;

QString ReleaseUrl() {
	return u"https://github.com/qwertyhq/HQGram/releases/"_q;
}

QString CacheDirectory() {
	return cWorkingDir() + u"tdata/hq-updates"_q;
}

// A file, because the preferences are reset on start without an account.
QString PendingPath() {
	return CacheDirectory() + u"/pending"_q;
}

void WritePendingBuild(uint64 build) {
	auto file = QSaveFile(PendingPath());
	if (!QDir().mkpath(CacheDirectory())
		|| !file.open(QIODevice::WriteOnly)
		|| file.write(QByteArray::number(quint64(build))) <= 0
		|| !file.commit()) {
		LOG(("HQGram update: could not remember the expected build."));
	}
}

[[nodiscard]] uint64 ReadPendingBuild() {
	auto file = QFile(PendingPath());
	return file.open(QIODevice::ReadOnly) ? file.read(32).toULongLong() : 0;
}

bool Busy() {
	if (Quitting() || App().passcodeLocked()
		|| App().calls().inCall() || App().calls().inGroupCall()
		|| App().downloadManager().loadingInProgress()
		|| App().exportManager().inProgress()) {
		return true;
	}
	if (App().domain().started()) {
		for (const auto &[index, account] : App().domain().accounts()) {
			if (const auto session = account->maybeSession()) {
				if (session->uploadsInProgress()
					|| session->api().stories().posting()
					|| session->data().histories().sendsInProgress()) {
					return true;
				}
			}
		}
	}
	return false;
}

enum class Phase {
	Idle,
	Available,
	Ready,
	Failed,
	Verifying,
	Checking,
	Downloading,
	Preparing,
	InstallingPackage,
	Installed,
};

struct Progress {
	Phase stage = Phase::Idle;
	int64 ready = 0;
	int64 total = 0;

	friend inline bool operator==(const Progress&, const Progress&) = default;
};

rpl::variable<Progress> Current;

QString StatusText(const Progress &progress, bool button) {
	switch (progress.stage) {
	case Phase::Downloading:
		return Ayu::UpdatePercentText(progress.total
			? int(progress.ready * 100 / progress.total)
			: 0);
	case Phase::Verifying:
	case Phase::Preparing: return Ayu::UpdateVerifyingText();
	case Phase::InstallingPackage: return Ayu::UpdateInstallingText();
	case Phase::Installed: return Ayu::UpdateInstalledShortText();
	case Phase::Ready: return Ayu::UpdateReadyText();
	default: break;
	}
	if (button) {
		return {};
	}
	switch (progress.stage) {
	case Phase::Available: return Ayu::UpdateAvailableText();
	case Phase::Failed: return Ayu::UpdateRetryText();
	case Phase::Checking: return Ayu::UpdateCheckingText();
	default: return Ayu::UpdateCheckText();
	}
}

QString ProgressText(const Progress &progress) {
	switch (progress.stage) {
	case Phase::Checking: return Ayu::UpdateCheckingText();
	case Phase::Downloading: return Ayu::UpdateDownloadingText(
		progress.total ? int(progress.ready * 100 / progress.total) : 0,
		Ui::FormatSizeText(progress.ready),
		Ui::FormatSizeText(progress.total));
	case Phase::Preparing: return Ayu::UpdatePreparingText();
	case Phase::InstallingPackage: return Ayu::UpdatePasswordText();
	default: return StatusText(progress, false);
	}
	return QString();
}

// Filled up to the downloaded part, a running block while the end is unknown.
class ProgressLine final : public Ui::RpWidget {
public:
	ProgressLine(QWidget *parent, rpl::producer<Progress> progress);

protected:
	void paintEvent(QPaintEvent *e) override;
	int resizeGetHeight(int newWidth) override;

private:
	Progress _progress;
	Ui::Animations::Basic _loading;
	crl::time _started = 0;
};

ProgressLine::ProgressLine(QWidget *parent, rpl::producer<Progress> progress)
: RpWidget(parent)
, _loading([=, this] { update(); }) {
	std::move(progress) | rpl::on_next([=, this](const Progress &value) {
		_progress = value;
		if (value.stage == Phase::Downloading) {
			_loading.stop();
		} else if (!_loading.animating()) {
			_started = crl::now();
			_loading.start();
		}
		update();
	}, lifetime());
}

int ProgressLine::resizeGetHeight(int newWidth) {
	return style::ConvertScale(6);
}

void ProgressLine::paintEvent(QPaintEvent *e) {
	auto p = QPainter(this);
	auto hq = PainterHighQualityEnabler(p);
	const auto full = QRectF(rect());
	const auto radius = full.height() / 2.;
	auto shape = QPainterPath();
	shape.addRoundedRect(full, radius, radius);
	p.setClipPath(shape);
	p.fillRect(full, st::windowBgOver);
	auto part = full;
	if (_progress.stage == Phase::Downloading) {
		part.setWidth(_progress.total
			? (full.width() * _progress.ready / _progress.total)
			: 0.);
	} else {
		const auto elapsed = (crl::now() - _started) % kLoadingPeriod;
		part.setWidth(full.width() * 0.3);
		part.moveLeft(-part.width()
			+ (full.width() + part.width()) * elapsed / kLoadingPeriod);
	}
	p.setPen(Qt::NoPen);
	p.setBrush(st::windowBgActive);
	p.drawRoundedRect(part, radius, radius);
}

void ProgressBox(
		not_null<Ui::GenericBox*> box,
		rpl::producer<Progress> progress,
		Fn<void()> cancel) {
	box->setTitle(rpl::single(Ayu::UpdateTitleText()));
	box->addRow(object_ptr<Ui::FlatLabel>(
		box,
		rpl::duplicate(progress) | rpl::map(ProgressText),
		st::boxLabel));
	box->addSkip(st::boxRowPadding.left() / 2);
	box->addRow(object_ptr<ProgressLine>(box, rpl::duplicate(progress)));
	box->addSkip(st::boxRowPadding.left() / 2);

	std::move(progress) | rpl::map([](const Progress &value) {
		return value.stage;
	}) | rpl::distinct_until_changed(
	) | rpl::on_next([=](Phase stage) {
		box->clearButtons();
		if (stage == Phase::Preparing || stage == Phase::Verifying
			|| stage == Phase::InstallingPackage) {
			return;
		}
		if (stage == Phase::Downloading) {
			box->addButton(rpl::single(Ayu::UpdateHideText()), [=] {
				box->closeBox();
			});
		}
		box->addButton(rpl::single(Ayu::UpdateCancelText()), cancel);
	}, box->lifetime());
}

class Download final : public QObject {
public:
	explicit Download(bool manual);
	void start(bool restoreOnly = false);
	void show();
	void check(bool manual);

private:
	void requestManifest();
	void requestFile();
	[[nodiscard]] bool retry();
	[[nodiscard]] bool acceptPart(QNetworkReply *reply);
	void restore(bool restoreOnly);
	void ready(const HQManifest &manifest, bool prompt);
	void download();
	void verify(bool installing);
	void showError();
	void showOffer();
	void offerPage(const QString &text);
#ifdef HQGRAM_PORTABLE_LINUX
	void packageFinished(HQLinuxUpdate::PackageResult result);
	void restartPackage();
#endif // HQGRAM_PORTABLE_LINUX
	[[nodiscard]] bool canInstall();
	void release();
	void showProgress();
	void closeProgress();
	void cancel();
	void request(const QUrl &url, int redirects);
	void consume(QNetworkReply *reply);
	void finish(QNetworkReply *reply, int redirects);
	void fail();
	void offer();
	void launch();
	void askRestart();
	void prepare();
	void install(bool ready);

	QNetworkAccessManager _network;
	bool _manual = false;
	QString _tag;
	QString _redirectTag;
#ifdef HQGRAM_PORTABLE_LINUX
	HQLinuxUpdate::Prepared _prepared;
#endif // HQGRAM_PORTABLE_LINUX
	HQAsset _asset;
	int _build = 0;
	int _attempt = 0;
	int64 _from = 0; // Where the current reply continues the file.
	int64 _best = 0; // The furthest place any attempt has reached.
	QByteArray _envelope;
	QSaveFile _file;
	QCryptographicHash _hash{ QCryptographicHash::Sha256 };
	QPointer<QNetworkReply> _reply;
	std::optional<HQManifest> _cached;
	QString _error;
	crl::time _progressShown = 0;
	base::weak_qptr<Ui::GenericBox> _box;
};

QPointer<Download> Active;

using HQCacheDetails::PlatformAsset;

Download::Download(bool manual)
: QObject(&App())
, _manual(manual) {
	Active = this;
}

void Download::release() {
	closeProgress();
	Active = nullptr;
	Current = Progress();
	deleteLater();
}

void Download::show() {
	_manual = true;
	switch (Current.current().stage) {
	case Phase::Available: showOffer(); break;
#ifdef HQGRAM_PORTABLE_LINUX
	case Phase::Installed:
		if (Busy()) {
			Ui::show(Ui::MakeInformBox(Ayu::UpdateInstalledText()));
		} else {
			Ui::show(Ui::MakeConfirmBox({
				.text = Ayu::UpdateRestartNowText(),
				.confirmed = crl::guard(this, [=, this] { restartPackage(); }),
				.cancelText = Ayu::UpdateLaterText(),
			}));
		}
		break;
#endif // HQGRAM_PORTABLE_LINUX
	case Phase::Ready:
		verify(false);
		showProgress();
		break;
	case Phase::Failed: showError(); break;
	default: showProgress(); break;
	}
}

void Download::check(bool manual) {
	switch (Current.current().stage) {
	case Phase::Ready:
	case Phase::Available:
	case Phase::Failed:
		release();
		(new Download(manual))->start();
		break;
	default:
		if (manual) {
			show();
		}
		break;
	}
}

void Download::showProgress() {
	if (_box) {
		return;
	}
	auto box = Box(
		ProgressBox,
		Current.value(),
		crl::guard(this, [=, this] { cancel(); }));
	_box = Ui::show(std::move(box), Ui::LayerOption::KeepOther);
}

void Download::closeProgress() {
	if (const auto box = _box.get()) {
		box->closeBox();
	}
	_box = nullptr;
}

void Download::cancel() {
	closeProgress();
	if (const auto reply = _reply.data()) {
		QObject::disconnect(reply, nullptr, this, nullptr);
		reply->abort();
	}
	_file.cancelWriting();
	release();
}

void Download::start(bool restoreOnly) {
	Current = Progress{ Phase::Checking };
	if (_manual) {
		showProgress();
	}
	restore(restoreOnly);
}

void Download::restore(bool restoreOnly) {
	const auto dir = CacheDirectory();
	const auto done = crl::guard(this, [=, this](std::optional<HQManifest> cached) {
		if (Active != this) {
			return;
		}
		_cached = std::move(cached);
		if (restoreOnly && _cached) {
			ready(*_cached, _manual);
		} else if (restoreOnly && !_manual) {
			release();
		} else {
			requestManifest();
		}
	});
	crl::async([=] {
		auto cached = ReadHQCache(dir, Ayu::kHQBuild);
		crl::on_main([=] { done(cached); });
	});
}

void Download::ready(const HQManifest &manifest, bool prompt) {
	_asset = PlatformAsset(manifest);
	_tag = manifest.tag;
	_build = manifest.build;
	_file.setFileName(CacheDirectory() + u"/"_q + _asset.name);
	closeProgress();
	Current = Progress{ Phase::Ready };
	if (prompt && !App().passcodeLocked()) {
		askRestart();
	}
}

void Download::download() {
	if (Active != this || Current.current().stage != Phase::Available) {
		return;
	}
	_manual = true;
	Current = Progress{ Phase::Downloading, 0, _asset.size };
	showProgress();
	const auto dir = CacheDirectory();
	_file.setFileName(dir + u"/"_q + _asset.name);
	if (!HQCacheDetails::Directory(dir, true)
		|| QFileInfo(_file.fileName()).isSymLink()
		|| !_file.open(QIODevice::WriteOnly)) {
		_error = Ayu::UpdateSaveErrorText();
		return fail();
	}
	_attempt = 0;
	requestFile();
}

void Download::requestFile() {
	const auto url = QUrl(ReleaseUrl()
		+ u"download/"_q + _tag + u"/"_q + _asset.name);
	if (!ValidHQRedirect(url, 0, _asset.name)) {
		return fail();
	}
	++_attempt;
	_from = _file.pos();
	request(url, 1);
}

// A VPN may swallow one connection, a fresh one usually works.
bool Download::retry() {
	if (!_tag.isEmpty() && _file.pos() > _best) {
		_best = _file.pos();
		_attempt = 0;
	}
	if (!_error.isEmpty() || _attempt >= kAttempts) {
		return false;
	}
	QTimer::singleShot(kRetryDelay, this, [=, this] {
		if (Active != this) {
			return;
		}
		_network.clearConnectionCache();
		if (_tag.isEmpty()) {
			requestManifest();
		} else {
			requestFile();
		}
	});
	return true;
}

// The server may continue the file or send it from the beginning.
bool Download::acceptPart(QNetworkReply *reply) {
	const auto status = reply->attribute(
		QNetworkRequest::HttpStatusCodeAttribute).toInt();
	if (!_from || _tag.isEmpty()) {
		return (status == 200);
	} else if (status == 206) {
		return reply->rawHeader("Content-Range")
			== "bytes " + QByteArray::number(_from)
				+ '-' + QByteArray::number(_asset.size - 1)
				+ '/' + QByteArray::number(_asset.size);
	} else if (status != 200 || !_file.seek(0)) {
		return false;
	}
	_hash.reset();
	_from = 0;
	return true;
}

void Download::requestManifest() {
	const auto url = QUrl(ReleaseUrl()
		+ u"latest/download/hqgram-desktop.json"_q);
	if (!ValidHQSource(url)) {
		return fail();
	}
	++_attempt;
	_envelope.clear();
	request(url, 0);
}

void Download::request(const QUrl &url, int redirects) {
	auto req = QNetworkRequest(url);
	req.setAttribute(
		QNetworkRequest::RedirectPolicyAttribute,
		QNetworkRequest::ManualRedirectPolicy);
	req.setTransferTimeout(_tag.isEmpty() ? kCheckTimeout : kDownloadTimeout);
	if (!_tag.isEmpty() && _from) {
		req.setRawHeader("Range", "bytes=" + QByteArray::number(_from) + '-');
		req.setRawHeader("Accept-Encoding", "identity");
	}
	auto reply = _network.get(req);
	_reply = reply;
	reply->setReadBufferSize(512 * 1024);
	connect(reply, &QNetworkReply::readyRead, this, [=, this] {
		consume(reply);
	});
	connect(reply, &QNetworkReply::finished, this, [=, this] {
		finish(reply, redirects);
		reply->deleteLater();
	});
}

void Download::consume(QNetworkReply *reply) {
	const auto data = reply->readAll();
	if (!acceptPart(reply)) {
		return;
	}
	if (_tag.isEmpty()) {
		if (_envelope.size() + data.size() > kEnvelopeLimit) {
			reply->abort();
			return;
		}
		_envelope += data;
	} else if (_file.pos() + data.size() > _asset.size
		|| _file.write(data) != data.size()) {
		_error = Ayu::UpdateSaveErrorText();
		reply->abort();
	} else {
		_hash.addData(data);
		const auto now = crl::now();
		if (now - _progressShown >= kProgressRefresh
			|| _file.pos() == _asset.size) {
			_progressShown = now;
			Current = Progress{
				Phase::Downloading,
				_file.pos(),
				_asset.size,
			};
		}
	}
}

void Download::finish(QNetworkReply *reply, int redirects) {
	if (reply->error() != QNetworkReply::NoError) {
		if (!retry()) {
			fail();
		}
		return;
	}
	const auto status = reply->attribute(
		QNetworkRequest::HttpStatusCodeAttribute).toInt();
	if (status == 302 || status == 301 || status == 307 || status == 308) {
		const auto target = reply->attribute(
			QNetworkRequest::RedirectionTargetAttribute).toUrl();
		if (!ValidHQRedirect(target, redirects, reply->url().fileName())) {
			return fail();
		}
		if (!redirects) {
			_redirectTag = target.path().section('/', -2, -2);
		}
		request(target, redirects + 1);
		return;
	}
	if (!acceptPart(reply) || redirects != 2) {
		return fail();
	}
	if (_tag.isEmpty()) {
		offer();
	} else {
		launch();
	}
}

void Download::fail() {
	closeProgress();
	if (_tag.isEmpty()) {
		// The check did not happen, try again in an hour and not in a day.
		App().settings().writePref<quint64>(
			kLast,
			quint64(QDateTime::currentSecsSinceEpoch() - kDay + kHour));
	}
	if (_cached && _tag.isEmpty()) {
		return ready(*_cached, _manual);
	}
	if (_file.isOpen()) {
		_file.cancelWriting();
		_file.commit();
	}
	if (_error.isEmpty()) {
		_error = Ayu::UpdateNetworkErrorText();
	}
	Current = Progress{ Phase::Failed };
	if (_manual && !App().passcodeLocked()) {
		showError();
	}
}

void Download::showError() {
	Ui::show(Ui::MakeConfirmBox({
		.text = _error,
		.confirmed = crl::guard(this, [=, this](Fn<void()> close) {
			close();
			check(true);
		}),
		.confirmText = Ayu::UpdateRetryText(),
	}));
}

void Download::offer() {
	// A signed rollback can be older than this installation. It still revokes a cached offer.
	const auto manifest = VerifyHQManifest(_envelope, 0);
	if (!manifest || manifest->tag != _redirectTag) {
		_error = Ayu::UpdateVerifyErrorText();
		return fail();
	}
	const auto asset = PlatformAsset(*manifest);
	if (_cached) {
		const auto cached = PlatformAsset(*_cached);
		if (_cached->build == manifest->build
				&& cached.name == asset.name
				&& cached.sha256 == asset.sha256
				&& cached.size == asset.size) {
			return ready(*manifest, _manual);
		}
		_cached.reset();
		if (const auto dir = HQCacheDetails::Directory(CacheDirectory(), false)) {
			QFile::remove(HQCacheDetails::EnvelopePath(*dir));
			QFile::remove(QDir(*dir).filePath(cached.name));
		}
	}
	closeProgress();
	if (manifest->build <= Ayu::kHQBuild || asset.name.isEmpty()) {
		if (_manual) {
			Ui::show(Ui::MakeInformBox(Ayu::UpdateCurrentText()));
		}
		return release();
	}
	_tag = manifest->tag;
	_asset = asset;
	_build = manifest->build;
	Current = Progress{ Phase::Available };
	if ((_manual || HQUpdatesEnabled()) && !App().passcodeLocked()) {
		showOffer();
	}
}

bool Download::canInstall() {
#ifdef HQGRAM_PORTABLE_LINUX
	const auto path = HQLinuxUpdate::ExecutablePath();
	const auto another = HQLinuxUpdate::AnotherInstance(path);
	const auto writable = !another && (HQLinuxUpdate::IsPackage()
		? _asset.name.endsWith(u".deb"_q)
		: HQLinuxUpdate::CanInstall(path));
#elif defined Q_OS_MACOS
	const auto another = HQAnotherInstance();
	const auto writable = !another && HQCanInstall();
#else
	const auto another = false;
	const auto writable = HQCanInstall();
#endif // HQGRAM_PORTABLE_LINUX
	if (another) {
		if (_manual) {
			Ui::show(Ui::MakeInformBox(Ayu::UpdateSecondInstanceText()));
		}
		return false;
	} else if (writable) {
		return true;
	}
	offerPage(Ayu::UpdateReadOnlyText());
	return false;
}

void Download::offerPage(const QString &text) {
	const auto tag = _tag;
	Ui::show(Ui::MakeConfirmBox({
		.text = text,
		.confirmed = [=](Fn<void()> close) {
			close();
			QDesktopServices::openUrl(QUrl(ReleaseUrl() + u"tag/"_q + tag));
		},
	}));
}

void Download::showOffer() {
	if (!canInstall()) {
		return;
	}
	const auto tag = _tag;
	auto text = TextWithEntities{
		Ayu::UpdateOfferText(_build, Ui::FormatSizeText(_asset.size))
	};
	text.append(u"\n\n"_q).append(Ui::Text::Link(
		Ayu::UpdateChangesText(),
		ReleaseUrl() + u"tag/"_q + tag));
	Ui::show(Ui::MakeConfirmBox({
		.text = std::move(text),
		.confirmed = crl::guard(this, [=, this](Fn<void()> close) {
			close();
			download();
		}),
	}), Ui::LayerOption::KeepOther);
}

void Download::launch() {
	if (!VerifyHQFile(_asset, _file.pos(), _hash.result())) {
		_error = Ayu::UpdateVerifyErrorText();
		return fail();
	}
	if (!_file.commit() || !WriteHQCache(CacheDirectory(), _envelope)) {
		_error = Ayu::UpdateSaveErrorText();
		return fail();
	}
	verify(false);
}

void Download::verify(bool installing) {
	Current = Progress{ Phase::Verifying };
	const auto dir = CacheDirectory();
	const auto asset = _asset;
	const auto done = crl::guard(this, [=, this](bool valid) {
		if (Active != this) {
			return;
		}
		if (!valid) {
			_error = Ayu::UpdateVerifyErrorText();
			return fail();
		}
		if (installing) {
			prepare();
		} else {
			closeProgress();
			Current = Progress{ Phase::Ready };
			if (!App().passcodeLocked()) {
				askRestart();
			}
		}
	});
	crl::async([=] {
		const auto valid = CheckHQCacheFile(dir, asset);
		crl::on_main([=] { done(valid); });
	});
}

void Download::askRestart() {
#ifdef HQGRAM_PORTABLE_LINUX
	if (!canInstall()) {
		return;
	}
	const auto package = _asset.name.endsWith(u".deb"_q);
#else
	constexpr auto package = false;
#endif // HQGRAM_PORTABLE_LINUX
	Ui::show(Ui::MakeConfirmBox({
		.text = package ? Ayu::UpdatePasswordText() : Ayu::UpdateRestartText(),
		.confirmed = crl::guard(this, [=, this](Fn<void()> close) {
			close();
			if (Active == this && Current.current().stage == Phase::Ready) {
				verify(true);
			}
		}),
		.confirmText = package
			? Ayu::UpdateInstallButtonText()
			: Ayu::UpdateRestartButtonText(),
		.cancelText = Ayu::UpdateLaterText(),
	}), Ui::LayerOption::KeepOther);
}

void Download::prepare() {
	if (Busy()) {
		closeProgress();
		Ui::show(Ui::MakeInformBox(Ayu::UpdateActiveText()));
		Current = Progress{ Phase::Ready };
		return;
	}
#ifdef HQGRAM_PORTABLE_LINUX
	if (_asset.name.endsWith(u".deb"_q)) {
		Current = Progress{ Phase::InstallingPackage };
		showProgress();
		const auto dir = CacheDirectory();
		const auto done = crl::guard(this, [=, this](HQLinuxUpdate::PackageResult result) {
			packageFinished(result);
		});
		// The password may take minutes, the shared threads must stay free.
		std::thread([=] {
			const auto result = HQLinuxUpdate::InstallPackage(dir);
			crl::on_main([=] { done(result); });
		}).detach();
		return;
	}
#endif // HQGRAM_PORTABLE_LINUX
	Current = Progress{ Phase::Preparing };
	showProgress();
#ifdef Q_OS_MAC
	HQPrepareMac(_file.fileName(), _build, crl::guard(this, [=, this](bool ready) {
		install(ready);
	}));
#elif defined HQGRAM_PORTABLE_LINUX
	const auto archive = _file.fileName();
	const auto workdir = cWorkingDir();
	const auto flags = Launcher::Instance().arguments();
	const auto manifest = HQCacheDetails::EnvelopePath(CacheDirectory());
	const auto done = crl::guard(this, [=, this](
			HQLinuxUpdate::Prepared prepared,
			bool ready) {
		_prepared = std::move(prepared);
		install(ready);
	});
	crl::async([=] {
		auto file = QFile(manifest);
		auto prepared = HQLinuxUpdate::Prepared();
		if (HQCacheDetails::PlainFile(manifest)
			&& file.open(QIODevice::ReadOnly)) {
			prepared = HQLinuxUpdate::Prepare(
				archive,
				HQLinuxUpdate::ExecutablePath(),
				file.read(kEnvelopeLimit + 1),
				Ayu::kHQBuild);
		}
		const auto ready = !prepared.root.isEmpty()
			&& HQLinuxUpdate::Launch(prepared, workdir, flags);
		crl::on_main([=] { done(prepared, ready); });
	});
#else
	HQPrepareWindows(_file.fileName(), crl::guard(this, [=, this](bool ready) {
		install(ready);
	}));
#endif // Q_OS_MAC
}

#ifdef HQGRAM_PORTABLE_LINUX
void Download::packageFinished(HQLinuxUpdate::PackageResult result) {
	using HQLinuxUpdate::PackageResult;
	closeProgress();
	switch (result) {
	case PackageResult::Installed:
	case PackageResult::AlreadyInstalled:
		WritePendingBuild(_build);
		Current = Progress{ Phase::Installed };
		if (!Busy()) {
			restartPackage();
		} else if (!App().passcodeLocked()) {
			show();
		}
		return;
	case PackageResult::Cancelled:
		Current = Progress{ Phase::Ready };
		return;
	case PackageResult::NoAgent:
		Current = Progress{ Phase::Ready };
		if (!App().passcodeLocked()) {
			offerPage(Ayu::UpdateNoAgentText());
		}
		return;
	default:
		_error = (result == PackageResult::Busy)
			? Ayu::UpdatePackageBusyText()
			: Ayu::UpdateNotInstalledText();
		fail();
		return;
	}
}

void Download::restartPackage() {
	if (Busy()) {
		return show();
	}
	HQLinuxUpdate::SchedulePackageRestart(
		cWorkingDir(),
		Launcher::Instance().arguments());
	Quit();
}
#endif // HQGRAM_PORTABLE_LINUX

void Download::install(bool ready) {
	const auto busy = Busy();
#ifdef Q_OS_MAC
	if (ready && !busy && HQCanInstall() && HQLaunchInstaller(_file.fileName())) {
#elif defined HQGRAM_PORTABLE_LINUX
	if (ready && !busy && HQLinuxUpdate::Commit(_prepared)) {
#else
	if (ready && !busy) {
#endif // Q_OS_MAC
		LOG(("HQGram update: installing build %1.").arg(_build));
		WritePendingBuild(_build);
		Quit();
		return;
	}
	closeProgress();
#ifdef Q_OS_MAC
	HQCancelPrepared();
#elif defined HQGRAM_PORTABLE_LINUX
	HQLinuxUpdate::Cancel(_prepared);
#else
	HQCancelWindows();
#endif // Q_OS_MAC
	if (busy) {
		Ui::show(Ui::MakeInformBox(Ayu::UpdateActiveText()));
		Current = Progress{ Phase::Ready };
	} else {
		_error = Ayu::UpdateNotInstalledText();
		fail();
	}
}

void CheckDaily() {
	const auto now = QDateTime::currentSecsSinceEpoch();
	const auto last = App().settings().readPref<quint64>(kLast);
	if ((!Active || Current.current().stage == Phase::Ready
			|| Current.current().stage == Phase::Available
			|| Current.current().stage == Phase::Failed)
		&& HQUpdatesEnabled() && !App().passcodeLocked()
		&& (now < qint64(last) || now - qint64(last) >= kDay)) {
		App().settings().writePref<quint64>(kLast, quint64(now));
		if (Active) {
			Active->check(false);
		} else {
			(new Download(false))->start();
		}
	}
}

// Tells whether the restart really brought the new version.
void ShowUpdateResult() {
	const auto pending = ReadPendingBuild();
	if (!pending) {
		return;
	} else if (App().passcodeLocked()) {
		QTimer::singleShot(5000, &App(), ShowUpdateResult);
		return;
	}
	LOG(("HQGram update: expected build %1, running build %2."
		).arg(pending
		).arg(Ayu::kHQBuild));
	QFile::remove(PendingPath());
	if (uint64(Ayu::kHQBuild) >= pending) {
		Ui::Toast::Show({
			.text = { Ayu::UpdateDoneText(Ayu::kHQBuild) },
			.duration = kResultDuration,
		});
		return;
	}
	Ui::show(Ui::MakeConfirmBox({
		.text = Ayu::UpdateNotInstalledText(),
		.confirmed = [](Fn<void()> close) {
			close();
			CheckHQUpdate();
		},
		.confirmText = Ayu::UpdateRetryText(),
	}));
}

} // namespace

bool HQUpdatesEnabled() {
	return App().settings().readPref<bool>(kEnabled, true);
}

void SetHQUpdatesEnabled(bool enabled) {
	App().settings().writePref<bool>(kEnabled, enabled);
	if (enabled) {
		CheckDaily();
	}
}

rpl::producer<QString> HQUpdateButtonText() {
	return Current.value() | rpl::map([](const Progress &progress) {
		return StatusText(progress, true);
	}) | rpl::distinct_until_changed();
}

rpl::producer<QString> HQUpdateSettingsText() {
	return Current.value() | rpl::map([](const Progress &progress) {
		return StatusText(progress, false);
	}) | rpl::distinct_until_changed();
}

void CheckHQUpdate() {
	if (Active) {
		Active->check(true);
	} else {
		(new Download(true))->start();
	}
}

void ShowHQUpdate() {
	if (Active) {
		Active->show();
	} else {
		(new Download(true))->start();
	}
}

void StartHQUpdates() {
#ifdef Q_OS_MAC
	QTimer::singleShot(3000, &App(), HQConfirmInstall);
#elif defined HQGRAM_PORTABLE_LINUX
	QTimer::singleShot(3000, &App(), HQLinuxUpdate::ConfirmStarted);
#endif // Q_OS_MAC
	(new Download(false))->start(true);
	QTimer::singleShot(15000, &App(), [] {
		const auto dir = CacheDirectory();
		crl::async([=] {
			HQCacheDetails::RetryCleanup(dir, Ayu::kHQBuild);
		});
	});
	QTimer::singleShot(2000, &App(), ShowUpdateResult);
	const auto timer = new QTimer(&App());
	QObject::connect(timer, &QTimer::timeout, &App(), CheckDaily);
	timer->start(15 * 60 * 1000);
	QTimer::singleShot(30000, &App(), CheckDaily);
}

} // namespace Core
#endif // Q_OS_WIN || Q_OS_MACOS || HQGRAM_PORTABLE_LINUX
