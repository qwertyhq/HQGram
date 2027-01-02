#include "ayu/report/hq_report_data.h"

#include <QtCore/QDateTime>
#include <QtCore/QDir>
#include <QtCore/QFile>
#include <QtCore/QJsonArray>
#include <QtCore/QJsonDocument>
#include <QtCore/QJsonObject>
#include <QtCore/QRegularExpression>
#include <QtCore/QSaveFile>

namespace HqReport {
namespace {

using namespace Qt::StringLiterals;

constexpr auto kMonth = 30LL * 24 * 60 * 60 * 1000;
constexpr auto kReportLimit = 64 * 1024;
constexpr auto kRecordLimit = 10 * 1024;
constexpr auto kHistoryLimit = 112 * 1024;
constexpr auto kIpsLimit = 8 * 1024 * 1024;

QString Limited(const QString &text, int bytes) {
	const auto data = text.toUtf8();
	if (data.size() <= bytes) {
		return text;
	}
	auto end = bytes - 4;
	while (end > 0 && (data[end] & 0xC0) == 0x80) {
		--end;
	}
	return QString::fromUtf8(data.constData(), end) + u"\n..."_s;
}

QByteArray Read(const QString &path, int limit) {
	auto file = QFile(path);
	return file.open(QIODevice::ReadOnly) && file.size() <= limit
		? file.read(limit)
		: QByteArray();
}

void Write(const QString &path, const QByteArray &data) {
	auto file = QSaveFile(path);
	if (file.open(QIODevice::WriteOnly) && file.write(data) == data.size()) {
		file.commit();
	}
}

QString History(const QString &directory) {
	return directory + u"/events.json"_s;
}

void Prune(QList<Record> &records, qint64 now) {
	auto crashes = 0;
	auto hangs = 0;
	records.removeIf([&](const Record &record) {
		return record.time < now - kMonth
			|| record.time > now
			|| record.details.isEmpty()
			|| (record.hang ? (++hangs > 10) : (++crashes > 5));
	});
}

qint64 CaptureTime(QString text) {
	if (text.size() > 10 && text[10] == ' ') {
		text[10] = 'T';
		text.remove(' ');
	}
	return QDateTime::fromString(text, Qt::ISODateWithMs).toMSecsSinceEpoch();
}

QString Frame(const QJsonObject &frame, const QJsonArray &images) {
	const auto index = frame["imageIndex"].toInt(-1);
	const auto offset = frame["imageOffset"].toInteger(-1);
	if (index < 0 || index >= images.size() || offset < 0) {
		return {};
	}
	auto name = images[index].toObject()["name"].toString();
	if (name.endsWith(u".dylib"_s)) {
		name.chop(6);
	}
	static const auto module = QRegularExpression(u"^[A-Za-z0-9_+-]{1,64}$"_s);
	if (!module.match(name).hasMatch()) {
		name = u"image"_s;
	}
	const auto symbol = frame["symbol"].toString();
	auto result = Cleaner::Clean(name) + u" + 0x"_s + QString::number(offset, 16);
	if (!symbol.isEmpty()) {
		result += u" "_s + Cleaner::Clean(symbol.left(1024)).left(256);
	}
	return result;
}

} // namespace

QString Cleaner::Clean(QString text) {
	static const auto sensitive = QRegularExpression(
		uR"re("[^"]*(?:"|$)|'[^']*(?:'|$)|«[^»]*(?:»|$)|“[^”]*(?:”|$)|)re"_s
		+ uR"re((?:[a-zA-Z][\w+.-]*://|[a-zA-Z]:[\\/]|[~.]?[\\/])[^\r\n]*|)re"_s
		+ uR"re([^\s@]+@[^\s@]+|(?:[\p{L}\d_-]+\.)+[\p{L}\d-]+(?::\d+)?\S*|)re"_s
		+ uR"re(\[[0-9a-fA-F:]+\](?::\d+)?|(?<!\w)(?:[0-9a-fA-F]{0,4}:){2,}[0-9a-fA-F]+(?!\w)|)re"_s
		+ uR"re(\+?\d(?:[ ()-]*\d){4,}|[a-zA-Z0-9_-]{24,})re"_s);
	text.replace(sensitive, u"<…>"_s);
	return text.replace(QRegularExpression(u"[\\p{C}]"_s), u" "_s);
}

Run BeginRun(const QString &directory, Run current) {
	const auto path = directory + u"/running"_s;
	const auto data = Read(path, 64).split(' ');
	const auto previous = Run{ data.value(0).toLongLong(), data.value(1).toLongLong() };
	Write(path, QByteArray::number(current.started) + ' ' + QByteArray::number(current.pid));
	return (previous.started > 0 && previous.pid > 0
			&& previous.started <= current.started
			&& previous.started >= current.started - kMonth)
		? previous
		: Run();
}

void EndRun(const QString &directory) {
	QFile::remove(directory + u"/running"_s);
}

Record ParseIps(const QByteArray &bytes, Run previous) {
	const auto split = bytes.indexOf('\n');
	if (split < 0 || bytes.size() > kIpsLimit) {
		return {};
	}
	const auto header = QJsonDocument::fromJson(bytes.left(split)).object();
	const auto root = QJsonDocument::fromJson(bytes.mid(split + 1)).object();
	const auto time = CaptureTime(root["captureTime"].toString());
	if (root["procName"].toString() != u"HQGram"_s
		|| root["pid"].toInteger() != previous.pid
		|| header["bundleID"].toString() != u"com.hqgram.desktop"_s
		|| time <= previous.started) {
		return {};
	}
	const auto exception = root["exception"].toObject();
	const auto kind = exception["type"].toString();
	const auto signal = exception["signal"].toString();
	static const auto type = QRegularExpression(u"^EXC_[A-Z_]{1,30}$"_s);
	static const auto code = QRegularExpression(u"^SIG[A-Z]{1,10}$"_s);
	auto details = type.match(kind).hasMatch() ? kind : u"Crash"_s;
	if (code.match(signal).hasMatch()) {
		details += u" "_s + signal;
	}
	const auto threads = root["threads"].toArray();
	auto thread = root["faultingThread"].toInt(-1);
	if (thread < 0 || thread >= threads.size()) {
		for (auto i = 0; i < threads.size(); ++i) {
			if (threads[i].toObject()["triggered"].toBool()) {
				thread = i;
				break;
			}
		}
	}
	if (thread >= 0 && thread < threads.size()) {
		details += u", thread %1"_s.arg(thread);
		const auto images = root["usedImages"].toArray();
		const auto frames = threads[thread].toObject()["frames"].toArray();
		for (auto i = 0; i < frames.size() && i < 60; ++i) {
			const auto line = Frame(frames[i].toObject(), images);
			if (!line.isEmpty()) {
				details += u"\n  "_s + line;
			}
		}
	}
	return { time, Limited(details, kRecordLimit) };
}

Record FindIps(const QString &directory, Run previous) {
	const auto files = QDir(directory).entryInfoList(
		{ u"HQGram-*.ips"_s },
		QDir::Files | QDir::NoSymLinks,
		QDir::Time);
	for (const auto &file : files) {
		if (file.lastModified().toMSecsSinceEpoch() <= previous.started) {
			break;
		}
		const auto record = ParseIps(Read(file.filePath(), kIpsLimit), previous);
		if (record.time) {
			return record;
		}
	}
	return {};
}

QList<Record> Load(const QString &directory, qint64 now) {
	const auto data = Read(History(directory), kHistoryLimit);
	auto records = QList<Record>();
	for (const auto &item : QJsonDocument::fromJson(data).array()) {
		const auto object = item.toObject();
		records.push_back({
			object["time"].toInteger(),
			object["details"].toString(),
			object["hang"].toBool(),
		});
	}
	const auto count = records.size();
	Prune(records, now);
	if (count != records.size() || (!data.isEmpty() && records.isEmpty())) {
		Save(directory, records, now);
	}
	return records;
}

bool RemoveHistory(const QString &directory) {
	const auto path = History(directory);
	return QFile::remove(path) || (!QFile::exists(path) && QDir(directory).isReadable());
}

void Save(const QString &directory, QList<Record> &records, qint64 now) {
	Prune(records, now);
	if (records.isEmpty()) {
		QFile::remove(History(directory));
		return;
	}
	auto items = QJsonArray();
	for (auto &record : records) {
		record.details = Limited(record.details, record.hang ? 256 : kRecordLimit);
		items.append(QJsonObject{
			{ "time", record.time },
			{ "details", record.details },
			{ "hang", record.hang },
		});
	}
	auto data = QJsonDocument(items).toJson(QJsonDocument::Compact);
	while (data.size() > kHistoryLimit) {
		items.removeLast();
		records.removeLast();
		data = QJsonDocument(items).toJson(QJsonDocument::Compact);
	}
	Write(History(directory), data);
}

QString Compose(const Info &info, const QList<Record> &records) {
	const auto flag = [](bool value) { return value ? u"yes"_s : u"no"_s; };
	auto text = u"HQGram %1 (build %2)\nBase: %3\nSystem: %4\nModel: %5\n"
		"Architecture: %6\nMemory: %7\nDisk: %8\nLanguage: %9\n"_s.arg(
			info.version, QString::number(info.build), info.baseVersion,
			info.system, info.model, info.architecture, info.memory,
			info.disk, info.language);
	text += u"Scale: %1%\nUptime: %2 s\n"_s.arg(info.scale).arg(info.uptime);
	text += u"Ghost mode: %1\nArchive: %2\nAssistant: %3\nProxy: %4\n"
		"Power saving: %5"_s.arg(flag(info.ghost), flag(info.archive),
			flag(info.assistant), flag(info.proxy), flag(info.powerSaving));
	for (const auto hang : { false, true }) {
		text += hang ? u"\n\nHangs"_s : u"\n\nCrashes"_s;
		auto count = 0;
		for (const auto &record : records) {
			if (record.hang == hang && count < (hang ? 10 : 5)) {
				const auto date = QDateTime::fromMSecsSinceEpoch(
					record.time, QTimeZone::UTC);
				text += u"\n"_s + date.toString(Qt::ISODateWithMs)
					+ u"  "_s + record.details;
				++count;
			}
		}
		if (!count) {
			text += u"\nNone"_s;
		}
	}
	return Limited(text, kReportLimit);
}

} // namespace HqReport
