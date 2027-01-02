#include "ayu/ai/hq_ai_client.h"

#include "ayu/ai/hq_ai_account.h"
#include "ayu/ai/hq_ai_background.h"
#include "ayu/ai/hq_ai_file_input.h"
#include "ayu/ai/hq_ai_completions.h"
#include "ayu/ai/hq_ai_endpoints.h"
#include "ayu/ai/hq_ai_schema.h"
#include "ayu/ai/hq_ai_text.h"
#include "core/application.h"
#include "core/core_settings.h"
#include "rpl/event_stream.h"

#include <QtCore/QJsonDocument>
#include <QtCore/QJsonObject>
#include <QtCore/QPointer>
#include <QtCore/QRegularExpression>
#include <QtCore/QTimer>
#include <QtNetwork/QNetworkAccessManager>
#include <QtNetwork/QNetworkProxy>
#include <QtNetwork/QNetworkReply>
#include <QtNetwork/QNetworkRequest>

#include <set>
#include <map>

namespace HqAi {
namespace {

constexpr auto kAnswerLimit = 256 * 1024;

// The model list carries the instructions of every model,
// and a stream spends a few hundred bytes on each word.
constexpr auto kTrafficLimit = 8 * 1024 * 1024;
constexpr auto kConnectTimeout = 30000;

QUrl Endpoint(const char *path) {
	return QUrl(u"https://api.openai.com"_q
		+ QString::fromLatin1(path));
}

QNetworkProxy NetworkProxy() {
	const auto &settings = Core::App().settings().proxy();
	auto result = QNetworkProxy(QNetworkProxy::DefaultProxy);
	if (settings.isEnabled()) {
		const auto proxy = settings.selected();
		if (proxy.type == MTP::ProxyData::Type::Socks5
			|| proxy.type == MTP::ProxyData::Type::Http) {
			result = ToNetworkProxy(ToDirectIpProxy(proxy));
		}
	}
	return result;
}

Failure Error(const QJsonObject &object, QString fallback) {
	const auto nested = object.value(u"error"_q).toObject();
	const auto &data = nested.isEmpty() ? object : nested;
	auto result = Failure();
	result.code = data.value(u"code"_q).toString();
	result.param = data.value(u"param"_q).toString();
	if (result.code.isEmpty()) {
		result.code = std::move(fallback);
	}
	return result;
}

std::set<QString> NoReasoning;
std::set<QString> RelaxedTools;
std::set<QString> NoEffort;
std::set<QString> RefusedEfforts;
std::map<QString, Model> ModelCatalog;
std::map<QString, int> LearnedLimits;

QString CatalogKey(const QString &model) {
	return ActiveProvider().id + '/' + model;
}
rpl::event_stream<> EffortRejections;

void RefuseEffort(const QString &key, const QString &level) {
	RefusedEfforts.insert(key + ' ' + level);
	std::erase(ModelCatalog[key].reasoningEfforts, level);
}

QString SortEffort(const std::vector<QString> &supported) {
	for (const auto &effort : {u"none"_q, u"minimal"_q, u"low"_q, u"medium"_q,
			u"high"_q, u"xhigh"_q, u"max"_q}) {
		if (std::find(supported.begin(), supported.end(), effort) != supported.end()) return effort;
	}
	return supported.empty() ? QString() : supported.front();
}

class Stream {
public:
	void feed(const QByteArray &chunk) {
		if (_completed || !_failure.code.isEmpty()) {
			return;
		}
		_size += chunk.size();
		if (_size > kTrafficLimit) {
			fail("response_too_large");
			return;
		}
		for (const auto character : chunk) {
			if (_skipLf && character == '\n') {
				_skipLf = false;
				continue;
			}
			_skipLf = false;
			if (character == '\r' || character == '\n') {
				line();
				_skipLf = (character == '\r');
			} else {
				_line.append(character);
			}
			if (_completed || !_failure.code.isEmpty()) {
				return;
			}
		}
	}

	const QString &text() const { return _text; }
	const QString &reasoning() const { return _reasoning; }
	const Failure &failure() const { return _failure; }
	bool completed() const { return _completed; }
	const QJsonArray &calls() const { return _calls; }

private:
	void refreshReasoning() {
		_reasoning.clear();
		for (const auto &id : _summaryOrder) {
			const auto &text = _summaries[id];
			if (!_reasoning.isEmpty() && !text.isEmpty()) {
				_reasoning += '\n';
			}
			_reasoning += text;
		}
		if (_reasoning.size() > kAnswerLimit) {
			fail("response_too_large");
		}
	}

	void call(const QJsonObject &item, bool done);

	void fail(const char *code) {
		_failure.code = QString::fromLatin1(code);
	}

	void line() {
		if (_firstLine) {
			_firstLine = false;
			if (_line.startsWith("\xEF\xBB\xBF")) {
				_line.remove(0, 3);
			}
		}
		if (_line.isEmpty()) {
			event();
			_data.clear();
			_event.clear();
		} else if (!_line.startsWith(':')) {
			const auto separator = _line.indexOf(':');
			const auto field = separator < 0 ? _line : _line.first(separator);
			auto value = separator < 0 ? QByteArray() : _line.mid(separator + 1);
			if (value.startsWith(' ')) {
				value.remove(0, 1);
			}
			if (field == "data") {
				_data += value + '\n';
			} else if (field == "event") {
				_event = value;
			}
		}
		_line.clear();
	}

	void event() {
		if (_data.isEmpty()) {
			return;
		}
		_data.chop(1);
		if (_data == "[DONE]") {
			return;
		}
		auto error = QJsonParseError();
		const auto document = QJsonDocument::fromJson(_data, &error);
		if (error.error != QJsonParseError::NoError || !document.isObject()) {
			fail("invalid_stream");
			return;
		}
		const auto object = document.object();
		auto type = object.value(u"type"_q).toString();
		if (type.isEmpty()) {
			type = QString::fromUtf8(_event);
		}
		if (type == u"response.reasoning_summary_part.added"_q) {
			const auto part = object.value(u"part"_q).toObject();
			const auto key = object.value(u"item_id"_q).toString()
				+ '/' + QString::number(object.value(u"summary_index"_q).toInt());
			if (!_summaries.contains(key)) {
				_summaryOrder.push_back(key);
			}
			_summaries[key] = part.value(u"text"_q).toString();
			refreshReasoning();
		} else if (type == u"response.reasoning_summary_text.delta"_q
			|| type == u"response.reasoning_summary_text.done"_q) {
			const auto key = object.value(u"item_id"_q).toString()
				+ '/' + QString::number(object.value(u"summary_index"_q).toInt());
			if (!_summaries.contains(key)) {
				_summaryOrder.push_back(key);
			}
			if (type.endsWith(u".delta"_q)) {
				_summaries[key] += object.value(u"delta"_q).toString();
			} else {
				_summaries[key] = object.value(u"text"_q).toString();
			}
			refreshReasoning();
		} else if (type == u"response.output_text.delta"_q) {
			const auto delta = object.value(u"delta"_q);
			if (!delta.isString()) {
				fail("invalid_stream");
				return;
			}
			_text += delta.toString();
			if (_text.size() + _callSize > kAnswerLimit) {
				fail("response_too_large");
			}
		} else if (type == u"response.output_item.added"_q
			|| type == u"response.output_item.done"_q) {
			const auto item = object.value(u"item"_q).toObject();
			if (item.value(u"type"_q) == u"function_call"_q) {
				call(item, type == u"response.output_item.done"_q);
			} else if (item.value(u"type"_q) == u"reasoning"_q
				&& type == u"response.output_item.done"_q) {
				_calls.append(item);
			}
		} else if (type == u"response.function_call_arguments.delta"_q) {
			const auto delta = object.value(u"delta"_q);
			const auto id = object.value(u"item_id"_q).toString();
			if (!delta.isString() || !_pendingCalls.contains(id)) {
				fail("invalid_stream");
			} else if ((_argumentSize += delta.toString().size()) > kAnswerLimit) {
				fail("response_too_large");
			}
		} else if (type == u"response.completed"_q) {
			if (!_pendingCalls.empty()) {
				fail("invalid_stream");
			} else {
				_completed = true;
			}
		} else if (type == u"response.failed"_q) {
			_failure = Error(object.value(u"response"_q)
				.toObject(), u"response_failed"_q);
		} else if (type == u"response.incomplete"_q) {
			fail("response_incomplete");
		} else if (type == u"error"_q) {
			_failure = Error(object, u"response_error"_q);
		}
	}

	QByteArray _line;
	QByteArray _data;
	QByteArray _event;
	QString _text;
	QString _reasoning;
	std::map<QString, QString> _summaries;
	std::vector<QString> _summaryOrder;
	QJsonArray _calls;
	std::set<QString> _pendingCalls;
	std::set<QString> _finishedCalls;
	Failure _failure;
	qsizetype _argumentSize = 0;
	qsizetype _callSize = 0;
	qsizetype _size = 0;
	bool _skipLf = false;
	bool _firstLine = true;
	bool _completed = false;

};

void Stream::call(const QJsonObject &item, bool done) {
	const auto id = item.value(u"id"_q).toString();
	if (id.isEmpty()) {
		fail("invalid_stream");
		return;
	}
	if (!done) {
		if (!_pendingCalls.insert(id).second) {
			fail("invalid_stream");
		}
		return;
	}
	const auto callId = item.value(u"call_id"_q).toString();
	const auto name = item.value(u"name"_q).toString();
	const auto space = item.value(u"namespace"_q).toString(u"telegram"_q);
	const auto arguments = item.value(u"arguments"_q);
	if (callId.isEmpty() || name.isEmpty() || space != u"telegram"_q
		|| !arguments.isString() || !_finishedCalls.insert(callId).second) {
		fail("invalid_stream");
		return;
	}
	_callSize += arguments.toString().size();
	if (_text.size() + _callSize > kAnswerLimit || _calls.size() >= 50) {
		fail("response_too_large");
		return;
	}
	_pendingCalls.erase(id);
	auto call = QJsonObject{
		{ u"type"_q, u"function_call"_q },
		{ u"call_id"_q, callId },
		{ u"name"_q, name },
		{ u"namespace"_q, space },
		{ u"arguments"_q, arguments },
	};
	if (item["extra_content"].isObject()) {
		call["extra_content"] = item["extra_content"];
	}
	_calls.append(call);
}

class Operation;
std::set<Operation*> Active;

class Operation final : public QObject {
public:
	Operation(QObject *context) : QObject(context) {
		Active.insert(this);
		_network.setProxy(NetworkProxy());
	}

	~Operation() {
		Active.erase(this);
		cancel();
	}

	void cancel() {
		_settled = true;
		if (_reply) {
			QObject::disconnect(_reply, nullptr, this, nullptr);
			_reply->abort();
		}
	}

	void models(std::function<void(std::vector<Model>, Failure)> done) {
		_models = std::move(done);
		authorize();
	}

	void generate(QJsonArray input, QString instructions,
			std::function<void(QString)> snapshot,
			std::function<void(Failure)> error,
			std::function<void(QJsonArray)> done,
			bool tools,
			std::function<void()> sent = {},
			std::function<void(QString)> reasoning = {},
			bool sort = false, std::function<bool()> allowed = {},
			bool batch = false) {
		_sort = sort;
		_batch = batch;
		_allowed = std::move(allowed);
		_reasoning = std::move(reasoning);
		_sent = std::move(sent);
		_tools = tools && (_provider.tools || instructions.startsWith(u"This is a connection test"_q));
		_input = std::move(input);
		_fileInput = HasFileInput(_input);
		_instructions = std::move(instructions);
		_snapshot = std::move(snapshot);
		_error = std::move(error);
		_done = std::move(done);
		authorize();
	}

private:
	bool permitted() {
		if (!_allowed) return true;
		const auto guard = QPointer<Operation>(this);
		const auto callback = _allowed;
		const auto allowed = callback && callback();
		if (!guard || guard->_settled) return false;
		if (!allowed) {
			auto failure = Failure();
			failure.code = u"sort_changed"_q;
			fail(std::move(failure));
		}
		return allowed;
	}

	void authorize() {
		if (_settled) {
			return;
		}
		if (!permitted()) return;
		WithToken(this, [guard = QPointer<Operation>(this)](
				QByteArray token, QString error) {
			if (!guard || guard->_settled) {
				return;
			}
			if (!guard->permitted()) return;
			if (!error.isEmpty() || (token.isEmpty() && !guard->_provider.local)) {
				auto failure = Failure();
				failure.code = u"sign_in_required"_q;
				failure.accessError = std::move(error);
				guard->fail(std::move(failure));
				return;
			}
			guard->_token = std::move(token);
			guard->_model = ModelSlug();
			const auto begin = [=](QUrl base) {
				if (!guard || guard->_settled) {
					return;
				}
				guard->_base = base;
				guard->start(!guard->_models && !guard->_model.isEmpty());
			};
			if (guard->_provider.subscription()) {
				begin({});
			} else {
				ResolveBase(guard, guard->_provider.base, begin);
			}
		});
	}

	void start(bool response) {
		if (_settled || !permitted()) return;
		_response = response;
		_effortRequested = false;
		_reasoningRequested = false;
		const auto active = ActiveProvider();
		const auto completions = !_provider.subscription() && _provider.id != u"openai"_q;
		const auto url = _provider.subscription()
			? Endpoint(response ? "/v1/responses" : "/v1/models")
			: ProviderEndpoint(_base, !response ? u"models"_q
				: completions ? u"chat/completions"_q : u"responses"_q);
		if (url.isEmpty() || active.id != _provider.id || active.base != _provider.base) {
			auto failure = Failure();
			failure.code = u"invalid_endpoint"_q;
			fail(std::move(failure));
			return;
		}
		if (_base.scheme() == u"http"_q) {
			_network.setProxy(QNetworkProxy::NoProxy);
		}
		auto request = QNetworkRequest(url);
		request.setAttribute(QNetworkRequest::RedirectPolicyAttribute,
			QNetworkRequest::ManualRedirectPolicy);
		request.setAttribute(QNetworkRequest::CookieLoadControlAttribute,
			QNetworkRequest::Manual);
		request.setAttribute(QNetworkRequest::CookieSaveControlAttribute,
			QNetworkRequest::Manual);
		// A model may think for a while before the first word.
		request.setTransferTimeout(_provider.local ? 300000 : response ? 180000 : 60000);
		if (!_token.isEmpty()) {
			request.setRawHeader("Authorization", "Bearer " + _token);
		}
		if (_provider.id == u"anthropic"_q && !response) {
			request.setRawHeader("x-api-key", _token);
			request.setRawHeader("anthropic-version", "2023-06-01");
		}
		if (response) {
			request.setHeader(QNetworkRequest::ContentTypeHeader,
				u"application/json"_q);
			request.setRawHeader("Accept", "text/event-stream");
			auto body = QJsonObject{
				{ u"model"_q, _model },
				{ u"input"_q, _input },
				{ u"instructions"_q, _instructions },
				{ u"store"_q, false },
				{ u"stream"_q, true },
			};
			if ((_tools || _batch) && !NoReasoning.contains(CatalogKey(_model))) {
				auto reasoning = QJsonObject();
				if (_tools) reasoning.insert(u"summary"_q, u"auto"_q);
				const auto &known = ModelCatalog[CatalogKey(_model)].reasoningEfforts;
				const auto effort = _sort ? SortEffort(known) : Effort();
				if (!_omitEffort && !NoEffort.contains(CatalogKey(_model)) && !effort.isEmpty()
					&& std::find(known.begin(), known.end(), effort) != known.end()) {
					reasoning.insert(u"effort"_q, effort);
					_effortRequested = true;
					_effort = effort;
				}
				if (!reasoning.empty()) {
					body.insert(u"reasoning"_q, reasoning);
					if (_tools) body.insert(u"include"_q, QJsonArray{u"reasoning.encrypted_content"_q});
					_reasoningRequested = true;
				}
			}
			if (_tools) {
				body.insert(u"tools"_q, AssistantTools());
				body.insert(u"parallel_tool_calls"_q, true);
			}
			auto options = CompletionsOptions();
			if (completions) {
				options.openRouter = _provider.id == u"openrouter"_q;
				options.gemini = _provider.id == u"gemini"_q;
				options.anthropic = _provider.id == u"anthropic"_q;
				options.relaxedTools = RelaxedTools.contains(CatalogKey(_model));
				options.allowDataCollection = active.allowDataCollection;
				options.supportsImages = _provider.images;
				options.supportsFiles = _provider.files;
				options.supportsReasoningEffort = _effortRequested;
				options.returnReasoning = _provider.id == u"deepseek"_q || _provider.local;
				_reasoningRequested = false;
				_parser->translator.emplace(options);
			}
			InBackground(this, [body = std::move(body), options, completions] {
				const auto result = completions
					? ToCompletions(body, options)
					: CompletionsRequest{ body };
				return std::pair(
					QJsonDocument(result.body).toJson(QJsonDocument::Compact),
					result.error);
			}, [this, request](auto result) {
				if (_settled) return;
				if (!result.second.isEmpty()) {
					auto failure = Failure();
					failure.code = result.second;
					fail(std::move(failure));
					return;
				}
				if (!permitted()) return;
				_reply = _network.post(request, result.first);
				if (_sent) {
					QObject::connect(_reply, &QNetworkReply::requestSent, this, [this] {
						if (auto sent = std::exchange(_sent, {})) sent();
					});
				}
				watchReply();
			});
		} else {
			if (!permitted()) return;
			_reply = _network.get(request);
			watchReply();
		}
	}

	void watchReply() {
		// A VPN may swallow a connection: a lost one must not take as long as a thinking model.
		const auto sent = std::make_shared<bool>(false);
		QObject::connect(_reply, &QNetworkReply::requestSent, _reply, [=] {
			*sent = true;
		});
		QTimer::singleShot(kConnectTimeout, _reply, [=, reply = _reply.data()] {
			if (!*sent) {
				reply->abort();
			}
		});
		_reply->setReadBufferSize(kTrafficLimit + 1);
		QObject::connect(_reply, &QNetworkReply::readyRead, this, [this] {
			receive();
		});
		QObject::connect(_reply, &QNetworkReply::finished, this, [this] {
			receive(true);
		});
	}

	int status() const {
		return _reply->attribute(QNetworkRequest::HttpStatusCodeAttribute).toInt();
	}

	Failure describe(Failure failure) const {
		failure.status = status();
		failure.retryAfter = _reply->rawHeader("Retry-After").trimmed().toInt();
		failure.requestId = QString::fromUtf8(_reply->rawHeader("x-request-id"));
		return failure;
	}

	void receive(bool final = false) {
		if (_settled) {
			return;
		}
		if (_parsing) {
			_finishPending |= final;
			return;
		}
		const auto chunk = _reply->bytesAvailable()
			? _reply->read(kTrafficLimit + 1) : QByteArray();
		if (!_response || status() < 200 || status() >= 300) {
			if (_body.size() + chunk.size() > kTrafficLimit) {
				auto failure = Failure();
				failure.code = u"response_too_large"_q;
				fail(describe(std::move(failure)));
			} else {
				_body += chunk;
				if (final) {
					InBackground(this, [body = _body] {
						return QJsonDocument::fromJson(body);
					}, [this](QJsonDocument document) {
						if (!_settled) finished(document);
					});
				}
			}
			return;
		}
		if (chunk.isEmpty() && !final) return;
		_parsing = true;
		InBackground(this, [parser = _parser, chunk, final] {
			auto &stream = parser->stream;
			auto &translator = parser->translator;
			const auto before = stream.text().size();
			const auto previous = stream.reasoning();
			stream.feed(translator ? translator->feed(chunk) : chunk);
			if (final && translator) stream.feed(translator->finish());
			auto update = Update();
			update.failure = stream.failure();
			if (before != stream.text().size()) update.text = stream.text();
			if (previous != stream.reasoning()) update.reasoning = stream.reasoning();
			if (stream.completed()) update.calls = stream.calls();
			return update;
		}, [this, final](Update update) {
			if (_settled) return;
			const auto guard = QPointer<Operation>(this);
			if (!update.failure.code.isEmpty()) {
				fail(describe(std::move(update.failure)));
				return;
			}
			if (_reasoning && !update.reasoning.isNull()) {
				_reasoning(std::move(update.reasoning));
				if (!guard || _settled) return;
			}
			if (!update.text.isNull()) {
				_snapshot(std::move(update.text));
				if (!guard || _settled) return;
			}
			_parsing = false;
			if (update.calls) {
				complete(*update.calls);
			} else if (final) {
				finished({});
			} else if (_finishPending || _reply->bytesAvailable()) {
				receive(std::exchange(_finishPending, false));
			}
		});
	}

	void complete(const QJsonArray &calls) {
		if (!_tools && std::any_of(calls.begin(), calls.end(),
				[](const QJsonValue &item) {
					return item.toObject()["type"] != u"reasoning"_q;
				})) {
			auto failure = Failure();
			failure.code = u"unexpected_tool_call"_q;
			fail(describe(std::move(failure)));
			return;
		}
		auto done = std::move(_done);
		cancel();
		deleteLater();
		if (!_doubted.isEmpty()) {
			RefuseEffort(CatalogKey(_model), _doubted);
			if (!_sort) EffortRejections.fire({});
		}
		done(calls);
	}

	void finished(const QJsonDocument &document) {
		const auto guard = QPointer<Operation>(this);
		const auto httpStatus = status();
		if (httpStatus >= 300 && httpStatus < 400) {
			auto failure = Failure();
			failure.code = u"redirect_rejected"_q;
			fail(describe(std::move(failure)));
			return;
		}
		if (httpStatus < 200 || httpStatus >= 300) {
			auto failure = Error(document.object(),
				QString::fromLatin1(httpStatus ? "request_rejected" : "network_error"));
			const auto body = _body.toLower();
			if (httpStatus == 413 || failure.tooLong() || (httpStatus == 400
				&& (body.contains("context length") || body.contains("context_length")
					|| body.contains("context window") || body.contains("too many tokens")
					|| body.contains("input too long") || body.contains("maximum number of tokens")
					|| body.contains("request too large") || body.contains("prompt is too long")))) {
				failure.code = u"context_length_exceeded"_q;
				fail(describe(std::move(failure)));
				return;
			}
			if (httpStatus == 429 && !_retried && !_provider.subscription()) {
				const auto wait = _reply->rawHeader("Retry-After").toInt();
				if (wait > 0 && wait <= 10) {
					_retried = true;
					QTimer::singleShot(wait * 1000, this, [=] {
						if (!_settled) {
							restart();
						}
					});
					return;
				}
			}
			const auto refused = (httpStatus == 400)
				|| (httpStatus == 422 && _parser->translator);
			if (refused && _effortRequested && (_parser->translator || body.contains("effort"))) {
				_omitEffort = true;
				if (ModelCatalog[CatalogKey(_model)].guessedEfforts) {
					// Known for sure only when the same request passes without it.
					_doubted = _effort;
					restart();
					return;
				}
				if (_parser->translator && !_sort) NoEffort.insert(CatalogKey(_model));
				if (!_sort) EffortRejections.fire({});
				if (!guard || _settled) {
					return;
				}
				restart();
				return;
			}
			if (refused && _parser->translator && _tools
				&& RelaxedTools.insert(CatalogKey(_model)).second) {
				_doubted.clear();
				restart();
				return;
			}
			if (httpStatus >= 400 && httpStatus < 500 && _reasoningRequested
				&& (body.contains("reasoning")
					|| body.contains("encrypted_content")
					|| body.contains("rs_"))) {
				// Thoughts from another model or account cannot be read back.
				// Without any of them the model itself does not support this.
				auto dropped = false;
				for (auto i = _input.size(); i > 0; --i) {
					if (_input[i - 1].toObject().value(u"type"_q) == u"reasoning"_q) {
						_input.removeAt(i - 1);
						dropped = true;
					}
				}
				if (!dropped) {
					if (_sort) _omitEffort = true;
					else NoReasoning.insert(CatalogKey(_model));
				}
				restart();
				return;
			}
			if (httpStatus == 400 && HasFileInput(_input)) {
				if (TextFilesAsInputText(_input)) {
					restart();
					return;
				}
				failure = {};
				failure.code = u"file_unsupported"_q;
			}
			failure.body = _body;
			fail(describe(std::move(failure)));
			return;
		}
		if (_reply->error() != QNetworkReply::NoError || _response) {
			auto failure = Failure();
			failure.code = QString::fromLatin1(
				_response ? "stream_interrupted" : "network_error");
			fail(describe(std::move(failure)));
			return;
		}
		const auto catalog = document.object().value(_provider.subscription()
			? u"models"_q : u"data"_q);
		if (!catalog.isArray()) {
			auto failure = Failure();
			failure.code = u"invalid_models"_q;
			fail(describe(std::move(failure)));
			return;
		}
		auto models = std::vector<Model>();
		auto catalogModels = std::map<QString, Model>();
		for (const auto &entry : catalog.toArray()) {
			const auto object = entry.toObject();
			const auto slug = object.value(_provider.subscription() ? u"slug"_q : u"id"_q).toString();
			const auto name = object.value(u"display_name"_q).toString(object["name"].toString());
			if ((!_provider.subscription() || object.value(u"visibility"_q) == u"list"_q)
				&& !slug.isEmpty() && (_token.isEmpty()
					|| (!slug.contains(QString::fromUtf8(_token)) && !name.contains(QString::fromUtf8(_token))))) {
				auto efforts = std::vector<QString>();
				const auto router = _provider.id == u"openrouter"_q;
				const auto reasoning = object["reasoning"].toObject();
				const auto levels = _provider.id == u"anthropic"_q ? QJsonArray()
					: router ? reasoning["supported_efforts"].toArray()
					: object["supported_reasoning_levels"].toArray();
				for (const auto &level : levels) {
					const auto effort = level.isString() ? level.toString()
						: level.toObject().value(u"effort"_q).toString();
					if (!effort.isEmpty() && (!router || effort != u"none"_q) && effort != u"ultra"_q && effort != u"persistent"_q) {
						efforts.push_back(effort);
					}
				}
				const auto guessed = !_provider.subscription() && !router
					&& _provider.id != u"anthropic"_q
					&& !object.contains("supported_reasoning_levels");
				if (guessed) {
					for (const auto &level : LikelyEfforts(_provider, slug)) {
						if (!RefusedEfforts.contains(CatalogKey(slug) + ' ' + level)) {
							efforts.push_back(level);
						}
					}
				}
				auto defaultEffort = (router ? reasoning["default_effort"]
					: object["default_reasoning_level"]).toString();
				if (std::find(efforts.begin(), efforts.end(), defaultEffort) == efforts.end()) {
					defaultEffort.clear();
				}
				models.push_back({ slug, name.isEmpty() ? slug : name,
					std::move(efforts), std::move(defaultEffort), guessed });
				auto &model = models.back();
				const auto modes = object["architecture"].toObject()["input_modalities"].toArray();
				model.images = modes.contains("image") || object["capabilities"].toObject()["vision"].toBool();
				model.files = modes.contains("file") && _provider.id == u"openrouter"_q;
				model.context = object[_provider.subscription() ? "context_window" : "context_length"].toInt();
				catalogModels[CatalogKey(slug)] = model;
			}
		}
		if (models.empty()) {
			auto failure = Failure();
			failure.code = u"no_models"_q;
			fail(describe(std::move(failure)));
			return;
		}
		ModelCatalog = std::move(catalogModels);
		if (_models) {
			_settled = true;
			auto done = std::move(_models);
			deleteLater();
			done(std::move(models), {});
		} else {
			_reply->deleteLater();
			_reply = nullptr;
			_body.clear();
			_model = models.front().slug;
			if (!_batch) SelectModel(this, _model);
			if (!guard || _settled) {
				return;
			}
			start(true);
		}
	}

	void restart() {
		_reply->deleteLater();
		_reply = nullptr;
		_body.clear();
		_parser = std::make_shared<Parser>();
		start(_response);
	}

	void fail(Failure failure) {
		if (_fileInput || !_provider.subscription()) {
			failure.body.clear();
			failure.param.clear();
			failure.requestId.clear();
			if (!failure.tooLong() && failure.code != u"file_unsupported"_q
				&& failure.code != u"sort_changed"_q
				&& failure.code != u"invalid_endpoint"_q
				&& failure.code != u"image_unsupported"_q
				&& failure.code != u"subscription_sharing_usage_limit_exceeded"_q
				&& failure.code != u"subscription_sharing_unsupported_capability"_q
				&& failure.code != u"subscription_sharing_route_not_supported"_q
				&& failure.code != u"subscription_sharing_user_not_eligible"_q
				&& failure.code != u"chatpass_v2_scope_not_authorized"_q
				&& failure.code != u"chatpass_v2_invalid_authorization_context"_q
				&& failure.code != u"sign_in_required"_q
				&& failure.code != u"subscription_sharing_invalid_user"_q
				&& failure.code != u"response_too_large"_q
				&& failure.code != u"stream_interrupted"_q
				&& failure.code != u"response_incomplete"_q
				&& failure.code != u"redirect_rejected"_q) {
				failure.code = u"request_rejected"_q;
			}
		}
		cancel();
		auto models = std::move(_models);
		auto error = std::move(_error);
		deleteLater();
		if (models) {
			models({}, std::move(failure));
		} else if (error) {
			error(std::move(failure));
		}
	}

	const Provider _provider = ActiveProvider();
	QUrl _base;
	struct Parser {
		Stream stream;
		std::optional<CompletionsStream> translator;
	};
	struct Update {
		Failure failure;
		QString text;
		QString reasoning;
		std::optional<QJsonArray> calls;
	};
	std::shared_ptr<Parser> _parser = std::make_shared<Parser>();
	bool _retried = false;
	QNetworkAccessManager _network;
	QPointer<QNetworkReply> _reply;
	QByteArray _token;
	QByteArray _body;
	QJsonArray _input;
	QString _model;
	QString _instructions;
	std::function<void(std::vector<Model>, Failure)> _models;
	std::function<void(QString)> _snapshot;
	std::function<void(QString)> _reasoning;
	bool _reasoningRequested = false;
	bool _effortRequested = false;
	bool _omitEffort = false;
	QString _effort;
	QString _doubted; // A level the model may have rejected.
	std::function<void(Failure)> _error;
	std::function<void(QJsonArray)> _done;
	std::function<void()> _sent;
	bool _fileInput = false;
	std::function<bool()> _allowed;
	bool _sort = false;
	bool _tools = false;
	bool _batch = false;
	bool _parsing = false;
	bool _finishPending = false;
	bool _response = false;
	bool _settled = false;

};

} // namespace

int RequestLimit(int overhead, bool sort) {
	const auto provider = ActiveProvider();
	const auto key = CatalogKey(ModelSlug());
	const auto &model = ModelCatalog[key];
	const auto context = provider.subscription() ? model.context : provider.context;
	const auto effort = sort ? SortEffort(model.reasoningEfforts) : Effort();
	const auto limit = RequestCharacters(context, provider.local, effort, overhead);
	const auto learned = LearnedLimits.find(key);
	return learned == LearnedLimits.end() ? limit : std::min(limit, learned->second);
}

void RememberLimit(int characters) {
	auto &limit = LearnedLimits[CatalogKey(ModelSlug())];
	limit = std::max(2000, limit ? std::min(limit, characters) : characters);
}

bool Failure::limit() const {
	return code == u"subscription_sharing_usage_limit_exceeded"_q;
}

bool Failure::refused() const {
	return ActiveProvider().subscription() && accessError.isEmpty()
		&& (status == 403
			|| code == u"subscription_sharing_user_not_eligible"_q
			|| code == u"chatpass_v2_scope_not_authorized"_q
			|| code == u"chatpass_v2_invalid_authorization_context"_q);
}

QString ErrorText(const Failure &failure) {
	if (failure.code == u"invalid_endpoint"_q) {
		return Text("Use HTTPS or a private network address.",
			"Укажите адрес HTTPS или адрес в частной сети.");
	} else if (failure.code == u"image_unsupported"_q) {
		return Text("This model cannot read images.", "Эта модель не читает изображения.");
	} else if (!ActiveProvider().subscription() && failure.status == 401) {
		return Text("Check the API key.", "Проверьте ключ.");
	} else if (failure.status == 402) {
		return Text("Insufficient funds.", "На счёте недостаточно денег.");
	} else if (failure.status == 404) {
		return Text("Model or address not found.", "Модель или адрес не найдены.");
	} else if (failure.status == 429) {
		return Text("Too many requests. Try later.", "Слишком много запросов. Попробуйте позже.");
	} else if (!failure.accessError.isEmpty()) {
		return failure.accessError;
	} else if (failure.limit()) {
		return Text("ChatGPT limit reached", "Лимит ChatGPT исчерпан");
	} else if (failure.code == u"subscription_sharing_unsupported_capability"_q
		|| failure.code == u"subscription_sharing_route_not_supported"_q) {
		return Text("This request is not available. Try another model.",
			"Этот запрос недоступен. Выберите другую модель.");
	} else if (failure.code == u"file_unsupported"_q) {
		return Text("This model cannot read these files. Choose another model.",
			"Эта модель не читает такие файлы, выберите другую");
	} else if (failure.code == u"tool_check_failed"_q) {
		return Text("Could not check the assistant. Try another model.",
			"Не получилось проверить помощника. Выберите другую модель.");
	} else if (failure.code == u"response_too_large"_q) {
		return Text("The answer is too long. Try fewer messages.",
			"Ответ слишком большой. Попробуйте выбрать меньше сообщений.");
	} else if (failure.code == u"stream_interrupted"_q) {
		return Text("The connection was interrupted. Try again.",
			"Соединение прервалось. Попробуйте ещё раз.");
	} else if (failure.code == u"response_incomplete"_q
		|| failure.code == u"response_empty"_q) {
		return Text("The assistant could not finish the answer. Try again.",
			"Помощник не закончил ответ. Попробуйте ещё раз.");
	} else if (!ActiveProvider().subscription()) {
		return Text("Could not get a reply from %1.", "Не удалось получить ответ от %1.")
			.arg(Recipient(ActiveProvider()));
	} else if (failure.code == u"subscription_sharing_user_not_eligible"_q
		|| failure.code == u"chatpass_v2_scope_not_authorized"_q
		|| failure.code == u"chatpass_v2_invalid_authorization_context"_q) {
		return Text("OpenAI does not let this ChatGPT account answer in other apps. "
			"The reason may be its plan or a workspace administrator. "
			"Connect another service or your own model.",
			"OpenAI не разрешает этому аккаунту ChatGPT отвечать в других приложениях. "
			"Причина может быть в тарифе или в запрете администратора. "
			"Подключите другой сервис или свою модель.");
	} else if (failure.status == 403) {
		return Text("OpenAI does not accept requests from the network HQGram is using. "
			"This happens in countries without ChatGPT. "
			"If a VPN is on, check that HQGram goes through it too.",
			"OpenAI не принимает запросы из сети, через которую работает HQGram. "
			"Так бывает в странах, где нет ChatGPT. "
			"Если включён VPN, проверьте, что HQGram тоже работает через него.");
	} else if (failure.code == u"sign_in_required"_q
		|| failure.code == u"subscription_sharing_invalid_user"_q
		|| failure.status == 401) {
		return Text("Please sign in to ChatGPT again.",
			"Войдите в ChatGPT ещё раз.");
	}
	return Text("ChatGPT is temporarily unavailable. Try again later.",
		"ChatGPT временно недоступен. Попробуйте позже.");
}

QString ErrorCode(const Failure &failure) {
	// Nothing of the conversation gets in here, only a short name and a number.
	static const auto kName = QRegularExpression(u"^[A-Za-z0-9_.-]{1,64}$"_q);
	const auto name = kName.match(failure.code).hasMatch() ? failure.code : QString();
	const auto status = failure.status ? QString::number(failure.status) : QString();
	return name.isEmpty() ? status : status.isEmpty() ? name : name + u", "_q + status;
}

void SelectModel(QObject *context, QString slug) {
	const auto guard = QPointer<QObject>(context);
	const auto id = ActiveProvider().id;
	SetModel(slug);
	const auto provider = ActiveProvider();
	if (!guard || provider.subscription() || provider.id != id || slug != ModelSlug()) {
		return;
	}
	const auto model = ModelCatalog[CatalogKey(slug)];
	const auto apply = [=](int size) {
		const auto active = ActiveProvider();
		if (active.id == id && slug == ModelSlug()) {
			SetCapabilities(active.tools, active.images || model.images,
				active.files || model.files, size);
		}
	};
	if (provider.local) {
		LocalContext(context, provider, slug, apply);
	} else {
		apply(model.context);
	}
}

QObject *Models(QObject *context,
		std::function<void(std::vector<Model>, Failure)> done) {
	auto operation = new Operation(context);
	QTimer::singleShot(0, operation, [=, done = std::move(done)]() mutable {
		operation->models(std::move(done));
	});
	return operation;
}

QObject *Generate(
		QObject *context,
		QJsonArray input,
		QString instructions,
		std::function<void(QString)> snapshot,
		std::function<void(Failure)> error,
		std::function<void()> done,
		std::function<bool()> allowed) {
	auto operation = new Operation(context);
	QTimer::singleShot(0, operation, [=,
			input = std::move(input), instructions = std::move(instructions),
			snapshot = std::move(snapshot), error = std::move(error),
			done = std::move(done), allowed = std::move(allowed)]() mutable {
		operation->generate(std::move(input), std::move(instructions),
			std::move(snapshot), std::move(error),
			[done = std::move(done)](QJsonArray) { done(); }, false,
			{}, {}, false, std::move(allowed));
	});
	return operation;
}

static QObject *GenerateBatch(
		bool sorting,
		QObject *context,
		QJsonArray input,
		QString instructions,
		std::function<void(QString)> snapshot,
		std::function<void(Failure)> error,
		std::function<void()> done,
		std::function<bool()> allowed) {
	auto operation = new Operation(context);
	QTimer::singleShot(0, operation, [=,
			input = std::move(input), instructions = std::move(instructions),
			snapshot = std::move(snapshot), error = std::move(error),
			done = std::move(done), allowed = std::move(allowed)]() mutable {
		operation->generate(std::move(input), std::move(instructions),
			std::move(snapshot), std::move(error),
			[done = std::move(done)](QJsonArray) { done(); }, false,
			{}, {}, sorting, std::move(allowed), true);
	});
	return operation;
}

QObject *GenerateSort(
		QObject *context,
		QJsonArray input,
		QString instructions,
		std::function<void(QString)> snapshot,
		std::function<void(Failure)> error,
		std::function<void()> done,
		std::function<bool()> allowed) {
	return GenerateBatch(true, context, std::move(input), std::move(instructions),
		std::move(snapshot), std::move(error), std::move(done), std::move(allowed));
}

QObject *GenerateDigest(
		QObject *context,
		QJsonArray input,
		QString instructions,
		std::function<void(QString)> snapshot,
		std::function<void(Failure)> error,
		std::function<void()> done,
		std::function<bool()> allowed) {
	return GenerateBatch(false, context, std::move(input), std::move(instructions),
		std::move(snapshot), std::move(error), std::move(done), std::move(allowed));
}

QObject *GenerateRound(
		QObject *context,
		QJsonArray input,
		QString instructions,
		std::function<void(QString)> snapshot,
		std::function<void(Failure)> error,
		std::function<void(QJsonArray)> done,
		std::function<void()> sent,
		std::function<void(QString)> reasoning,
		std::function<bool()> allowed) {
	auto operation = new Operation(context);
	QTimer::singleShot(0, operation, [=,
			input = std::move(input), instructions = std::move(instructions),
			snapshot = std::move(snapshot), error = std::move(error),
			done = std::move(done), sent = std::move(sent),
			reasoning = std::move(reasoning), allowed = std::move(allowed)]() mutable {
		operation->generate(std::move(input), std::move(instructions),
			std::move(snapshot), std::move(error), std::move(done), true,
			std::move(sent), std::move(reasoning), false, std::move(allowed));
	});
	return operation;
}

std::vector<QString> SupportedEfforts() {
	return ModelCatalog[CatalogKey(ModelSlug())].reasoningEfforts;
}

QString ModelTitle() {
	const auto slug = ModelSlug();
	const auto known = ModelCatalog.find(CatalogKey(slug));
	return (known == ModelCatalog.end() || known->second.name.isEmpty())
		? slug : known->second.name;
}

QString DefaultEffort() {
	return ModelCatalog[CatalogKey(ModelSlug())].defaultReasoningEffort;
}

bool EffortsGuessed() {
	return ModelCatalog[CatalogKey(ModelSlug())].guessedEfforts;
}

rpl::producer<> EffortRejected() {
	return EffortRejections.events();
}

QObject *CheckConnection(
		QObject *context,
		std::function<void(Failure)> done) {
	const auto probe = new QObject(context);
	const auto provider = ActiveProvider();
	const auto slug = ModelSlug();
	const auto finish = [=](Failure failure) {
		probe->deleteLater();
		done(std::move(failure));
	};
	auto input = QJsonArray{ QJsonObject{
		{ u"role"_q, u"user"_q },
		{ u"content"_q, u"Check the assistant connection."_q },
	} };
	const auto instructions = u"This is a connection test with no Telegram data. "
		u"Call telegram.find_chats once with query:null, kinds:null, "
		u"unread_only:false, active_since:null, folder:null, limit:1, skip:0. "
		u"The app will return a synthetic empty result. "
		u"Then answer briefly without calling any more tools."_q;
	const auto fallback = [=](Failure failure) {
		if (provider.subscription() || provider.id != ActiveProvider().id
			|| ModelSlug() != slug || (failure.status != 400
				&& failure.code != u"tool_check_failed"_q)) {
			finish(std::move(failure));
			return;
		}
		Generate(probe, input, u"Reply briefly."_q, [](QString) {}, finish, [=] {
			const auto active = ActiveProvider();
			if (active.id == provider.id && ModelSlug() == slug) {
				SetCapabilities(false, active.images, active.files, active.context);
			}
			finish({});
		});
	};
	GenerateRound(probe, input, instructions, [](QString) {}, fallback,
		[=](QJsonArray output) mutable {
			auto calls = QJsonArray();
			for (const auto &item : output) {
				if (item.toObject().value(u"type"_q) == u"function_call"_q) {
					calls.append(item);
				}
			}
			if (calls.size() != 1
				|| calls[0].toObject().value(u"name"_q) != u"find_chats"_q) {
				auto failure = Failure();
				failure.code = u"tool_check_failed"_q;
				fallback(std::move(failure));
				return;
			}
			const auto call = calls[0].toObject();
			for (const auto &item : output) {
				input.append(item);
			}
			input.append(QJsonObject{
				{ u"type"_q, u"function_call_output"_q },
				{ u"call_id"_q, call.value(u"call_id"_q) },
				{ u"output"_q, u"[]"_q },
			});
			const auto fallback = [=](Failure failure) {
		if (provider.subscription() || provider.id != ActiveProvider().id
			|| ModelSlug() != slug || (failure.status != 400
				&& failure.code != u"tool_check_failed"_q)) {
			finish(std::move(failure));
			return;
		}
		Generate(probe, input, u"Reply briefly."_q, [](QString) {}, finish, [=] {
			const auto active = ActiveProvider();
			if (active.id == provider.id && ModelSlug() == slug) {
				SetCapabilities(false, active.images, active.files, active.context);
			}
			finish({});
		});
	};
	GenerateRound(probe, input, instructions, [](QString) {}, fallback,
				[=](QJsonArray more) {
					auto failure = Failure();
					for (const auto &item : more) {
						if (item.toObject().value(u"type"_q) != u"reasoning"_q) {
							failure.code = u"tool_check_failed"_q;
						}
					}
					const auto active = ActiveProvider();
					if (failure.code.isEmpty() && !provider.subscription()
						&& active.id == provider.id && ModelSlug() == slug) {
						SetCapabilities(true, active.images, active.files, active.context);
					}
					finish(std::move(failure));
				});
		});
	return probe;
}

void CancelRequest(QObject *request) {
	if (const auto operation = dynamic_cast<Operation*>(request)) {
		operation->cancel();
		operation->deleteLater();
	}
}

void CancelRequests() {
	for (const auto operation : Active) {
		operation->cancel();
		operation->deleteLater();
	}
}

} // namespace HqAi
