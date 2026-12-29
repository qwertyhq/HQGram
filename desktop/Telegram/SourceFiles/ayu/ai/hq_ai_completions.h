#pragma once

#include <QtCore/QByteArray>
#include <QtCore/QJsonArray>
#include <QtCore/QJsonObject>
#include <QtCore/QMap>
#include <QtCore/QString>

namespace HqAi {

struct CompletionsOptions {
	bool openRouter = false;
	bool gemini = false;
	bool anthropic = false;
	bool relaxedTools = false;
	bool allowDataCollection = false;
	bool supportsImages = true;
	bool supportsFiles = false;
	bool supportsReasoningEffort = false;
	bool returnReasoning = false;
	QString reasoningField = QString::fromLatin1("reasoning_content");
};

struct CompletionsRequest {
	QJsonObject body;
	QString error;
};

[[nodiscard]] CompletionsRequest ToCompletions(
	const QJsonObject &request,
	const CompletionsOptions &options = {});

class CompletionsStream final {
public:
	explicit CompletionsStream(CompletionsOptions options = {});
	[[nodiscard]] QByteArray feed(const QByteArray &chunk);
	[[nodiscard]] QByteArray finish();
	[[nodiscard]] bool completed() const;
	[[nodiscard]] QString error() const;

private:
	struct Call {
		QString id;
		QString name;
		QString arguments;
		QJsonObject extra;
	};

	void line();
	void event();
	void delta(const QJsonObject &object);
	void end();
	void emitEvent(QJsonObject event);
	void fail(const char *code);

	CompletionsOptions _options;
	QByteArray _line;
	QByteArray _data;
	QByteArray _event;
	QByteArray _output;
	QMap<int, Call> _calls;
	int _lastCall = -1;
	QString _reasoning;
	QString _finishReason;
	QString _error;
	qsizetype _received = 0;
	qsizetype _size = 0;
	bool _firstLine = true;
	bool _skipLf = false;
	bool _ended = false;
	bool _completed = false;

};

} // namespace HqAi
