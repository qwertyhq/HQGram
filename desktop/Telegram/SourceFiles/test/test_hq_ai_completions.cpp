#include "ayu/ai/hq_ai_completions.h"

#include <QtCore/QJsonDocument>

#include <cassert>
#include <iostream>

namespace {

QByteArray Chunk(QJsonObject delta, QJsonValue reason = {}) {
	return "data: " + QJsonDocument(QJsonObject{{"choices", QJsonArray{
		QJsonObject{{"index", 0}, {"delta", delta}, {"finish_reason", reason}}}}})
		.toJson(QJsonDocument::Compact) + "\r\n\r\n";
}

QJsonArray Events(QByteArray bytes) {
	auto result = QJsonArray();
	for (auto line : bytes.split('\n')) {
		if (line.startsWith("data: ")) {
			result.append(QJsonDocument::fromJson(line.mid(6)).object());
		}
	}
	return result;
}

} // namespace

int main() {
	using namespace HqAi;
	auto options = CompletionsOptions();
	options.openRouter = true;
	options.returnReasoning = true;
	options.supportsReasoningEffort = true;
	const auto original = QJsonObject{{"model", "model"}, {"instructions", "rules"},
		{"input", QJsonArray{
			QJsonObject{{"role", "user"}, {"content", "owner"}},
			QJsonObject{{"type", "reasoning"}, {"completions_reasoning", "think"}},
			QJsonObject{{"role", "assistant"}, {"content", "offer"}},
			QJsonObject{{"type", "function_call"}, {"call_id", "a"}, {"name", "find_chats"}, {"arguments", "{}"}},
			QJsonObject{{"type", "function_call"}, {"call_id", "b"}, {"name", "read_messages"}, {"arguments", "{}"}},
			QJsonObject{{"type", "function_call_output"}, {"call_id", "a"}, {"output", "[]"}},
			QJsonObject{{"type", "function_call_output"}, {"call_id", "b"}, {"output", "{}"}}}},
		{"reasoning", QJsonObject{{"effort", "high"}}},
		{"tools", QJsonArray{QJsonObject{{"type", "namespace"}, {"name", "telegram"},
			{"tools", QJsonArray{QJsonObject{{"type", "function"}, {"name", "find_chats"},
				{"parameters", QJsonObject{{"type", "object"}}}}}}}}}};
	{
		auto stream = CompletionsStream();
		const auto output = stream.feed(Chunk({{"content", "OK"}}, "stop")
			+ "data: {\"usage\":{},\"error\":null}\n\n"
			+ "data: {\"choices\":[{\"delta\":{\"role\":\"assistant\",\"content\":\"\",\"reasoning\":\"\"},"
				"\"finish_reason\":\"stop\"}],\"usage\":{}}\n\ndata: [DONE]\n\n");
		assert(stream.completed() && output.contains("response.completed"));
	}
	{
		auto stream = CompletionsStream();
		auto output = stream.feed(Chunk({{"content", "OK"}}, "stop"));
		output += stream.finish();
		assert(stream.completed() && output.contains("response.completed"));
	}
	{
		const auto extra = QJsonObject{{"google", QJsonObject{{"thought_signature", "signed"}}}, {"keep", 42}};
		const auto first = QJsonObject{{"id", "a"}, {"extra_content", extra},
			{"function", QJsonObject{{"name", "find_chats"}, {"arguments", "{"}}}};
		const auto second = QJsonObject{{"id", ""}, {"function", QJsonObject{{"name", "find_chats"}, {"arguments", "{}"}}}};
		auto stream = CompletionsStream();
		const auto output = stream.feed(Chunk({{"tool_calls", QJsonArray{first}}})
			+ Chunk({{"tool_calls", QJsonArray{QJsonObject{{"id", "a"},
				{"function", QJsonObject{{"name", "find_chats"}, {"arguments", "}"}}}}, second}}}, "stop")
			+ "data: [DONE]\n\n");
		auto calls = QJsonArray();
		for (const auto &event : Events(output)) {
			if (event.toObject()["type"] == "response.output_item.done") calls.append(event.toObject()["item"]);
		}
		assert(stream.completed() && calls.size() == 2);
		assert(calls[0].toObject()["extra_content"] == extra);
		assert(calls[0].toObject()["arguments"] == "{}" && calls[0].toObject()["name"] == "find_chats");
		assert(!calls[1].toObject()["call_id"].toString().isEmpty());
		auto request = original;
		request["input"] = calls;
		auto gemini = CompletionsOptions();
		gemini.gemini = true;
		const auto translated = ToCompletions(request, gemini);
		const auto sent = translated.body["messages"].toArray().last().toObject()["tool_calls"].toArray();
		assert(sent[0].toObject()["extra_content"] == extra);
		assert(sent[1].toObject()["extra_content"].toObject()["google"].toObject()["thought_signature"]
			== "skip_thought_signature_validator");
		assert(!QJsonDocument(ToCompletions(request).body).toJson().contains("extra_content"));
	}
	{
		auto anthropic = CompletionsOptions();
		anthropic.anthropic = true;
		anthropic.supportsReasoningEffort = anthropic.supportsFiles = true;
		auto request = original;
		request["tool_choice"] = "required";
		request["max_tokens"] = 4096;
		const auto body = ToCompletions(request, anthropic).body;
		assert(!body.contains("max_tokens") && !body.contains("reasoning_effort"));
		assert(body["tool_choice"] == "auto");
		request["input"] = QJsonArray{QJsonObject{{"role", "user"}, {"content", QJsonArray{QJsonObject{
			{"type", "input_file"}, {"filename", "x.pdf"}, {"file_data", "data:application/pdf;base64,AA=="}}}}}};
		assert(ToCompletions(request, anthropic).error == "file_unsupported");
	}
	const auto translated = ToCompletions(original, options);
	assert(translated.error.isEmpty());
	const auto messages = translated.body["messages"].toArray();
	assert(messages.size() == 5 && messages[0].toObject()["role"] == "system");
	assert(messages[0].toObject()["content"] == "rules");
	assert(messages[2].toObject()["content"] == "offer");
	assert(messages[2].toObject()["reasoning_content"] == "think");
	assert(messages[2].toObject()["tool_calls"].toArray().size() == 2);
	assert(messages[3].toObject()["tool_call_id"] == "a");
	assert(translated.body["tools"].toArray()[0].toObject()["function"].toObject()["name"] == "find_chats");
	assert(translated.body["provider"].toObject()["data_collection"] == "deny");
	assert(translated.body["reasoning_effort"] == "high" && translated.body["stream"] == true);
	options.supportsReasoningEffort = false;
	options.allowDataCollection = true;
	options.returnReasoning = false;
	const auto limited = ToCompletions(original, options);
	assert(!limited.body.contains("reasoning_effort") && !limited.body.contains("provider"));
	assert(!limited.body["messages"].toArray()[2].toObject().contains("reasoning_content"));
	{
		auto input = QJsonArray{QJsonObject{{"role", "user"}, {"content", QJsonArray{
			QJsonObject{{"type", "input_image"}, {"image_url", "data:image/png;base64,AA=="}},
			QJsonObject{{"type", "input_file"}, {"filename", "file.txt"}, {"file_data", "data:text/plain;base64,aGVsbG8="}}}}}};
		auto request = QJsonObject{{"model", "m"}, {"input", input}};
		const auto result = ToCompletions(request, options);
		assert(result.error.isEmpty());
		const auto content = result.body["messages"].toArray()[0].toObject()["content"].toArray();
		assert(content[0].toObject()["image_url"].toObject()["url"] == "data:image/png;base64,AA==");
		assert(content[1].toObject()["type"] == "text" && content[1].toObject()["text"].toString().endsWith("hello"));
		input = {QJsonObject{{"role", "user"}, {"content", QJsonArray{QJsonObject{
			{"type", "input_file"}, {"filename", "file.pdf"}, {"file_data", "data:application/pdf;base64,AA=="}}}}}};
		request["input"] = input;
		assert(ToCompletions(request, options).error == "file_unsupported");
		options.supportsFiles = true;
		assert(ToCompletions(request, options).body["messages"].toArray()[0].toObject()["content"].toArray()[0].toObject()["type"] == "file");
	}
	{
		options.returnReasoning = true;
		auto stream = CompletionsStream(options);
		const auto first = QJsonObject{{"index", 0}, {"id", "call_a"}, {"type", "function"},
			{"function", QJsonObject{{"name", "find_"}, {"arguments", "{\"q\":"}}}};
		const auto second = QJsonObject{{"index", 1}, {"id", "call_b"}, {"type", "function"},
			{"function", QJsonObject{{"name", "read_messages"}, {"arguments", "{}"}}}};
		const auto bytes = Chunk({{"reasoning_content", "думаю"}})
			+ Chunk({{"content", "Привет 🌍"}, {"tool_calls", QJsonArray{first, second}}})
			+ Chunk({{"tool_calls", QJsonArray{QJsonObject{{"index", 0}, {"function", QJsonObject{{"name", "chats"}, {"arguments", "null}"}}}}}}})
			+ Chunk({}, "tool_calls") + "data: [DONE]\n\n";
		auto output = QByteArray();
		for (const auto byte : bytes) output += stream.feed(QByteArray(1, byte));
		output += stream.finish();
		assert(stream.completed() && stream.error().isEmpty());
		auto text = QString();
		auto thoughts = QString();
		auto calls = QJsonArray();
		auto reasoning = QJsonObject();
		for (const auto &event : Events(output)) {
			const auto object = event.toObject();
			if (object["type"] == "response.output_text.delta") text += object["delta"].toString();
			if (object["type"] == "response.reasoning_summary_text.delta") thoughts += object["delta"].toString();
			if (object["type"] == "response.output_item.done") {
				const auto item = object["item"].toObject();
				if (item["type"] == "function_call") calls.append(item);
				else reasoning = item;
			}
		}
		assert(text == QString::fromUtf8("Привет 🌍") && thoughts == QString::fromUtf8("думаю"));
		assert(calls.size() == 2 && calls[0].toObject()["call_id"] == "call_a");
		assert(calls[0].toObject()["name"] == "find_chats" && calls[0].toObject()["arguments"] == "{\"q\":null}");
		assert(reasoning["completions_reasoning"] == thoughts && !reasoning.contains("encrypted_content"));
		assert(output.indexOf("completions_reasoning") < output.indexOf("\"arguments\":\"{\\\"q"));
	}
	for (const auto finish : {"stop", "length", "content_filter"}) {
		auto stream = CompletionsStream();
		auto output = stream.feed(Chunk({{"content", "partial"}}, finish));
		assert(!stream.completed());
		output += stream.feed("data: [DONE]\n\n");
		assert(stream.completed() == (QByteArray(finish) == "stop"));
		if (!stream.completed()) assert(stream.error() == "response_incomplete");
	}
	{
		auto stream = CompletionsStream();
		auto output = stream.feed(Chunk({{"content", "partial"}}));
		output += stream.finish();
		assert(!stream.completed() && stream.error() == "stream_interrupted");
		assert(output.contains("stream_interrupted") && !output.contains("response.completed"));
	}
	{
		auto stream = CompletionsStream();
		auto output = stream.feed(Chunk({{"reasoning", "alternative"}}));
		output += stream.feed("data: {\"error\":{\"code\":500,\"message\":\"secret\"}}\n\n");
		assert(stream.error() == "provider_error" && !output.contains("secret"));
		assert(stream.feed("data: [DONE]\n\n").isEmpty());
	}
	{
		auto stream = CompletionsStream();
		const auto output = stream.feed("data: malformed\n\n");
		assert(stream.error() == "invalid_stream" && output.contains("invalid_stream"));
	}
	{
		auto stream = CompletionsStream();
		auto output = stream.feed(Chunk({{"tool_calls", QJsonArray{QJsonObject{
			{"index", 0}, {"id", "a"}, {"function", QJsonObject{{"name", "send_message"}, {"arguments", "{}"}}}}}}}, "tool_calls"));
		output += stream.finish();
		assert(stream.completed());
		assert(output.contains("response.output_item.done"));
	}
	{
		auto stream = CompletionsStream();
		const auto output = stream.feed(QByteArray(8 * 1024 * 1024 + 1, 'x'));
		assert(stream.error() == "response_too_large" && output.contains("response_too_large"));
	}
	{
		auto stream = CompletionsStream();
		auto output = stream.feed(Chunk({}, "stop") + "data: [DONE]");
		assert(!stream.completed());
		output += stream.finish();
		assert(stream.completed() && stream.error().isEmpty());
	}
	std::cout << "Chat Completions translation tests passed\n";
}
