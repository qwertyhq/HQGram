#include "ayu/ai/hq_ai_commands.h"

#include <cassert>

int main() {
	using namespace HqAi;
	const auto first = Command{ QString::fromLatin1("First"), QString::fromLatin1("Summarize"), false };
	const auto second = Command{ QString::fromLatin1("Second"), QString::fromLatin1("Explain"), true };
	const auto encoded = EncodeCommands({ second, first });
	const auto decoded = DecodeCommands(encoded);
	assert(decoded && decoded->size() == 2);
	assert((*decoded)[0].title == second.title && (*decoded)[0].message);
	assert((*decoded)[1].prompt == first.prompt && !(*decoded)[1].message);
	assert(DecodeCommands({})->empty());
	assert(!DecodeCommands(QJsonArray{ 1 }));
	assert(!DecodeCommands(QJsonArray{ QJsonObject() }));
	assert(!ValidCommands(std::vector<Command>(21, first)));
	assert(ValidCommands(std::vector<Command>(20, first)));
	auto invalid = first;
	invalid.title = QString(31, QChar('x'));
	assert(!ValidCommands({ invalid }));
	invalid.title = QString(30, QChar('x'));
	invalid.prompt = QString(1001, QChar('x'));
	assert(!ValidCommands({ invalid }));
	invalid.prompt = QString(1000, QChar('x'));
	assert(ValidCommands({ invalid }));
	invalid.title = QString::fromLatin1("  ");
	assert(!ValidCommands({ invalid }));
	auto object = encoded.first().toObject();
	object[QString::fromLatin1("message")] = 1;
	assert(!DecodeCommands(QJsonArray{ object }));
	object = encoded.first().toObject();
	object[QString::fromLatin1("token")] = QString::fromLatin1("secret");
	assert(!DecodeCommands(QJsonArray{ object }));
}
