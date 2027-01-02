#pragma once

#include <QtCore/QList>
#include <QtCore/QString>

namespace HqReport {

class Cleaner {
public:
	[[nodiscard]] static QString Clean(QString text);

};

struct Run {
	qint64 started = 0;
	qint64 pid = 0;
};

struct Record {
	qint64 time = 0;
	QString details;
	bool hang = false;
};

struct Info {
	QString version;
	int build = 0;
	QString baseVersion;
	QString system;
	QString model;
	QString architecture;
	QString memory;
	QString disk;
	QString language;
	int scale = 0;
	qint64 uptime = 0;
	bool ghost = false;
	bool archive = false;
	bool assistant = false;
	bool proxy = false;
	bool powerSaving = false;
};

[[nodiscard]] Run BeginRun(const QString &directory, Run current);
void EndRun(const QString &directory);
[[nodiscard]] Record ParseIps(const QByteArray &bytes, Run previous);
[[nodiscard]] Record FindIps(const QString &directory, Run previous);
[[nodiscard]] QList<Record> Load(const QString &directory, qint64 now);
void Save(const QString &directory, QList<Record> &records, qint64 now);
[[nodiscard]] bool RemoveHistory(const QString &directory);
[[nodiscard]] QString Compose(const Info &info, const QList<Record> &records);

} // namespace HqReport
