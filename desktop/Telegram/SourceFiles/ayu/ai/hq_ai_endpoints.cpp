#include "ayu/ai/hq_ai_endpoints.h"

#include "ayu/ai/hq_ai_text.h"

#include <QtCore/QJsonArray>
#include <QtCore/QJsonDocument>
#include <QtCore/QJsonObject>
#include <QtNetwork/QHostInfo>
#include <QtNetwork/QNetworkAccessManager>
#include <QtNetwork/QNetworkProxy>
#include <QtNetwork/QNetworkReply>
#include <algorithm>
#include <memory>

namespace HqAi {
namespace {

bool Private(const QHostAddress &ip) {
	if (ip.isLoopback()) {
		return true;
	}
	for (const auto range : { "10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16",
			"100.64.0.0/10", "169.254.0.0/16", "fc00::/7", "fe80::/10" }) {
		if (ip.isInSubnet(QHostAddress::parseSubnet(QString::fromLatin1(range)))) {
			return true;
		}
	}
	return false;
}

void Inspect(QObject *context, QUrl url, std::function<void(QJsonObject)> done) {
	const auto manager = new QNetworkAccessManager(context);
	manager->setProxy(QNetworkProxy::NoProxy);
	auto request = QNetworkRequest(url);
	request.setAttribute(QNetworkRequest::RedirectPolicyAttribute,
		QNetworkRequest::ManualRedirectPolicy);
	request.setTransferTimeout(2500);
	const auto reply = manager->get(request);
	constexpr auto limit = 1024 * 1024;
	reply->setReadBufferSize(limit + 1);
	QObject::connect(reply, &QNetworkReply::readyRead, reply, [=] {
		if (reply->bytesAvailable() > limit) {
			reply->abort();
		}
	});
	QObject::connect(reply, &QNetworkReply::finished, manager, [=] {
		manager->deleteLater();
		done(reply->error() == QNetworkReply::NoError
			&& reply->attribute(QNetworkRequest::HttpStatusCodeAttribute).toInt() == 200
			? QJsonDocument::fromJson(reply->readAll()).object() : QJsonObject());
	});
}

} // namespace

std::vector<Provider> ProviderPresets() {
	auto result = std::vector<Provider>();
	const auto add = [&](QString id, QString name, QString base, bool local = false) {
		auto provider = Provider{ id, name, QUrl(base) };
		provider.local = local;
		provider.context = local ? 8000 : 0;
		provider.images = id == u"openai"_q || id == u"gemini"_q || id == u"anthropic"_q;
		provider.files = id == u"openai"_q;
		result.push_back(std::move(provider));
	};
	add(u"openai"_q, u"OpenAI"_q, u"https://api.openai.com/v1"_q);
	add(u"openrouter"_q, u"OpenRouter"_q, u"https://openrouter.ai/api/v1"_q);
	add(u"gemini"_q, u"Google Gemini"_q, u"https://generativelanguage.googleapis.com/v1beta/openai"_q);
	add(u"anthropic"_q, u"Anthropic"_q, u"https://api.anthropic.com/v1"_q);
	add(u"deepseek"_q, u"DeepSeek"_q, u"https://api.deepseek.com"_q);
	add(u"mistral"_q, u"Mistral"_q, u"https://api.mistral.ai/v1"_q);
	add(u"groq"_q, u"Groq"_q, u"https://api.groq.com/openai/v1"_q);
	add(u"xai"_q, u"xAI"_q, u"https://api.x.ai/v1"_q);
	add(u"ollama"_q, u"Ollama"_q, u"http://127.0.0.1:11434/v1"_q, true);
	add(u"lmstudio"_q, u"LM Studio"_q, u"http://127.0.0.1:1234/v1"_q, true);
	return result;
}

// What the documentation of each service names, their model lists stay silent about it.
std::vector<QString> LikelyEfforts(const Provider &provider, const QString &model) {
	const auto has = [&](const char *part) {
		return model.contains(QString::fromLatin1(part), Qt::CaseInsensitive);
	};
	const auto none = u"none"_q, minimal = u"minimal"_q, low = u"low"_q, medium = u"medium"_q,
		high = u"high"_q, xhigh = u"xhigh"_q, max = u"max"_q;
	const auto &id = provider.id;
	if (id == u"deepseek"_q) {
		return { low, high, max }; // The other names mean one of these.
	} else if (id == u"gemini"_q) {
		if (has("gemini-helium")) return { minimal, low, medium, high, xhigh };
		if (has("gemini-4-neon") || has("gemini-4-hydrogen")) return { low, medium, high, xhigh };
		if (has("gemini-3") && has("flash")) return { minimal, low, medium, high };
		return { low, medium, high };
	} else if (id == u"mistral"_q) {
		if (has("mistral-small") || has("mistral-medium")) return { none, high };
		if (has("mistral-large")) return { low, medium, high };
		if (has("glm")) return { low, high, max };
	} else if (id == u"groq"_q) {
		if (has("qwen")) return { none, low, medium, high };
		if (has("gpt-oss")) return { low, medium, high };
		if (has("muse-spark")) return { low, medium, high, xhigh };
	} else if (id == u"xai"_q) {
		if (has("grok-4.3")) return { none, low, medium };
		if (has("grok-4.5")) return { low, medium, high };
		return { low, medium, high, xhigh };
	} else if (id == u"ollama"_q) {
		return { low, medium, high, max }; // It reads xhigh as max.
	}
	return { low, medium, high, xhigh, max };
}

bool ValidBase(QUrl base) {
	if (!base.isValid() || base.host().isEmpty() || !base.userInfo().isEmpty()
		|| base.hasQuery() || base.hasFragment() || !base.port(-1)) {
		return false;
	}
	const auto ip = QHostAddress(base.host());
	return base.scheme() == u"https"_q
		|| (base.scheme() == u"http"_q && (ip.isNull() || Private(ip)));
}

void ResolveBase(QObject *context, QUrl base, std::function<void(QUrl)> done) {
	if (!ValidBase(base)) {
		done({});
	} else if (base.scheme() == u"https"_q || !QHostAddress(base.host()).isNull()) {
		done(base);
	} else {
		QHostInfo::lookupHost(base.host(), context, [=](const QHostInfo &info) mutable {
			const auto ips = info.addresses();
			if (ips.empty() || !std::all_of(ips.begin(), ips.end(), Private)) {
				done({});
				return;
			}
			base.setHost(ips.front().toString());
			done(base);
		});
	}
}

QUrl ProviderEndpoint(QUrl base, QString path) {
	if (!ValidBase(base) || (base.scheme() == u"http"_q && !Private(QHostAddress(base.host())))) {
		return {};
	}
	auto url = base;
	auto prefix = base.path();
	while (prefix.endsWith('/')) {
		prefix.chop(1);
	}
	url.setPath(prefix + '/' + path);
	return (url.scheme() == base.scheme() && url.host() == base.host()
		&& url.port() == base.port()) ? url : QUrl();
}

QString Recipient(Provider provider) {
	return provider.subscription() ? u"OpenAI"_q
		: provider.local || provider.id.startsWith(u"custom"_q)
		? provider.base.host() : provider.name;
}

QString Disclosure(Provider provider) {
	const auto host = provider.base.host();
	if (provider.local || provider.base.scheme() == u"http"_q) {
		return (QHostAddress(host).isLoopback() || host == u"localhost"_q)
			? Text("Requests go to a server on this computer.", "Запросы получает сервер на этом компьютере.")
			: Text("Requests go to %1. Check the address before connecting.", "Запросы получит сервер %1. Проверьте адрес перед подключением.").arg(host);
	}
	return Text("Sent to %1.", "Уходит в %1.").arg(Recipient(provider));
}

QString Cost(Provider provider) {
	return provider.local ? QString() : provider.subscription()
		? Text("Uses your ChatGPT limits.", "Расходуются лимиты ChatGPT.")
		: Text("Uses funds from your %1 account.", "Расходуются деньги на счёте %1.")
			.arg(Recipient(provider));
}

void DetectLocal(QObject *context, std::function<void(std::vector<Provider>)> done) {
	auto found = std::make_shared<std::vector<Provider>>();
	auto pending = std::make_shared<int>(2);
	for (const auto &provider : ProviderPresets()) {
		if (provider.local) {
			Inspect(context, ProviderEndpoint(provider.base, u"models"_q), [=](QJsonObject result) {
				if (result["data"].isArray()) {
					found->push_back(provider);
				}
				if (!--*pending) {
					done(std::move(*found));
				}
			});
		}
	}
}

void LocalContext(QObject *context, Provider provider, QString model,
		std::function<void(int)> done) {
	const auto ollama = (provider.id == u"ollama"_q);
	auto url = provider.base;
	if (!provider.local || !QHostAddress(url.host()).isLoopback()) {
		done(8000);
		return;
	}
	url.setPath(ollama ? u"/api/ps"_q : u"/api/v1/models"_q);
	Inspect(context, url, [=](QJsonObject result) {
		for (const auto &item : result["models"].toArray()) {
			const auto data = item.toObject();
			if (data[ollama ? "name" : "key"].toString() != model) {
				continue;
			}
			const auto config = ollama ? data
				: data["loaded_instances"].toArray().at(0).toObject()["config"].toObject();
			const auto size = config["context_length"].toInt();
			if (size > 0) {
				done(size);
				return;
			}
		}
		done(8000);
	});
}

} // namespace HqAi
