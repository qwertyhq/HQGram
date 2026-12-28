#include "core/update_hq.h"

#include "api/api_stories.h"
#include "apiwrap.h"
#include "boxes/abstract_box.h"
#include "calls/calls_instance.h"
#include "core/update_hq_install.h"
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
#include <QtCore/QRegularExpression>
#include <QtCore/QSaveFile>
#include <QtCore/QTimer>
#include <QtGui/QDesktopServices>
#include <QtNetwork/QNetworkAccessManager>
#include <QtNetwork/QNetworkReply>

// AyuGram includes
#include "ayu/hq_build.h"
#include "ayu/hq_update_lang.h"

#include "styles/palette.h"
#include "styles/style_layers.h"


#if defined Q_OS_WIN || defined Q_OS_MAC
namespace Core {
namespace {

constexpr auto kEnabled = std::string_view("hq.updates.enabled");
constexpr auto kLast = std::string_view("hq.updates.last");
constexpr auto kDay = 86400;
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

void ClearInstallers() {
	const auto dir = QDir(CacheDirectory());
	const auto pattern = QRegularExpression(
		u"^HQGram-[0-9]+[.][0-9]+[.][0-9]+-[0-9]+-(macos-arm64[.]dmg|windows-x64-setup[.]exe)$"_q);
	for (const auto &name : dir.entryList(QDir::Files | QDir::NoSymLinks)) {
		const auto path = dir.filePath(name);
		if (pattern.match(name).hasMatch() && !QFile::remove(path)) {
			const auto modified = QFileInfo(path).lastModified();
			QTimer::singleShot(15000, &App(), [=] {
				if (QFileInfo(path).lastModified() == modified) {
					QFile::remove(path);
				}
			});
		}
	}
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

enum class Stage {
	Checking,
	Downloading,
	Preparing,
};

struct Progress {
	Stage stage = Stage::Checking;
	int64 ready = 0;
	int64 total = 0;

	friend inline bool operator==(const Progress&, const Progress&) = default;
};

QString ProgressText(const Progress &progress) {
	switch (progress.stage) {
	case Stage::Checking: return Ayu::UpdateCheckingText();
	case Stage::Downloading: return Ayu::UpdateDownloadingText(
		progress.total ? int(progress.ready * 100 / progress.total) : 0,
		Ui::FormatSizeText(progress.ready),
		Ui::FormatSizeText(progress.total));
	case Stage::Preparing: return Ayu::UpdatePreparingText();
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
		if (value.stage == Stage::Downloading) {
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
	if (_progress.stage == Stage::Downloading) {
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
	) | rpl::on_next([=](Stage stage) {
		box->clearButtons();
		if (stage == Stage::Preparing) {
			return;
		}
		if (stage == Stage::Downloading) {
			box->addButton(rpl::single(Ayu::UpdateHideText()), [=] {
				box->closeBox();
			});
		}
		box->addButton(rpl::single(Ayu::UpdateCancelText()), cancel);
	}, box->lifetime());
}

class Download final : public QObject {
public:
	Download(bool manual, QString tag = {}, HQAsset asset = {}, int build = 0);
	void start();
	void show();

private:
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
	HQAsset _asset;
	int _build = 0;
	QByteArray _envelope;
	QSaveFile _file;
	QCryptographicHash _hash{ QCryptographicHash::Sha256 };
	QPointer<QNetworkReply> _reply;
	rpl::variable<Progress> _progress;
	crl::time _progressShown = 0;
	base::weak_qptr<Ui::GenericBox> _box;
	bool _downloaded = false;
};

QPointer<Download> Active;

Download::Download(bool manual, QString tag, HQAsset asset, int build)
: QObject(&App())
, _manual(manual)
, _tag(std::move(tag))
, _asset(std::move(asset))
, _build(build) {
	Active = this;
}

// Opens the current step again, for example after "Hide".
void Download::show() {
	if (_downloaded && _progress.current().stage != Stage::Preparing) {
		askRestart();
	} else {
		showProgress();
	}
}

void Download::showProgress() {
	if (_box) {
		return;
	}
	auto box = Box(
		ProgressBox,
		_progress.value(),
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
	Active = nullptr;
	deleteLater();
}

void Download::start() {
	if (!_tag.isEmpty()) {
		_progress = Progress{ Stage::Downloading, 0, _asset.size };
	}
	if (_manual) {
		showProgress();
	}
	if (_tag.isEmpty()) {
		const auto url = QUrl(ReleaseUrl()
			+ u"latest/download/hqgram-desktop.json"_q);
		if (!ValidHQSource(url)) {
			return fail();
		}
		request(url, 0);
	} else {
		const auto url = QUrl(ReleaseUrl()
			+ u"download/"_q + _tag + u"/"_q + _asset.name);
		const auto dir = CacheDirectory();
		if (!ValidHQRedirect(url, 0, _asset.name)
			|| !QDir().mkpath(dir)) {
			return fail();
		}
		_file.setFileName(dir + u"/"_q + _asset.name);
		if (!_file.open(QIODevice::WriteOnly)) {
			return fail();
		}
		request(url, 1);
	}
}

void Download::request(const QUrl &url, int redirects) {
	auto req = QNetworkRequest(url);
	req.setAttribute(
		QNetworkRequest::RedirectPolicyAttribute,
		QNetworkRequest::ManualRedirectPolicy);
	req.setTransferTimeout(60000);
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
	if (reply->attribute(QNetworkRequest::HttpStatusCodeAttribute).toInt()
			!= 200) {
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
		reply->abort();
	} else {
		_hash.addData(data);
		const auto now = crl::now();
		if (now - _progressShown >= kProgressRefresh
			|| _file.pos() == _asset.size) {
			_progressShown = now;
			_progress = Progress{
				Stage::Downloading,
				_file.pos(),
				_asset.size,
			};
		}
	}
}

void Download::finish(QNetworkReply *reply, int redirects) {
	if (reply->error() != QNetworkReply::NoError) {
		return fail();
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
	if (status != 200 || redirects != 2) {
		return fail();
	}
	if (_tag.isEmpty()) {
		offer();
		deleteLater();
	} else {
		launch();
	}
}

void Download::fail() {
	closeProgress();
	if (_manual) {
		Ui::show(Ui::MakeInformBox(Ayu::UpdateErrorText()));
	}
	deleteLater();
}

void Download::offer() {
	const auto manifest = VerifyHQManifest(_envelope, Ayu::kHQBuild);
	if (!manifest || manifest->tag != _redirectTag) {
		return fail();
	}
	closeProgress();
	if (!_manual && (!HQUpdatesEnabled() || App().passcodeLocked())) {
		return;
	}
	if (manifest->build == Ayu::kHQBuild) {
		if (_manual) {
			Ui::show(Ui::MakeInformBox(Ayu::UpdateCurrentText()));
		}
		return;
	}
	const auto tag = manifest->tag;
#ifdef Q_OS_MAC
	const auto asset = manifest->macos;
	if (HQAnotherInstance()) {
		if (_manual) {
			Ui::show(Ui::MakeInformBox(Ayu::UpdateSecondInstanceText()));
		}
		return;
	}
#else
	const auto asset = manifest->windows;
#endif
	if (!HQCanInstall()) {
		Ui::show(Ui::MakeConfirmBox({
			.text = Ayu::UpdateReadOnlyText(),
			.confirmed = [=](Fn<void()> close) {
				close();
				QDesktopServices::openUrl(QUrl(ReleaseUrl() + u"tag/"_q + tag));
			},
		}));
		return;
	}
	if (asset.name.isEmpty()) {
		return fail();
	}
	const auto build = manifest->build;
	auto text = TextWithEntities{
		Ayu::UpdateOfferText(build, Ui::FormatSizeText(asset.size))
	};
	text.append(u"\n\n"_q).append(Ui::Text::Link(
		Ayu::UpdateChangesText(),
		ReleaseUrl() + u"tag/"_q + tag));
	Ui::show(Ui::MakeConfirmBox({
		.text = std::move(text),
		.confirmed = [=](Fn<void()> close) {
			close();
			if (!Active) {
				(new Download(true, tag, asset, build))->start();
			}
		},
	}), Ui::LayerOption::KeepOther);
}

void Download::launch() {
	if (!VerifyHQFile(_asset, _file.pos(), _hash.result())
		|| !_file.commit()) {
		return fail();
	}
	_downloaded = true;
	closeProgress();
	askRestart();
}

void Download::askRestart() {
	Ui::show(Ui::MakeConfirmBox({
		.text = Ayu::UpdateRestartText(),
		.confirmed = crl::guard(this, [=, this](Fn<void()> close) {
			close();
			prepare();
		}),
		.cancelled = crl::guard(this, [=, this](Fn<void()> close) {
			close();
			deleteLater();
		}),
		.confirmText = Ayu::UpdateRestartButtonText(),
	}), Ui::LayerOption::KeepOther);
}

void Download::prepare() {
	if (Busy()) {
		Ui::show(Ui::MakeInformBox(Ayu::UpdateActiveText()));
		deleteLater();
		return;
	}
	_progress = Progress{ Stage::Preparing };
	showProgress();
#ifdef Q_OS_MAC
	HQPrepareMac(_file.fileName(), _build, crl::guard(this, [=, this](bool ready) {
		install(ready);
	}));
#else
	HQPrepareWindows(_file.fileName(), crl::guard(this, [=, this](bool ready) {
		install(ready);
	}));
#endif // Q_OS_MAC
}

void Download::install(bool ready) {
	const auto busy = Busy();
#ifdef Q_OS_MAC
	if (ready && !busy && HQCanInstall() && HQLaunchInstaller(_file.fileName())) {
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
#else
	HQCancelWindows();
#endif // Q_OS_MAC
	if (busy) {
		Ui::show(Ui::MakeInformBox(Ayu::UpdateActiveText()));
		deleteLater();
	} else {
		fail();
	}
}

void CheckDaily() {
	const auto now = QDateTime::currentSecsSinceEpoch();
	const auto last = App().settings().readPref<quint64>(kLast);
	if (!Active && HQUpdatesEnabled() && !App().passcodeLocked()
		&& (now < qint64(last) || now - qint64(last) >= kDay)) {
		App().settings().writePref<quint64>(kLast, quint64(now));
		(new Download(false))->start();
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

void CheckHQUpdate() {
	if (Active) {
		Active->show();
	} else {
		(new Download(true))->start();
	}
}

void StartHQUpdates() {
#ifdef Q_OS_MAC
	QTimer::singleShot(3000, &App(), HQConfirmInstall);
#endif // Q_OS_MAC
	ClearInstallers();
	QTimer::singleShot(2000, &App(), ShowUpdateResult);
	const auto timer = new QTimer(&App());
	QObject::connect(timer, &QTimer::timeout, &App(), CheckDaily);
	timer->start(15 * 60 * 1000);
	QTimer::singleShot(30000, &App(), CheckDaily);
}

} // namespace Core
#endif // Q_OS_WIN || Q_OS_MAC
