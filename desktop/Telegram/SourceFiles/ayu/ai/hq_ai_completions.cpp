#include "ayu/ai/hq_ai_completions.h"

#include "ayu/ai/hq_ai_file_input.h"

#include <QtCore/QJsonDocument>
#include <QtCore/QSet>
#include <QtCore/QUuid>

#include <cmath>
#include <utility>

namespace HqAi {
namespace {

constexpr auto kTrafficLimit = 8 * 1024 * 1024;
constexpr auto kAnswerLimit = 256 * 1024;

QString FileName(QString name) {
	name = name.section('/', -1).section('\\', -1);
	for (auto &ch : name) {
		if (ch.category() == QChar::Other_Control || ch.category() == QChar::Other_Format) {
			ch = QChar(' ');
		}
	}
	return name;
}

QString ConvertContent(QJsonValue source, const CompletionsOptions &options, QJsonValue &output) {
	if (source.isString() || source.isNull() || source.isUndefined()) {
		output = source.isString() ? source : QJsonValue(QString());
		return {};
	} else if (!source.isArray()) {
		return QString::fromLatin1("invalid_input");
	}
	auto result = QJsonArray();
	for (const auto &value : source.toArray()) {
		const auto part = value.toObject();
		const auto type = part["type"].toString();
		if (type == "input_text" || type == "output_text" || type == "text") {
			if (!part["text"].isString()) return QString::fromLatin1("invalid_input");
			result.append(QJsonObject{{"type", "text"}, {"text", part["text"]}});
		} else if (type == "input_image") {
			if (!options.supportsImages) return QString::fromLatin1("image_unsupported");
			if (!part["image_url"].isString()) return QString::fromLatin1("invalid_input");
			result.append(QJsonObject{{"type", "image_url"},
				{"image_url", QJsonObject{{"url", part["image_url"]}}}});
		} else if (type == "input_file") {
			const auto uri = part["file_data"].toString();
			const auto separator = uri.indexOf(QString::fromLatin1(";base64,"));
			if (!uri.startsWith(QString::fromLatin1("data:")) || separator < 0) {
				return QString::fromLatin1("file_unsupported");
			}
			const auto mime = uri.mid(5, separator - 5);
			const auto bytes = QByteArray::fromBase64Encoding(uri.mid(separator + 8).toLatin1(),
				QByteArray::AbortOnBase64DecodingErrors);
			if (!bytes) return QString::fromLatin1("file_unsupported");
			const auto name = FileName(part["filename"].toString());
			if (TextFileMime(mime)) {
				const auto text = AttachmentText(bytes.decoded);
				if (!text) return QString::fromLatin1("file_unsupported");
				result.append(QJsonObject{{"type", "text"}, {"text",
					QString::fromLatin1("[file \"") + name + QString::fromLatin1("\"]\n") + *text}});
			} else if (options.supportsFiles && !options.anthropic) {
				result.append(QJsonObject{{"type", "file"},
					{"file", QJsonObject{{"filename", name}, {"file_data", uri}}}});
			} else {
				return QString::fromLatin1("file_unsupported");
			}
		} else {
			return QString::fromLatin1("invalid_input");
		}
	}
	output = result;
	return {};
}

bool AddTools(QJsonArray tools, QJsonArray &result) {
	for (const auto &entry : tools) {
		auto tool = entry.toObject();
		if (tool["type"] == "namespace") {
			if (!AddTools(tool["tools"].toArray(), result)) return false;
		} else if (tool["type"] == "function" && !tool["name"].toString().isEmpty()) {
			tool.remove("type");
			tool.remove("namespace");
			result.append(QJsonObject{{"type", "function"}, {"function", tool}});
		} else {
			return false;
		}
	}
	return true;
}

} // namespace

CompletionsRequest ToCompletions(const QJsonObject &request, const CompletionsOptions &options) {
	const auto rejected = [](const char *error) {
		return CompletionsRequest{{}, QString::fromLatin1(error)};
	};
	if (options.reasoningField != "reasoning_content" && options.reasoningField != "reasoning") {
		return rejected("invalid_options");
	}
	if (!request["input"].isArray() || request["model"].toString().isEmpty()) {
		return rejected("invalid_input");
	}
	auto messages = QJsonArray();
	const auto instructions = request["instructions"].toString();
	if (!instructions.isEmpty()) {
		messages.append(QJsonObject{{"role", "system"}, {"content", instructions}});
	}
	auto reasoning = QString();
	for (const auto &entry : request["input"].toArray()) {
		const auto item = entry.toObject();
		const auto type = item["type"].toString();
		if (type == "reasoning") {
			if (options.returnReasoning) reasoning += item["completions_reasoning"].toString();
		} else if (type == "function_call") {
			if (item["call_id"].toString().isEmpty() || item["name"].toString().isEmpty()
				|| !item["arguments"].isString()) return rejected("invalid_input");
			auto message = messages.empty() ? QJsonObject() : messages.last().toObject();
			const auto reuse = message["role"] == "assistant";
			if (!reuse) message = QJsonObject{{"role", "assistant"}, {"content", QJsonValue()}};
			auto calls = message["tool_calls"].toArray();
			auto call = QJsonObject{{"id", item["call_id"]}, {"type", "function"},
				{"function", QJsonObject{{"name", item["name"]}, {"arguments", item["arguments"]}}}};
			if (options.gemini) {
				auto extra = item["extra_content"].toObject();
				auto google = extra["google"].toObject();
				if (google["thought_signature"].toString().isEmpty()) {
					google["thought_signature"] = "skip_thought_signature_validator";
					extra["google"] = google;
				}
				call["extra_content"] = extra;
			}
			calls.append(call);
			message["tool_calls"] = calls;
			if (!reasoning.isEmpty()) message[options.reasoningField] = std::exchange(reasoning, {});
			if (reuse) messages[messages.size() - 1] = message;
			else messages.append(message);
		} else if (type == "function_call_output") {
			if (item["call_id"].toString().isEmpty() || !item["output"].isString()) {
				return rejected("invalid_input");
			}
			messages.append(QJsonObject{{"role", "tool"}, {"tool_call_id", item["call_id"]},
				{"content", item["output"]}});
		} else {
			auto role = item["role"].toString();
			if (role == "developer") role = QString::fromLatin1("system");
			if (role != "system" && role != "user" && role != "assistant") return rejected("invalid_input");
			auto content = QJsonValue();
			const auto error = ConvertContent(item["content"], options, content);
			if (!error.isEmpty()) return {{}, error};
			auto message = QJsonObject{{"role", role}, {"content", content}};
			if (role == "assistant" && !reasoning.isEmpty()) {
				message[options.reasoningField] = std::exchange(reasoning, {});
			}
			messages.append(message);
		}
	}
	auto body = QJsonObject{{"model", request["model"]}, {"messages", messages}, {"stream", true}};
	auto tools = QJsonArray();
	if (!AddTools(request["tools"].toArray(), tools)) return rejected("invalid_tools");
	if (!tools.empty()) {
		if (options.relaxedTools) {
			for (auto i = 0; i != tools.size(); ++i) {
				auto tool = tools[i].toObject();
				auto function = tool["function"].toObject();
				function.remove("strict");
				tool["function"] = function;
				tools[i] = tool;
			}
		} else if (request["parallel_tool_calls"].isBool()) {
			body["parallel_tool_calls"] = request["parallel_tool_calls"];
		}
		body["tools"] = tools;
		if (options.anthropic) body["tool_choice"] = "auto";
	}
	if (options.supportsReasoningEffort && !options.anthropic) {
		const auto effort = request["reasoning"].toObject()["effort"].toString();
		if (!effort.isEmpty()) body["reasoning_effort"] = effort;
	}
	if (options.openRouter && !options.allowDataCollection) {
		body["provider"] = QJsonObject{{"data_collection", "deny"}};
	}
	return {std::move(body), {}};
}

CompletionsStream::CompletionsStream(CompletionsOptions options)
: _options(std::move(options)) {
}

QByteArray CompletionsStream::feed(const QByteArray &chunk) {
	if (_ended) return {};
	_received += chunk.size();
	if (_received > kTrafficLimit) {
		fail("response_too_large");
		return std::exchange(_output, {});
	}
	for (const auto ch : chunk) {
		if (_skipLf && ch == '\n') {
			_skipLf = false;
			continue;
		}
		_skipLf = false;
		if (ch == '\n' || ch == '\r') {
			line();
			_skipLf = ch == '\r';
		} else {
			_line += ch;
		}
		if (_ended) break;
	}
	return std::exchange(_output, {});
}

QByteArray CompletionsStream::finish() {
	if (!_ended && !_line.isEmpty()) line();
	if (!_ended && !_data.isEmpty()) event();
	if (!_ended && !_finishReason.isEmpty()) end();
	if (!_ended) fail("stream_interrupted");
	return std::exchange(_output, {});
}

bool CompletionsStream::completed() const {
	return _completed;
}

QString CompletionsStream::error() const {
	return _error;
}

void CompletionsStream::emitEvent(QJsonObject event) {
	_output += "data: " + QJsonDocument(event).toJson(QJsonDocument::Compact) + "\n\n";
}

void CompletionsStream::fail(const char *code) {
	if (_ended) return;
	_ended = true;
	_error = QString::fromLatin1(code);
	emitEvent(QJsonObject{{"type", "error"}, {"code", _error}});
}

void CompletionsStream::line() {
	if (_firstLine) {
		_firstLine = false;
		if (_line.startsWith("\xEF\xBB\xBF")) _line.remove(0, 3);
	}
	if (_line.isEmpty()) {
		event();
		_data.clear();
		_event.clear();
	} else if (!_line.startsWith(':')) {
		const auto separator = _line.indexOf(':');
		const auto field = separator < 0 ? _line : _line.first(separator);
		auto value = separator < 0 ? QByteArray() : _line.mid(separator + 1);
		if (value.startsWith(' ')) value.remove(0, 1);
		if (field == "data") _data += value + '\n';
		else if (field == "event") _event = value;
	}
	_line.clear();
}

void CompletionsStream::event() {
	if (_data.isEmpty()) return;
	const auto data = _data.trimmed();
	if (data == "[DONE]") {
		end();
		return;
	}
	auto parse = QJsonParseError();
	const auto document = QJsonDocument::fromJson(data, &parse);
	if (parse.error != QJsonParseError::NoError || !document.isObject()) {
		fail("invalid_stream");
		return;
	}
	const auto object = document.object();
	if ((object.contains("error") && !object["error"].isNull()) || _event == "error") {
		fail("provider_error");
		return;
	}
	if (!object.contains("choices")) return;
	if (!object["choices"].isArray()) {
		fail("invalid_stream");
		return;
	}
	for (const auto &value : object["choices"].toArray()) {
		const auto choice = value.toObject();
		if (choice["index"].toInt() != 0) continue;
		delta(choice["delta"].toObject());
		if (_ended) return;
		const auto reason = choice["finish_reason"].toString();
		if (!reason.isEmpty()) {
			if (!_finishReason.isEmpty() && reason != _finishReason) {
				fail("invalid_stream");
				return;
			}
			_finishReason = reason;
		}
	}
}

void CompletionsStream::delta(const QJsonObject &object) {
	if (!_finishReason.isEmpty() && (!object["content"].toString().isEmpty()
		|| !object["reasoning"].toString().isEmpty() || !object["reasoning_content"].toString().isEmpty()
		|| !object["tool_calls"].toArray().isEmpty())) {
		fail("invalid_stream");
		return;
	}
	const auto content = object["content"];
	const auto thought = object["reasoning_content"].isString()
		? object["reasoning_content"] : object["reasoning"];
	if ((!content.isNull() && !content.isUndefined() && !content.isString())
		|| (!thought.isNull() && !thought.isUndefined() && !thought.isString())) {
		fail("invalid_stream");
		return;
	}
	_size += content.toString().size() + thought.toString().size();
	if (_size > kAnswerLimit) {
		fail("response_too_large");
		return;
	}
	if (!thought.toString().isEmpty()) {
		_reasoning += thought.toString();
		emitEvent(QJsonObject{{"type", "response.reasoning_summary_text.delta"},
			{"item_id", "cc_reasoning"}, {"summary_index", 0}, {"delta", thought}});
	}
	if (!content.toString().isEmpty()) {
		emitEvent(QJsonObject{{"type", "response.output_text.delta"}, {"delta", content}});
	}
	if (!object["tool_calls"].isUndefined() && !object["tool_calls"].isNull()
		&& !object["tool_calls"].isArray()) {
		fail("invalid_stream");
		return;
	}
	for (const auto &value : object["tool_calls"].toArray()) {
		const auto fragment = value.toObject();
		const auto id = fragment["id"].toString();
		const auto function = fragment["function"].toObject();
		const auto name = function["name"].toString();
		auto number = fragment["index"].toDouble(-1);
		if (!fragment.contains("index")) {
			number = _lastCall;
			if (!id.isEmpty()) {
				number = _calls.empty() ? 0 : _calls.lastKey() + 1;
				for (auto i = _calls.cbegin(); i != _calls.cend(); ++i) {
					if (i->id == id) {
						number = i.key();
						break;
					}
				}
			} else if (!name.isEmpty()) {
				number = _calls.empty() ? 0 : _calls.lastKey() + 1;
			}
		}
		if (number < 0 || number >= 50 || std::floor(number) != number
			|| (fragment.contains("type") && fragment["type"] != "function")) {
			fail("invalid_stream");
			return;
		}
		const auto index = int(number);
		const auto itemId = QString::fromLatin1("cc_tool_") + QString::number(index);
		if (!_calls.contains(index)) {
			_calls.insert(index, {});
			emitEvent(QJsonObject{{"type", "response.output_item.added"},
				{"item", QJsonObject{{"type", "function_call"}, {"id", itemId}}}});
		}
		_lastCall = index;
		auto &call = _calls[index];
		if (fragment["extra_content"].isObject()) {
			call.extra = fragment["extra_content"].toObject();
		}
		const auto arguments = function["arguments"];
		if (!arguments.isUndefined() && !arguments.isNull() && !arguments.isString()) {
			fail("invalid_stream");
			return;
		}
		if (call.id != id) call.id += id;
		if (call.name != name) call.name += name;
		call.arguments += arguments.toString();
		_size += id.size() + name.size() + arguments.toString().size();
		if (_size > kAnswerLimit) {
			fail("response_too_large");
			return;
		}
		if (!arguments.toString().isEmpty()) {
			emitEvent(QJsonObject{{"type", "response.function_call_arguments.delta"},
				{"item_id", itemId}, {"delta", arguments}});
		}
	}
}

void CompletionsStream::end() {
	if (_finishReason.isEmpty()) {
		fail("invalid_stream");
		return;
	} else if (_finishReason != "stop" && _finishReason != "tool_calls") {
		fail("response_incomplete");
		return;
	}
	if (_finishReason == "tool_calls" && _calls.empty()) {
		fail("invalid_stream");
		return;
	}
	auto ids = QSet<QString>();
	for (auto &call : _calls) {
		if (call.id.isEmpty()) {
			call.id = QUuid::createUuid().toString(QUuid::WithoutBraces);
		}
		if (call.name.isEmpty() || ids.contains(call.id)) {
			fail("invalid_stream");
			return;
		}
		ids.insert(call.id);
	}
	if (!_reasoning.isEmpty()) {
		auto item = QJsonObject{{"type", "reasoning"}, {"id", "cc_reasoning"},
			{"summary", QJsonArray{QJsonObject{{"type", "summary_text"}, {"text", _reasoning}}}}};
		if (_options.returnReasoning) item["completions_reasoning"] = _reasoning;
		emitEvent(QJsonObject{{"type", "response.output_item.done"}, {"item", item}});
	}
	for (auto i = _calls.cbegin(); i != _calls.cend(); ++i) {
		const auto &call = i.value();
		auto item = QJsonObject{
			{"type", "function_call"}, {"id", QString::fromLatin1("cc_tool_") + QString::number(i.key())},
			{"call_id", call.id}, {"name", call.name}, {"namespace", "telegram"}, {"arguments", call.arguments}};
		if (!call.extra.isEmpty()) item["extra_content"] = call.extra;
		emitEvent(QJsonObject{{"type", "response.output_item.done"}, {"item", item}});
	}
	emitEvent(QJsonObject{{"type", "response.completed"}});
	_completed = _ended = true;
}

} // namespace HqAi
