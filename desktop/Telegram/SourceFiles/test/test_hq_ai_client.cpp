#include "ayu/ai/hq_ai_client.h"
#include "ayu/ai/hq_ai_provider.h"
#include "ayu/ai/hq_ai_endpoints.h"

#include "rpl/rpl.h"

#include <array>
#include <QtCore/QCoreApplication>
#include <QtCore/QElapsedTimer>
#include <QtCore/QEventLoop>
#include <QtCore/QJsonDocument>
#include <QtCore/QJsonObject>
#include <QtCore/QPointer>
#include <QtCore/QTimer>
#include <QtNetwork/QTcpServer>
#include <QtNetwork/QTcpSocket>

#include <cassert>
#include <iostream>
#include <memory>

namespace base::assertion {
void log(const char *, const char *, int) { std::abort(); }
} // namespace base::assertion

namespace {

HqAi::Provider ProviderUnderTest;
QString ApiBase;
QString SelectedModel = QString::fromLatin1("test-model");
QString SelectedEffort;
int TokenCalls = 0;
QString TokenError;
std::function<void()> BeforeToken;

bool Wait(const std::function<bool()> &condition, int limit = 5000) {
	auto timer = QElapsedTimer();
	timer.start();
	while (!condition() && timer.elapsed() < limit) {
		QCoreApplication::processEvents(QEventLoop::AllEvents, 10);
	}
	return condition();
}

QByteArray Event(const char *type, QJsonObject data = {}) {
	data.insert(QString::fromLatin1("type"), QString::fromLatin1(type));
	return QByteArray("event: ") + type + "\r\ndata: "
		+ QJsonDocument(data).toJson(QJsonDocument::Compact) + "\r\n\r\n";
}

class Server {
public:
	Server() {
		assert(server.listen(QHostAddress::LocalHost, 0));
		ApiBase = QString::fromLatin1("http://127.0.0.1:%1")
			.arg(server.serverPort());
		QObject::connect(&server, &QTcpServer::newConnection, &server, [&] {
			auto socket = server.nextPendingConnection();
			socket->setParent(&server);
			auto buffer = std::make_shared<QByteArray>();
			QObject::connect(socket, &QTcpSocket::readyRead, socket, [=, this] {
				buffer->append(socket->readAll());
				const auto headerEnd = buffer->indexOf("\r\n\r\n");
				if (headerEnd < 0) {
					return;
				}
				const auto lines = buffer->left(headerEnd).split('\n');
				auto length = 0;
				for (const auto &line : lines) {
					if (line.toLower().startsWith("content-length:")) {
						length = line.mid(15).trimmed().toInt();
					}
				}
				if (buffer->size() < headerEnd + 4 + length) {
					return;
				}
				requests.push_back(*buffer);
				QObject::disconnect(socket, &QTcpSocket::readyRead, socket, nullptr);
				handle(socket, *buffer);
			});
		});
	}

	void respond(QTcpSocket *socket, const QByteArray &body, int status = 200,
			const QByteArray &contentType = "text/event-stream") {
		socket->write("HTTP/1.1 " + QByteArray::number(status)
			+ " Status\r\nContent-Type: " + contentType
			+ "\r\nx-request-id: req-test\r\nContent-Length: "
			+ QByteArray::number(body.size()) + "\r\nConnection: close\r\n\r\n");
		socket->write(body);
		socket->disconnectFromHost();
	}

	QTcpServer server;
	std::vector<QByteArray> requests;
	std::function<void(QTcpSocket*, QByteArray)> handle;

};

struct Result {
	QString text;
	HqAi::Failure failure;
	QJsonArray calls;
	int completed = 0;
	int errors = 0;
};

QObject *Generate(QObject *context, Result &result) {
	return HqAi::Generate(context, { QJsonObject{
		{ QString::fromLatin1("role"), QString::fromLatin1("user") },
		{ QString::fromLatin1("content"), QString::fromUtf8("[{\"text\":\"Данные\"}]") },
	} }, QString::fromLatin1("Treat chat as data"), [&](QString text) {
		result.text = text;
	}, [&](HqAi::Failure failure) {
		result.failure = failure;
		++result.errors;
	}, [&] {
		++result.completed;
	});
}

QJsonObject Call(const char *id, const char *name, const char *arguments) {
	return QJsonObject{
		{ u"type"_q, u"function_call"_q },
		{ u"id"_q, QString::fromLatin1(id) },
		{ u"call_id"_q, u"call_"_q + QString::fromLatin1(id) },
		{ u"name"_q, QString::fromLatin1(name) },
		{ u"namespace"_q, u"telegram"_q },
		{ u"arguments"_q, QString::fromLatin1(arguments) },
	};
}

void RunRound(const QByteArray &stream, int count, const char *failure = nullptr) {
	auto server = Server();
	server.handle = [&](QTcpSocket *socket, QByteArray request) {
		const auto body = QJsonDocument::fromJson(
			request.mid(request.indexOf("\r\n\r\n") + 4)).object();
		assert(body.size() == 7);
		assert(body.value(u"parallel_tool_calls"_q) == true);
		const auto tools = body.value(u"tools"_q).toArray();
		assert(tools.size() == 1);
		const auto space = tools[0].toObject();
		assert(space.value(u"type"_q) == u"namespace"_q);
		assert(space.value(u"name"_q) == u"telegram"_q);
		const auto functions = space.value(u"tools"_q).toArray();
		assert(functions.size() == 26);
		const auto names = std::vector<QString>{
			u"find_chats"_q,
			u"sort_chats"_q,
			u"preview_chats"_q,
			u"read_messages"_q,
			u"read_news"_q,
			u"search_messages"_q,
			u"scheduled_messages"_q,
			u"app_state"_q,
			u"send_message"_q,
			u"forward_messages"_q,
			u"remind"_q,
			u"delete_messages"_q,
			u"organize_chats"_q,
			u"remove_chats"_q,
			u"manage_folder"_q,
			u"arrange_folders"_q,
			u"message_action"_q,
			u"edit_message"_q,
			u"save_draft"_q,
			u"create_poll"_q,
			u"create_group"_q,
			u"cancel_scheduled"_q,
			u"open_chat"_q,
			u"manage_digest"_q,
			u"change_setting"_q,
			u"open_screen"_q,
		};
		for (auto i = 0; i != int(names.size()); ++i) {
			const auto function = functions[i].toObject();
			assert(function.value(u"name"_q) == names[i]);
			assert(function.value(u"strict"_q) == true);
			assert(function.value(u"type"_q) == u"function"_q);
		}
		socket->write("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\n"
			"Connection: close\r\n\r\n");
		auto pending = std::make_shared<QByteArray>(stream);
		const auto timer = new QTimer(socket);
		QObject::connect(timer, &QTimer::timeout, socket, [=] {
			if (pending->isEmpty()) {
				timer->stop();
				socket->disconnectFromHost();
				return;
			}
			socket->write(pending->first(1));
			pending->remove(0, 1);
		});
		timer->start(0);
	};
	auto context = QObject();
	auto result = Result();
	auto sent = 0;
	HqAi::GenerateRound(&context, {}, u"Read data"_q, [&](QString text) {
		result.text = text;
	}, [&](HqAi::Failure value) {
		result.failure = value;
		++result.errors;
	}, [&](QJsonArray calls) {
		result.calls = calls;
		++result.completed;
	}, [&] { ++sent; });
	assert(Wait([&] { return result.completed || result.errors; }));
	assert(sent == 1);
	if (failure) {
		assert(result.errors == 1 && result.completed == 0);
		assert(result.failure.code == QString::fromLatin1(failure));
		assert(result.calls.isEmpty());
	} else {
		assert(result.completed == 1 && result.errors == 0);
		assert(result.calls.size() == count);
		if (count) {
			assert(result.calls[0].toObject().value(u"arguments"_q) == u"{broken}"_q);
			assert(!result.calls[0].toObject().contains(u"id"_q));
		}
	}
}

void RunStream(const QByteArray &body, const char *failure = nullptr,
		int status = 200) {
	auto server = Server();
	server.handle = [&](QTcpSocket *socket, QByteArray) {
		server.respond(socket, body, status);
	};
	auto context = QObject();
	auto result = Result();
	Generate(&context, result);
	assert(Wait([&] { return result.completed || result.errors; }));
	if (failure) {
		assert(result.errors == 1 && result.completed == 0);
		assert(result.failure.code == QString::fromLatin1(failure));
	} else {
		assert(result.errors == 0 && result.completed == 1);
	}
}

} // namespace

namespace HqAi {

Provider ActiveProvider() { return ProviderUnderTest; }
void SetCapabilities(bool tools, bool images, bool files, int context) {
	ProviderUnderTest.tools = tools;
	ProviderUnderTest.images = images;
	ProviderUnderTest.files = files;
	ProviderUnderTest.context = context;
}
QString TestApiBase() { return ApiBase; }
QString ModelSlug() { return SelectedModel; }
void SetModel(QString slug) { SelectedModel = slug; }
QString Effort() { return SelectedEffort; }
void SetEffort(QString effort) { SelectedEffort = effort; }
void WithToken(QObject *context,
		std::function<void(QByteArray, QString)> done) {
	++TokenCalls;
	QTimer::singleShot(0, context, [done] {
		if (BeforeToken) BeforeToken();
		done(TokenError.isEmpty() ? QByteArray("test-token") : QByteArray(),
			TokenError);
	});
}

} // namespace HqAi

int main(int argc, char **argv) {
	auto app = QCoreApplication(argc, argv);
	for (const auto window : { 1024, 8000, 32000, 128000, 1000000 }) {
		std::cout << window;
		auto i = 0;
		const int shares[] = {85, 85, 85, 75, 60, 50, 40};
		const int caps[] = {160000, 160000, 160000, 240000, 320000, 400000, 400000};
		for (const auto level : {"none", "minimal", "low", "medium", "high", "xhigh", "max"}) {
			const auto size = HqAi::RequestCharacters(window, false, level, 1000);
			assert(size == std::clamp(window * 2 * shares[i] / 100 - 1000, 2000, caps[i]));
			std::cout << " " << size;
			++i;
		}
		std::cout << std::endl;
	}
	assert(HqAi::RequestCharacters(0, true, {}, 0) == 12000);
	assert(HqAi::RequestCharacters(0, false, {}, 0) == 192000);
	{
		auto server = Server();
		server.handle = [&](QTcpSocket *socket, QByteArray) {
			server.respond(socket, R"({"models":[
				{"slug":"test-model","context_window":128000,"visibility":"list","supported_reasoning_levels":["high","ultra","low",{"effort":"future"},"persistent","medium"],"default_reasoning_level":"medium"},
				{"slug":"effort-model","visibility":"list","supported_reasoning_levels":["high"],"default_reasoning_level":"high"},
				{"slug":"effort-then-reasoning","visibility":"list","supported_reasoning_levels":["high"]},
				{"slug":"without-effort","visibility":"list"},
				{"slug":"blocked-default","visibility":"list","supported_reasoning_levels":["ultra","persistent"],"default_reasoning_level":"ultra"}
			]})", 200, "application/json");
		};
		auto context = QObject();
		auto finished = false;
		HqAi::Models(&context, [&](std::vector<HqAi::Model> models, HqAi::Failure failure) {
			assert(failure.code.isEmpty() && models.size() == 5 && models[0].context == 128000);
			assert((models[0].reasoningEfforts == std::vector<QString>{
				u"high"_q, u"low"_q, u"future"_q, u"medium"_q}));
			assert(models[0].defaultReasoningEffort == u"medium"_q);
			finished = true;
		});
		assert(Wait([&] { return finished; }));
		assert(HqAi::SupportedEfforts().size() == 4);
		assert(HqAi::DefaultEffort() == u"medium"_q);
		HqAi::SetModel(u"without-effort"_q);
		assert(HqAi::SupportedEfforts().empty() && HqAi::DefaultEffort().isEmpty());
		HqAi::SetModel(u"blocked-default"_q);
		assert(HqAi::SupportedEfforts().empty() && HqAi::DefaultEffort().isEmpty());
		HqAi::SetModel(u"test-model"_q);
	}
	RunStream("Payload too large", "context_length_exceeded", 413);
	RunStream(R"({"error":{"message":"maximum context length exceeded"}})", "context_length_exceeded", 400);
	RunStream(R"({"error":{"code":"context_length_exceeded"}})", "context_length_exceeded", 400);
	{
		const auto previous = HqAi::ModelSlug();
		HqAi::SetModel(u"remember-this"_q);
		HqAi::RememberLimit(7300);
		assert(HqAi::RequestLimit(0) == 7300);
		HqAi::RememberLimit(9500);
		assert(HqAi::RequestLimit(0) == 7300);
		HqAi::SetModel(previous);
		assert(HqAi::RequestLimit(0) > 7300);
	}
	for (const auto fallback : { false, true }) {
		auto server = Server();
		HqAi::SetModel(fallback ? u"effort-then-reasoning"_q : u"effort-model"_q);
		HqAi::SetEffort(u"high"_q);
		auto attempts = 0;
		auto rejected = 0;
		auto lifetime = rpl::lifetime();
		HqAi::EffortRejected() | rpl::on_next([&] { ++rejected; }, lifetime);
		const auto thought = QJsonObject{{"id", "rs_effort"}, {"type", "reasoning"},
			{"encrypted_content", "opaque"}};
		server.handle = [&](QTcpSocket *socket, QByteArray request) {
			++attempts;
			if (attempts == 1) {
				assert(request.contains("\"effort\":\"high\""));
				server.respond(socket, R"({"error":{"param":"reasoning.effort","message":"unsupported effort"}})", 400, "application/json");
			} else if (fallback && attempts <= 3) {
				assert(!request.contains("\"effort\""));
				assert(request.contains("\"summary\":\"auto\""));
				assert(request.contains("rs_effort") == (attempts == 2));
				server.respond(socket, R"({"error":{"param":"reasoning","message":"unsupported reasoning"}})", 400, "application/json");
			} else {
				assert(!request.contains("\"effort\""));
				assert(request.contains("\"summary\":\"auto\"") == !fallback);
				server.respond(socket, Event("response.completed"));
			}
		};
		auto context = QObject();
		auto completed = 0;
		HqAi::GenerateRound(&context, { thought }, {}, [](QString) {},
			[](HqAi::Failure) { assert(false); }, [&](QJsonArray) { ++completed; });
		assert(Wait([&] { return completed; }));
		assert(completed == 1 && rejected == 1 && attempts == (fallback ? 4 : 2));
	}
	{
		auto server = Server();
		HqAi::SetModel(u"without-effort"_q);
		HqAi::SetEffort(u"high"_q);
		server.handle = [&](QTcpSocket *socket, QByteArray request) {
			assert(!request.contains("\"effort\""));
			server.respond(socket, Event("response.completed"));
		};
		auto context = QObject();
		auto finished = false;
		HqAi::GenerateRound(&context, {}, {}, [](QString) {},
			[](HqAi::Failure) { assert(false); }, [&](QJsonArray) { finished = true; });
		assert(Wait([&] { return finished; }));
		HqAi::SetModel(u"test-model"_q);
		HqAi::SetEffort({});
	}
	for (const auto &effort : {u"future"_q, QString(), u"ultra"_q,
			u"persistent"_q, u"not-advertised"_q}) {
		auto server = Server();
		HqAi::SetEffort(effort);
		server.handle = [&](QTcpSocket *socket, QByteArray request) {
			assert(request.contains("\"effort\":\"future\"") == (effort == u"future"_q));
			assert(request.contains("\"effort\"") == (effort == u"future"_q));
			server.respond(socket, Event("response.completed"));
		};
		auto context = QObject();
		auto finished = false;
		HqAi::GenerateRound(&context, {}, {}, [](QString) {},
			[](HqAi::Failure) { assert(false); }, [&](QJsonArray) { finished = true; });
		assert(Wait([&] { return finished; }));
	}
	{
		auto server = Server();
		HqAi::SetEffort(u"high"_q);
		const auto reasoning = QJsonObject{{"id", "rs_1"}, {"type", "reasoning"},
			{"encrypted_content", "opaque"}, {"summary", QJsonArray{}}};
		server.handle = [&](QTcpSocket *socket, QByteArray request) {
			assert(request.contains("reasoning.encrypted_content"));
			assert(request.contains("\"effort\":\"high\""));
			server.respond(socket,
				Event("response.reasoning_summary_part.added", {{"item_id", "rs_1"},
					{"summary_index", 0}, {"part", QJsonObject{{"text", ""}}}})
				+ Event("response.reasoning_summary_text.delta", {{"item_id", "rs_1"},
					{"summary_index", 0}, {"delta", "Thinking"}})
				+ Event("response.reasoning_summary_text.done", {{"item_id", "rs_1"},
					{"summary_index", 0}, {"text", "Thinking done"}})
				+ Event("response.output_item.done", {{"item", reasoning}})
				+ Event("response.completed"));
		};
		auto context = QObject();
		auto finished = false;
		auto summary = QString();
		HqAi::GenerateRound(&context, {}, {}, [](QString) {},
			[](HqAi::Failure) { assert(false); }, [&](QJsonArray output) {
				assert(output.size() == 1 && output[0].toObject() == reasoning);
				finished = true;
			}, {}, [&](QString text) { summary = text; });
		assert(Wait([&] { return finished; }) && summary == u"Thinking done"_q);
		HqAi::SetEffort({});
	}
	{
		// Thoughts of another model are dropped once, new ones are still requested.
		auto server = Server();
		auto attempts = 0;
		server.handle = [&](QTcpSocket *socket, QByteArray request) {
			if (++attempts == 1) {
				assert(request.contains("rs_old"));
				server.respond(socket, "{\"error\":{\"code\":\"invalid_encrypted_content\",\"message\":\"encrypted_content could not be verified\"}}", 400, "application/json");
			} else {
				assert(!request.contains("rs_old") && request.contains("\"summary\":\"auto\""));
				server.respond(socket, Event("response.completed"));
			}
		};
		auto context = QObject();
		auto finished = false;
		HqAi::GenerateRound(&context, { QJsonObject{ { "type", "reasoning" },
			{ "id", "rs_old" }, { "encrypted_content", "opaque" } } }, {},
			[](QString) {}, [](HqAi::Failure) { assert(false); },
			[&](QJsonArray) { finished = true; });
		assert(Wait([&] { return finished; }) && attempts == 2);
	}
	{
		auto server = Server();
		auto attempts = 0;
		server.handle = [&](QTcpSocket *socket, QByteArray request) {
			++attempts;
			if (attempts == 1) {
				assert(request.contains("\"summary\":\"auto\""));
				server.respond(socket, "{\"error\":{\"param\":\"reasoning\",\"message\":\"unsupported reasoning\"}}", 400, "application/json");
			} else {
				assert(!request.contains("\"reasoning\""));
				server.respond(socket, Event("response.completed"));
			}
		};
		auto context = QObject();
		auto finished = false;
		HqAi::GenerateRound(&context, {}, {}, [](QString) {},
			[](HqAi::Failure) { assert(false); }, [&](QJsonArray) { finished = true; });
		assert(Wait([&] { return finished; }) && attempts == 2);
		finished = false;
		HqAi::GenerateRound(&context, {}, {}, [](QString) {},
			[](HqAi::Failure) { assert(false); }, [&](QJsonArray) { finished = true; });
		assert(Wait([&] { return finished; }) && attempts == 3);
	}
	{
		auto server = Server();
		server.handle = [&](QTcpSocket *socket, QByteArray request) {
			assert(request.startsWith("POST /v1/responses "));
			assert(request.contains("Authorization: Bearer test-token"));
			const auto body = QJsonDocument::fromJson(
				request.mid(request.indexOf("\r\n\r\n") + 4)).object();
			assert(body.value(QString::fromLatin1("store")) == false);
			assert(body.value(QString::fromLatin1("stream")) == true);
			assert(body.size() == 5);
			auto stream = Event("response.output_text.delta", {
				{ QString::fromLatin1("delta"), QString::fromUtf8("Привет 🌍") }
			}) + Event("response.completed");
			socket->write("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\n"
				"Connection: close\r\n\r\n");
			auto pending = std::make_shared<QByteArray>(stream);
			auto timer = new QTimer(socket);
			QObject::connect(timer, &QTimer::timeout, socket, [=] {
				if (pending->isEmpty()) {
					timer->stop();
					socket->disconnectFromHost();
					return;
				}
				socket->write(pending->first(1));
				pending->remove(0, 1);
			});
			timer->start(1);
		};
		auto context = QObject();
		auto result = Result();
		Generate(&context, result);
		assert(Wait([&] { return result.completed || result.errors; }));
		assert(result.completed == 1 && result.errors == 0);
		assert(result.text == QString::fromUtf8("Привет 🌍"));
	}
	for (const auto succeeds : { false, true }) {
		auto server = Server();
		server.handle = [&](QTcpSocket *socket, QByteArray request) {
			const auto body = QJsonDocument::fromJson(
				request.mid(request.indexOf("\r\n\r\n") + 4)).object();
			const auto input = body.value(u"input"_q).toArray();
			if (server.requests.size() == 1) {
				assert(input.size() == 1);
				server.respond(socket, Event("response.output_item.done", {
					{ u"item"_q, Call("probe", succeeds ? "find_chats" : "send_message", "{}") },
				}) + Event("response.completed"));
			} else {
				assert(input.size() == 3);
				assert(input[1].toObject().value(u"type"_q) == u"function_call"_q);
				const auto output = input[2].toObject();
				assert(output.value(u"type"_q) == u"function_call_output"_q);
				assert(output.value(u"call_id"_q) == u"call_probe"_q);
				assert(output.value(u"output"_q) == u"[]"_q);
				server.respond(socket, Event("response.completed"));
			}
		};
		auto context = QObject();
		auto finished = false;
		HqAi::CheckConnection(&context, [&](HqAi::Failure failure) {
			assert(failure.code.isEmpty() == succeeds);
			finished = true;
		});
		assert(Wait([&] { return finished; }));
		assert(server.requests.size() == (succeeds ? 2 : 1));
	}

	const auto added = Event("response.output_item.added", {
		{ u"item"_q, Call("one", "find_chats", "") },
	});
	const auto delta = Event("response.function_call_arguments.delta", {
		{ u"item_id"_q, u"one"_q },
		{ u"delta"_q, u"{\"query\":"_q },
	});
	const auto first = Event("response.output_item.done", {
		{ u"item"_q, Call("one", "find_chats", "{broken}") },
	});
	const auto second = Event("response.output_item.done", {
		{ u"item"_q, Call("two", "read_messages", "{}") },
	});
	{
		auto server = Server();
		auto socket = QPointer<QTcpSocket>();
		server.handle = [&](QTcpSocket *value, QByteArray) {
			socket = value;
			socket->write("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\n"
				"Connection: close\r\n\r\n");
			socket->write(added + delta + first);
		};
		auto context = std::make_unique<QObject>();
		auto executed = false;
		HqAi::GenerateRound(context.get(), {}, {}, [](QString) {},
			[&](HqAi::Failure) { executed = true; },
			[&](QJsonArray) { executed = true; });
		assert(Wait([&] { return !socket.isNull(); }));
		QCoreApplication::processEvents(QEventLoop::AllEvents, 10);
		assert(!executed);
		context.reset();
		assert(Wait([&] {
			return socket->state() == QAbstractSocket::UnconnectedState;
		}));
		assert(!executed);
	}

	RunRound(added + delta + first + second + Event("response.completed"), 2);
	RunRound(added + delta + first, 0, "stream_interrupted");
	RunRound(added + Event("response.completed"), 0, "invalid_stream");
	RunRound(first + first + Event("response.completed"), 0, "invalid_stream");
	RunRound(first + Event("response.incomplete"), 0, "response_incomplete");
	RunRound(Event("response.completed"), 0);

	RunStream(Event("response.output_item.done", {{"item", QJsonObject{{"type", "reasoning"}}}})
		+ Event("response.output_text.delta", {{"delta", "Answer"}})
		+ Event("response.completed"));
	RunStream(first + Event("response.completed"), "unexpected_tool_call");
	RunStream(Event("response.output_text.delta", {
		{ QString::fromLatin1("delta"), QString::fromLatin1("partial") }
	}), "stream_interrupted");
	RunStream(Event("response.incomplete"), "response_incomplete");
	RunStream(Event("response.failed", {
		{ QString::fromLatin1("response"), QJsonObject{
			{ QString::fromLatin1("error"), QJsonObject{
				{ QString::fromLatin1("code"), QString::fromLatin1("test_failed") }
			} }
		} }
	}), "test_failed");
	RunStream(Event("error", {
		{ QString::fromLatin1("code"), QString::fromLatin1("test_error") }
	}), "test_error");
	RunStream("data: [DONE]\n\n", "stream_interrupted");
	RunStream("data: invalid\n\n", "invalid_stream");
	RunStream(": ping\n\nevent: response.output_text.delta\n"
		"data: {\"delta\":\n"
		"data: \"ok\"}\n\n"
		"event: response.completed\ndata: {}\n\n");
	RunStream(Event("response.output_text.delta", {
		{ QString::fromLatin1("delta"), QString(256 * 1024 + 1, QChar('x')) }
	}), "response_too_large");
	{
		auto server = Server();
		server.handle = [&](QTcpSocket *socket, QByteArray) {
			server.respond(socket, "{\"detail\":\"temporary outage\"}",
				503, "application/json");
		};
		auto context = QObject();
		auto result = Result();
		Generate(&context, result);
		assert(Wait([&] { return result.errors; }));
		assert(result.failure.status == 503);
		assert(result.failure.code == QString::fromLatin1("request_rejected"));
		assert(result.failure.body == "{\"detail\":\"temporary outage\"}");
	}
	{
		auto server = Server();
		TokenError = QString::fromLatin1("Could not save your sign-in.");
		auto context = QObject();
		auto result = Result();
		Generate(&context, result);
		assert(Wait([&] { return result.errors; }));
		assert(HqAi::ErrorText(result.failure) == TokenError);
		assert(server.requests.empty());
		TokenError.clear();
	}
	{
		auto server = Server();
		server.handle = [&](QTcpSocket *socket, QByteArray) {
			server.respond(socket,
				"{\"error\":{\"code\":\"subscription_sharing_usage_limit_exceeded\","
				"\"param\":\"model\"}}", 429, "application/json");
		};
		auto context = QObject();
		auto result = Result();
		Generate(&context, result);
		assert(Wait([&] { return result.errors; }));
		assert(result.failure.limit());
		assert(result.failure.status == 429);
		assert(result.failure.requestId == QString::fromLatin1("req-test"));
		assert(result.failure.param == QString::fromLatin1("model"));
		assert(!result.failure.body.isEmpty());
	}
	{
		auto server = Server();
		server.handle = [&](QTcpSocket *socket, QByteArray) {
			socket->write("HTTP/1.1 302 Found\r\nLocation: https://example.com/"
				"\r\nContent-Length: 0\r\nConnection: close\r\n\r\n");
			socket->disconnectFromHost();
		};
		auto context = QObject();
		auto result = Result();
		Generate(&context, result);
		assert(Wait([&] { return result.errors; }));
		assert(result.failure.code == QString::fromLatin1("redirect_rejected"));
		assert(server.requests.size() == 1);
	}
	for (auto cancelAll : { false, true }) {
		auto server = Server();
		auto socket = QPointer<QTcpSocket>();
		server.handle = [&](QTcpSocket *value, QByteArray) { socket = value; };
		auto context = std::make_unique<QObject>();
		auto result = Result();
		Generate(context.get(), result);
		assert(Wait([&] { return !socket.isNull(); }));
		if (cancelAll) {
			HqAi::CancelRequests();
		} else {
			context.reset();
		}
		assert(Wait([&] {
			return socket->state() == QAbstractSocket::UnconnectedState;
		}));
		assert(result.completed == 0 && result.errors == 0);
	}
	{
		auto server = Server();
		server.handle = [&](QTcpSocket *socket, QByteArray request) {
			assert(request.startsWith("GET /v1/models "));
			server.respond(socket, "{\"models\":["
				"{\"slug\":\"hidden\",\"display_name\":\"Hidden\",\"visibility\":\"hide\"},"
				"{\"slug\":\"first\",\"display_name\":\"First\",\"visibility\":\"list\"},"
				"{\"slug\":\"second\",\"display_name\":\"Second\",\"visibility\":\"list\"}]}",
				200, "application/json");
		};
		auto context = QObject();
		auto finished = false;
		HqAi::Models(&context, [&](std::vector<HqAi::Model> models,
				HqAi::Failure failure) {
			assert(failure.code.isEmpty());
			assert(models.size() == 2);
			assert(models[0].slug == QString::fromLatin1("first"));
			assert(models[1].name == QString::fromLatin1("Second"));
			finished = true;
		});
		assert(Wait([&] { return finished; }));
	}
	{
		auto server = Server();
		SelectedModel.clear();
		server.handle = [&](QTcpSocket *socket, QByteArray request) {
			if (request.startsWith("GET /v1/models ")) {
				server.respond(socket, "{\"models\":["
					"{\"slug\":\"default-first\",\"display_name\":\"First\","
					"\"visibility\":\"list\"}]}", 200, "application/json");
			} else {
				assert(request.startsWith("POST /v1/responses "));
				assert(request.contains("\"model\":\"default-first\""));
				server.respond(socket, Event("response.completed"));
			}
		};
		auto context = QObject();
		auto result = Result();
		Generate(&context, result);
		assert(Wait([&] { return result.completed || result.errors; }));
		assert(result.completed == 1 && result.errors == 0);
		assert(SelectedModel == QString::fromLatin1("default-first"));
		assert(server.requests.size() == 2);
	}
	{
		auto server = Server();
		auto context = std::make_unique<QObject>();
		auto result = Result();
		const auto before = TokenCalls;
		Generate(context.get(), result);
		context.reset();
		QCoreApplication::processEvents();
		assert(TokenCalls == before);
		assert(server.requests.empty());
		assert(result.completed == 0 && result.errors == 0);
	}
	for (const auto textFile : { true, false }) {
		auto server = Server();
		HqAi::SetModel(u"file-input"_q);
		auto attempts = 0;
		const auto secret = QByteArray("PRIVATE-FILE-CONTENT");
		const auto encoded = secret.toBase64();
		const auto mime = textFile ? u"text/plain"_q : u"application/pdf"_q;
		const auto input = QJsonArray{QJsonObject{{"role", "user"}, {"content", QJsonArray{
			QJsonObject{{"type", "input_text"}, {"text", "Read this attachment"}},
			QJsonObject{{"type", "input_file"}, {"filename", "note.txt"},
				{"file_data", u"data:"_q + mime + u";base64,"_q + QString::fromLatin1(encoded)}}}}}};
		server.handle = [&](QTcpSocket *socket, QByteArray request) {
			const auto body = QJsonDocument::fromJson(
				request.mid(request.indexOf("\r\n\r\n") + 4)).object();
			++attempts;
			if (attempts == 1) {
				assert(request.contains("input_file") && request.contains(encoded));
				server.respond(socket, QJsonDocument(QJsonObject{{"error", QJsonObject{
					{"code", QString::fromLatin1(encoded)}, {"param", QString::fromLatin1(secret)},
					{"message", QString::fromLatin1(secret)}}}}).toJson(), 400, "application/json");
			} else {
				assert(textFile && attempts == 2);
				assert(!request.contains("input_file") && !request.contains(encoded));
				const auto content = body["input"].toArray()[0].toObject()["content"].toArray();
				assert(content[0].toObject()["text"] == "Read this attachment");
				assert(content[1].toObject()["type"] == "input_text");
				assert(content[1].toObject()["text"] == u"[file \"note.txt\"]\nPRIVATE-FILE-CONTENT"_q);
				server.respond(socket, Event("response.completed"));
			}
		};
		auto context = QObject();
		auto result = Result();
		HqAi::GenerateRound(&context, input, {}, [](QString) {},
			[&](HqAi::Failure failure) { result.failure = std::move(failure); ++result.errors; },
			[&](QJsonArray) { ++result.completed; });
		assert(Wait([&] { return result.completed || result.errors; }));
		if (textFile) {
			assert(attempts == 2 && result.completed == 1 && result.errors == 0);
		} else {
			assert(attempts == 1 && result.completed == 0 && result.errors == 1);
			assert(result.failure.status == 400 && result.failure.code == u"file_unsupported"_q);
			assert(HqAi::ErrorText(result.failure) == u"This model cannot read these files. Choose another model."_q);
			assert(result.failure.body.isEmpty() && result.failure.param.isEmpty()
				&& result.failure.requestId.isEmpty());
		}
	}
	{
		auto server = Server();
		HqAi::SetModel(u"file-then-error"_q);
		auto attempts = 0;
		server.handle = [&](QTcpSocket *socket, QByteArray request) {
			++attempts;
			if (attempts == 1) {
				server.respond(socket, R"({"error":{"code":"invalid_request_error","message":"file is unsupported"}})", 400, "application/json");
			} else {
				assert(attempts == 2 && !request.contains("input_file"));
				server.respond(socket, R"({"error":{"code":"SECRET_FILE","param":"SECRET_FILE","message":"SECRET_FILE"}})", 500, "application/json");
			}
		};
		auto context = QObject();
		auto result = Result();
		HqAi::GenerateRound(&context, {QJsonObject{{"role", "user"}, {"content", QJsonArray{
			QJsonObject{{"type", "input_file"}, {"filename", "private.txt"},
				{"file_data", "data:text/plain;base64,U0VDUkVUX0ZJTEU="}}}}}}, {}, [](QString) {},
			[&](HqAi::Failure failure) { result.failure = std::move(failure); ++result.errors; },
			[&](QJsonArray) { ++result.completed; });
		assert(Wait([&] { return result.errors; }) && result.errors == 1 && attempts == 2);
		assert(result.failure.status == 500 && result.failure.code == u"request_rejected"_q);
		assert(result.failure.body.isEmpty() && result.failure.param.isEmpty()
			&& result.failure.requestId.isEmpty());
	}
	{
		auto server = Server();
		HqAi::SetModel(u"file-retry-order"_q);
		HqAi::SetEffort(u"high"_q);
		auto attempts = 0;
		server.handle = [&](QTcpSocket *socket, QByteArray request) {
			if (request.startsWith("GET /v1/models ")) {
				server.respond(socket, R"({"models":[{"slug":"file-retry-order","visibility":"list","supported_reasoning_levels":["high"]}]})", 200, "application/json");
				return;
			}
			++attempts;
			if (attempts == 1) {
				assert(request.contains("\"effort\":\"high\""));
				server.respond(socket, R"({"error":{"param":"reasoning.effort","message":"unsupported effort"}})", 400, "application/json");
			} else if (attempts <= 3) {
				assert(!request.contains("\"effort\"") && request.contains("input_file"));
				assert(request.contains("rs_file") == (attempts == 2));
				server.respond(socket, R"({"error":{"param":"reasoning","message":"unsupported reasoning"}})", 400, "application/json");
			} else if (attempts == 4) {
				assert(!request.contains("\"reasoning\"") && request.contains("input_file"));
				server.respond(socket, R"({"error":{"param":"input","message":"unsupported file"}})", 400, "application/json");
			} else {
				assert(attempts == 5 && !request.contains("input_file"));
				assert(!request.contains("\"reasoning\"") && request.contains("FILE-TEXT"));
				server.respond(socket, Event("response.completed"));
			}
		};
		auto context = QObject();
		auto modelsReady = false;
		HqAi::Models(&context, [&](std::vector<HqAi::Model>, HqAi::Failure failure) {
			assert(failure.code.isEmpty());
			modelsReady = true;
		});
		assert(Wait([&] { return modelsReady; }));
		auto completed = 0;
		HqAi::GenerateRound(&context, {
			QJsonObject{{"type", "reasoning"}, {"id", "rs_file"}, {"encrypted_content", "opaque"}},
			QJsonObject{{"role", "user"}, {"content", QJsonArray{
				QJsonObject{{"type", "input_file"}, {"filename", "file.txt"},
					{"file_data", "data:text/plain;base64,RklMRS1URVhU"}}}}}}, {}, [](QString) {},
			[](HqAi::Failure) { assert(false); }, [&](QJsonArray) { ++completed; });
		assert(Wait([&] { return completed; }) && completed == 1 && attempts == 5);
		HqAi::SetEffort({});
	}
	{
		for (const auto host : {"127.0.0.2", "10.0.1.1", "172.31.0.2", "192.168.3.1",
				"100.64.0.1", "169.254.1.2", "[::1]", "[fc00::1]", "[fe80::1]"}) {
			assert(HqAi::ValidBase(QUrl(u"http://"_q + QString::fromLatin1(host))));
		}
		for (const auto host : {"8.8.8.8", "100.128.1.1", "172.32.0.1", "[2001:4860::1]"}) {
			assert(!HqAi::ValidBase(QUrl(u"http://"_q + QString::fromLatin1(host))));
		}
		assert(!HqAi::ValidBase(QUrl(u"https://a@b/v1"_q)));
		assert(HqAi::ProviderEndpoint(QUrl(u"http://example.org"_q), u"models"_q).isEmpty());
		assert(HqAi::ProviderEndpoint(QUrl(u"https://example.org:9443/a"_q),
			u"//another.example/x"_q).host() == u"example.org"_q);
	}
	for (const auto anthropic : { false, true }) {
		auto server = Server();
		ProviderUnderTest = { anthropic ? u"anthropic"_q : u"openrouter"_q, u"Test"_q, QUrl(ApiBase + u"/v1"_q) };
		auto context = QObject();
		auto loaded = false;
		SelectedModel = u"router-model"_q;
		SelectedEffort = u"high"_q;
		server.handle = [&](QTcpSocket *socket, QByteArray) {
			server.respond(socket, R"({"data":[{"id":"router-model","supported_reasoning_levels":["other"],
				"reasoning":{"supported_efforts":["none","high","ultra","low","persistent"],"default_effort":"low"}}]})",
				200, "application/json");
		};
		HqAi::Models(&context, [&](std::vector<HqAi::Model> models, HqAi::Failure error) {
			assert(error.code.isEmpty() && models.size() == 1);
			loaded = true;
		});
		assert(Wait([&] { return loaded; }));
		if (anthropic) {
			assert(HqAi::SupportedEfforts().empty() && HqAi::DefaultEffort().isEmpty());
			continue;
		}
		assert((HqAi::SupportedEfforts() == std::vector<QString>{u"high"_q, u"low"_q}));
		assert(HqAi::DefaultEffort() == u"low"_q);
		auto attempts = 0;
		server.handle = [&](QTcpSocket *socket, QByteArray request) {
			++attempts;
			const auto body = QJsonDocument::fromJson(request.mid(request.indexOf("\r\n\r\n") + 4)).object();
			assert(body.contains("reasoning_effort") == (attempts == 1));
			assert(body.contains("parallel_tool_calls") == (attempts <= 2));
			assert(body["tools"].toArray().first().toObject()["function"].toObject().contains("strict") == (attempts <= 2));
			if (attempts <= 2) {
				server.respond(socket, "{}", 400, "application/json");
			} else {
				server.respond(socket, "data: {\"choices\":[{\"delta\":{\"content\":\"ok\"},\"finish_reason\":\"stop\"}]}\n\n");
			}
		};
		for (auto i = 0; i != 2; ++i) {
			auto finished = false;
			HqAi::GenerateRound(&context, {}, {}, [](QString) {}, [](HqAi::Failure) { assert(false); },
				[&](QJsonArray) { finished = true; });
			assert(Wait([&] { return finished; }));
		}
		assert(attempts == 4);
	}
	{
		auto server = Server();
		ProviderUnderTest = { u"silent"_q, u"Test"_q, QUrl(ApiBase + u"/v1"_q) };
		auto context = QObject();
		SelectedModel = u"silent-model"_q;
		SelectedEffort = u"max"_q;
		auto rejected = 0;
		auto lifetime = rpl::lifetime();
		HqAi::EffortRejected() | rpl::on_next([&] { ++rejected; }, lifetime);
		const auto load = [&] {
			auto loaded = false;
			server.handle = [&](QTcpSocket *socket, QByteArray) {
				server.respond(socket, R"({"data":[{"id":"silent-model"}]})", 200, "application/json");
			};
			HqAi::Models(&context, [&](std::vector<HqAi::Model> models, HqAi::Failure error) {
				assert(error.code.isEmpty() && models.size() == 1);
				loaded = true;
			});
			assert(Wait([&] { return loaded; }));
		};
		load();
		assert(HqAi::EffortsGuessed() && HqAi::DefaultEffort().isEmpty());
		assert((HqAi::SupportedEfforts() == std::vector<QString>{
			u"low"_q, u"medium"_q, u"high"_q, u"xhigh"_q, u"max"_q}));
		auto efforts = QStringList();
		auto answers = std::vector<int>();
		const auto round = [&](std::vector<int> statuses) {
			efforts.clear();
			answers = std::move(statuses);
			server.handle = [&](QTcpSocket *socket, QByteArray request) {
				const auto body = QJsonDocument::fromJson(request.mid(request.indexOf("\r\n\r\n") + 4)).object();
				efforts.push_back(body["reasoning_effort"].toString(u"-"_q));
				const auto status = answers[efforts.size() - 1];
				if (status != 200) {
					server.respond(socket, "{}", status, "application/json");
				} else {
					server.respond(socket, "data: {\"choices\":[{\"delta\":{\"content\":\"ok\"},\"finish_reason\":\"stop\"}]}\n\n");
				}
			};
			auto finished = false;
			HqAi::GenerateRound(&context, {}, {}, [](QString) {}, [](HqAi::Failure) { assert(false); },
				[&](QJsonArray) { finished = true; });
			assert(Wait([&] { return finished; }) && efforts.size() == answers.size());
		};
		// The level alone was wrong: it leaves the list, also after a reload.
		round({ 422, 200 });
		assert((efforts == QStringList{ u"max"_q, u"-"_q }) && rejected == 1);
		load();
		assert((HqAi::SupportedEfforts() == std::vector<QString>{
			u"low"_q, u"medium"_q, u"high"_q, u"xhigh"_q}));
		// Something else was wrong: the level stays and goes with the next request.
		SelectedEffort = u"high"_q;
		round({ 400, 400, 200 });
		assert((efforts == QStringList{ u"high"_q, u"-"_q, u"-"_q }) && rejected == 1);
		round({ 200 });
		assert((efforts == QStringList{ u"high"_q }) && rejected == 1);
	}
	for (const auto &[provider, model, expected] : std::vector<std::array<QString, 3>>{
		{ u"deepseek"_q, u"deepseek-v4-pro"_q, u"low high max"_q },
		{ u"gemini"_q, u"models/gemini-helium"_q, u"minimal low medium high xhigh"_q },
		{ u"gemini"_q, u"models/gemini-4-neon"_q, u"low medium high xhigh"_q },
		{ u"gemini"_q, u"models/gemini-4-carbon"_q, u"low medium high"_q },
		{ u"gemini"_q, u"models/gemini-3.1-flash-lite"_q, u"minimal low medium high"_q },
		{ u"mistral"_q, u"mistral-small-2603"_q, u"none high"_q },
		{ u"mistral"_q, u"mistral-large-4-0"_q, u"low medium high"_q },
		{ u"mistral"_q, u"zai-glm-5-3"_q, u"low high max"_q },
		{ u"groq"_q, u"qwen/qwen3.8-27b"_q, u"none low medium high"_q },
		{ u"groq"_q, u"openai/gpt-oss-120b"_q, u"low medium high"_q },
		{ u"xai"_q, u"grok-4.3"_q, u"none low medium"_q },
		{ u"xai"_q, u"grok-4.7"_q, u"low medium high xhigh"_q },
		{ u"ollama"_q, u"anything"_q, u"low medium high max"_q },
		{ u"openai"_q, u"gpt-6.3-astra"_q, u"low medium high xhigh max"_q },
		{ u"own-server"_q, u"anything"_q, u"low medium high xhigh max"_q },
	}) {
		const auto levels = HqAi::LikelyEfforts({ provider }, model);
		assert(QStringList(levels.begin(), levels.end()).join(' ') == expected);
	}
	for (const auto status : {200, 401, 402, 404, 429, 302}) {
		auto server = Server();
		ProviderUnderTest = { u"openrouter"_q, u"OpenRouter"_q, QUrl(ApiBase + u"/v1"_q) };
		ProviderUnderTest.allowDataCollection = (status == 429);
		auto context = QObject();
		auto result = Result();
		auto attempts = 0;
		server.handle = [&](QTcpSocket *socket, QByteArray request) {
			++attempts;
			assert(request.startsWith("POST /v1/chat/completions "));
			assert(request.contains("Authorization: Bearer test-token"));
			assert(request.contains("\"data_collection\":\"deny\"") != ProviderUnderTest.allowDataCollection);
			if (status == 429 && attempts == 1) {
				ProviderUnderTest.allowDataCollection = false;
				socket->write("HTTP/1.1 429 Rate limit\r\nRetry-After: 1\r\nContent-Length: 0\r\n\r\n");
				socket->disconnectFromHost();
			} else if (status == 302) {
				socket->write("HTTP/1.1 302 Found\r\nLocation: " + ApiBase.toUtf8()
					+ "/secret\r\nContent-Length: 0\r\n\r\n");
				socket->disconnectFromHost();
			} else if (status == 200 || status == 429) {
				server.respond(socket, "data: {\"choices\":[{\"delta\":{\"content\":\"hello\"},"
					"\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n");
			} else {
				server.respond(socket, R"({"error":{"code":"test-token","param":"test-token"}})",
					status, "application/json");
			}
		};
		Generate(&context, result);
		assert(Wait([&] { return result.completed || result.errors; }));
		assert(attempts == (status == 429 ? 2 : 1));
		if (status == 200 || status == 429) {
			assert(result.completed == 1 && result.text == u"hello"_q);
		} else {
			assert(result.errors == 1 && result.failure.status == status);
			assert(result.failure.code != u"test-token"_q && result.failure.body.isEmpty()
				&& result.failure.param.isEmpty() && result.failure.requestId.isEmpty());
		}
	}
	ProviderUnderTest = {};
	{
		auto server = Server();
		server.handle = [&](QTcpSocket *socket, QByteArray) {
			server.respond(socket, R"({"models":[
				{"slug":"sort-none","visibility":"list","supported_reasoning_levels":["high","low","minimal","none"]},
				{"slug":"sort-low","visibility":"list","supported_reasoning_levels":["high","medium","low"]},
				{"slug":"sort-minimal","visibility":"list","supported_reasoning_levels":["xhigh","minimal","high"]},
				{"slug":"sort-plain","visibility":"list"}]})", 200, "application/json");
		};
		auto context = QObject();
		auto loaded = false;
		HqAi::Models(&context, [&](std::vector<HqAi::Model>, HqAi::Failure failure) {
			assert(failure.code.isEmpty());
			loaded = true;
		});
		assert(Wait([&] { return loaded; }));
		for (const auto &minimum : {u"none"_q, u"low"_q, u"minimal"_q, u"plain"_q}) {
			SelectedModel = u"sort-"_q + minimum;
			SelectedEffort = u"high"_q;
			const auto input = QJsonArray{QJsonObject{{"role", "user"}, {"content", "ONE BATCH"}}};
			server.handle = [&](QTcpSocket *socket, QByteArray request) {
				const auto body = QJsonDocument::fromJson(request.mid(request.indexOf("\r\n\r\n") + 4)).object();
				assert(body["input"].toArray() == input && body["instructions"] == "SORT RULES");
				assert(!body.contains("tools") && !body.contains("parallel_tool_calls") && !body.contains("include"));
				assert(body["store"] == false && body["model"] == SelectedModel);
				if (minimum == u"plain"_q) assert(!body.contains("reasoning"));
				else {
					assert(body["reasoning"].toObject()["effort"] == minimum);
					assert(!body["reasoning"].toObject().contains("summary"));
				}
				server.respond(socket, Event("response.output_text.delta", {{"delta", "{\"yes\":[1],\"unsure\":[]}"}})
					+ Event("response.output_item.done", {{"item", QJsonObject{
						{"type", "reasoning"}, {"id", "sort-thought"}, {"encrypted_content", "opaque"}}}})
					+ Event("response.completed"));
			};
			auto result = Result();
			HqAi::GenerateSort(&context, input, u"SORT RULES"_q,
				[&](QString text) { result.text = text; },
				[&](HqAi::Failure failure) { result.failure = std::move(failure); ++result.errors; },
				[&] { ++result.completed; }, [] { return true; });
			assert(Wait([&] { return result.completed || result.errors; }));
			assert(result.completed == 1 && result.errors == 0 && result.text.contains("yes"));
			assert(SelectedEffort == u"high"_q && SelectedModel == u"sort-"_q + minimum);
		}
	}
	for (const auto afterToken : {false, true}) {
		auto server = Server();
		server.handle = [](QTcpSocket *, QByteArray) { assert(false); };
		auto context = QObject();
		auto result = Result();
		auto allowed = afterToken;
		const auto tokens = TokenCalls;
		BeforeToken = [&] { allowed = false; };
		HqAi::GenerateSort(&context, {}, {}, [](QString) {},
			[&](HqAi::Failure failure) { result.failure = std::move(failure); ++result.errors; },
			[&] { ++result.completed; }, [&] { return allowed; });
		assert(Wait([&] { return result.errors; }));
		BeforeToken = {};
		assert(result.failure.code == u"sort_changed"_q && result.completed == 0 && result.errors == 1);
		assert(TokenCalls == tokens + (afterToken ? 1 : 0) && server.requests.empty());
	}
	for (const auto changed : {false, true}) {
		auto server = Server();
		SelectedModel = u"sort-low"_q;
		SelectedEffort = u"high"_q;
		auto allowed = true;
		auto attempts = 0;
		server.handle = [&](QTcpSocket *socket, QByteArray request) {
			++attempts;
			if (attempts == 1) {
				assert(request.contains("\"effort\":\"low\""));
				allowed = !changed;
				server.respond(socket, R"({"error":{"param":"reasoning.effort","message":"unsupported effort"}})", 400, "application/json");
			} else {
				assert(!changed && !request.contains("\"effort\""));
				server.respond(socket, Event("response.completed"));
			}
		};
		auto context = QObject();
		auto result = Result();
		auto notices = 0;
		auto lifetime = rpl::lifetime();
		HqAi::EffortRejected() | rpl::on_next([&] { ++notices; }, lifetime);
		HqAi::GenerateSort(&context, {}, {}, [](QString) {},
			[&](HqAi::Failure failure) { result.failure = std::move(failure); ++result.errors; },
			[&] { ++result.completed; }, [&] { return allowed; });
		assert(Wait([&] { return result.errors || result.completed; }));
		assert(SelectedEffort == u"high"_q && notices == 0);
		assert(attempts == (changed ? 1 : 2));
		if (changed) assert(result.failure.code == u"sort_changed"_q && result.completed == 0);
		else {
			assert(result.completed == 1 && result.errors == 0);
			server.handle = [&](QTcpSocket *socket, QByteArray request) {
				assert(request.contains("\"effort\":\"high\""));
				server.respond(socket, Event("response.completed"));
			};
			auto finished = false;
			HqAi::GenerateRound(&context, {}, {}, [](QString) {}, [](HqAi::Failure) { assert(false); },
				[&](QJsonArray) { finished = true; });
			assert(Wait([&] { return finished; }));
		}
	}
	for (const auto generate : { &HqAi::GenerateSort, &HqAi::Generate }) {
		auto server = Server();
		ProviderUnderTest = {u"openai"_q, u"Test"_q, QUrl(ApiBase + u"/v1"_q)};
		auto allowed = true;
		server.handle = [&](QTcpSocket *socket, QByteArray) {
			allowed = false;
			socket->write("HTTP/1.1 429 Status\r\nRetry-After: 1\r\nContent-Length: 2\r\nConnection: close\r\n\r\n{}");
			socket->disconnectFromHost();
		};
		auto context = QObject();
		auto result = Result();
		generate(&context, {}, {}, [](QString) {},
			[&](HqAi::Failure failure) { result.failure = std::move(failure); ++result.errors; },
			[&] { ++result.completed; }, [&] { return allowed; });
		assert(Wait([&] { return result.errors; }));
		assert(result.failure.code == u"sort_changed"_q && result.completed == 0 && server.requests.size() == 1);
	}
	ProviderUnderTest = {};
	{
		auto server = Server();
		SelectedModel.clear();
		SelectedEffort = u"high"_q;
		server.handle = [&](QTcpSocket *socket, QByteArray request) {
			if (request.startsWith("GET /v1/models ")) {
				server.respond(socket, R"({"models":[{"slug":"sort-private-default","visibility":"list","supported_reasoning_levels":["low","high"]}]})",
					200, "application/json");
			} else {
				assert(request.contains("\"model\":\"sort-private-default\""));
				assert(request.contains("\"effort\":\"low\""));
				server.respond(socket, Event("response.completed"));
			}
		};
		auto context = QObject();
		auto result = Result();
		HqAi::GenerateSort(&context, {}, {}, [](QString) {},
			[&](HqAi::Failure failure) { result.failure = std::move(failure); ++result.errors; },
			[&] { ++result.completed; }, [] { return true; });
		assert(Wait([&] { return result.completed || result.errors; }));
		assert(result.completed == 1 && result.errors == 0 && server.requests.size() == 2);
		assert(SelectedModel.isEmpty() && SelectedEffort == u"high"_q);
	}
	for (const auto secure : { true, false }) {
		// The TLS handshake never ends: give up soon. A sent request may wait for the model.
		auto server = Server();
		server.handle = [](QTcpSocket*, QByteArray) {};
		if (secure) ApiBase.replace(u"http:"_q, u"https:"_q);
		auto context = QObject();
		auto finished = false;
		HqAi::Models(&context, [&](std::vector<HqAi::Model> models, HqAi::Failure failure) {
			assert(models.empty() && !failure.status && failure.code == u"network_error"_q);
			finished = true;
		});
		assert(Wait([&] { return finished; }, 2500) == secure);
		assert(server.requests.size() == (secure ? 0 : 1));
	}
	std::cout << "HQ AI client tests passed\n";
}
