#pragma once

#include "rpl/producer.h"

#include <QtCore/QByteArray>
#include <QtCore/QJsonArray>
#include <QtCore/QString>

#include <functional>
#include <vector>

class QObject;

namespace HqAi {

struct Model {
	QString slug;
	QString name;
	std::vector<QString> reasoningEfforts;
	QString defaultReasoningEffort;
	bool guessedEfforts = false; // The server did not name any levels.
	bool images = false;
	bool files = false;
	int context = 0;
};

struct Failure {
	int status = 0;
	int retryAfter = 0;
	QString code;
	QString param;
	QString requestId;
	QString accessError;
	QByteArray body;

	[[nodiscard]] bool limit() const;
	// Signing in again will not help, another service will.
	[[nodiscard]] bool refused() const;
	[[nodiscard]] bool tooLong() const {
		return status == 413 || code == "context_length_exceeded";
	}
};

[[nodiscard]] int RequestLimit(int overhead, bool sort = false);
void RememberLimit(int characters);
[[nodiscard]] QString ErrorText(const Failure &failure);
[[nodiscard]] QString ErrorCode(const Failure &failure);
void SelectModel(QObject *context, QString slug);
QObject *Models(QObject *context,
	std::function<void(std::vector<Model>, Failure)> done);
QObject *Generate(
	QObject *context,
	QJsonArray input,
	QString instructions,
	std::function<void(QString)> snapshot,
	std::function<void(Failure)> error,
	std::function<void()> done,
	std::function<bool()> allowed = {});
QObject *GenerateDigest(
	QObject *context,
	QJsonArray input,
	QString instructions,
	std::function<void(QString)> snapshot,
	std::function<void(Failure)> error,
	std::function<void()> done,
	std::function<bool()> allowed);
QObject *GenerateSort(
	QObject *context,
	QJsonArray input,
	QString instructions,
	std::function<void(QString)> snapshot,
	std::function<void(Failure)> error,
	std::function<void()> done,
	std::function<bool()> allowed);
QObject *GenerateRound(
	QObject *context,
	QJsonArray input,
	QString instructions,
	std::function<void(QString)> snapshot,
	std::function<void(Failure)> error,
	std::function<void(QJsonArray)> done,
	std::function<void()> sent = {},
	std::function<void(QString)> reasoning = {},
	std::function<bool()> allowed = {});
[[nodiscard]] std::vector<QString> SupportedEfforts();
[[nodiscard]] QString DefaultEffort();
[[nodiscard]] bool EffortsGuessed();
[[nodiscard]] QString ModelTitle();
[[nodiscard]] rpl::producer<> EffortRejected();
QObject *CheckConnection(
	QObject *context,
	std::function<void(Failure)> done);
void CancelRequest(QObject *request);
void CancelRequests();

} // namespace HqAi
