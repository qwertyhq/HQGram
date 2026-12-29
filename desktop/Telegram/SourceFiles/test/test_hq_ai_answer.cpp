#include "ayu/ai/hq_ai_answer.h"

#include <cassert>
#include <iostream>

using namespace HqAi;

namespace {

MessageSelection Chat(int count) {
	auto result = MessageSelection();
	for (auto i = 1; i <= count; ++i) {
		result.messages.push_back({ i * 10, u"Ann"_q, u"12:00"_q, u"text"_q });
	}
	return result;
}

void Check(const QString &from, const QString &to, std::vector<int> references = {}) {
	auto result = PrepareAnswer(from, Chat(120));
	result.text.replace(QChar(QChar::Nbsp), ' ');
	if (result.text != to || result.references != references) {
		std::cerr << "from: " << from.toStdString()
			<< "\ngot:  " << result.text.toStdString()
			<< "\nwant: " << to.toStdString() << '\n';
		std::abort();
	}
}

} // namespace

int main() {
	// Long rows of numbers become short, the same message keeps its number.
	Check(u"1. One [33, 81], [112][33]; [4]. Two"_q,
		u"1. One [1] [2]. Two"_q, { 33, 81 });
	Check(u"1. One [33], two [81], three [4]"_q,
		u"1. One [1], two [2], three"_q, { 33, 81 });
	Check(u"- One [81]\n- Two [33; 81]"_q,
		u"- One [1]\n- Two [2] [1]"_q, { 81, 33 });

	// Invented messages, links and code.
	Check(u"- One [0] [121] [99999999999]"_q, u"- One"_q);
	Check(u"[1](https://example.com)"_q, u"[1](https://example.com)"_q);
	Check(u"```\nvalue [1]\n• same\n```\n- Two [5]"_q,
		u"```\nvalue [1]\n• same\n```\n- Two [1]"_q, { 5 });

	// Plain headings and dots of the models that do not write Markdown.
	Check(u"Дела\n• Купить [2]\n\nДаты:\n\n1. Пятница"_q,
		u"##### Дела\n- Купить [1]\n\n##### Даты\n\n1. Пятница"_q, { 2 });
	Check(u"# Дела\n**Важно**\n- Да #1"_q, u"##### Дела\n**Важно**\n- Да #1"_q);
	Check(u"Просто короткий ответ"_q, u"Просто короткий ответ"_q);
	Check(u"Это обычная строка.\n- Да"_q, u"Это обычная строка.\n- Да"_q);
	Check(u"- Один\nпродолжение\n\nконец"_q, u"- Один\nпродолжение\n\nконец"_q);
	Check(u"- Один\n  продолжение\n- Два"_q, u"- Один\n  продолжение\n- Два"_q);
	Check(QString(), QString());

	assert(ReplyOptions(u"<<<1>>>\nA\n<<<2>>>\nB\n<<<3>>>\nC"_q)
		== QStringList({ u"A"_q, u"B"_q, u"C"_q }));
	assert(ReplyOptions(u"<<<1>>>\nA\n<<<2>>>\nB"_q).isEmpty());
	for (const auto action : { Action::Summary, Action::Tasks, Action::Question,
		Action::Explain, Action::Scam, Action::Command }) {
		assert(Instructions(action, false).contains(u"###"_q));
		assert(!Title(action).isEmpty());
	}
	assert(!Instructions(Action::Reply, false).contains(u"###"_q));
	assert(!Instructions(Action::Explain, false).contains(u"[N]"_q));
	std::cout << "AI answer tests passed\n";
}
