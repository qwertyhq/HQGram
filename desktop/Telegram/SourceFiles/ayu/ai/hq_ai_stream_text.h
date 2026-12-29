#pragma once

#include <QtCore/QString>

namespace HqAi {

[[nodiscard]] inline QString StreamingMarkdown(QString text) {
	const auto line = text.lastIndexOf('\n') + 1;
	const auto tail = QStringView(text).mid(line);
	if (text.count(QStringView(u"```")) % 2 || text.count(QStringView(u"~~~")) % 2) {
		return text;
	}
	if (tail.trimmed().startsWith('|') && line > 0) {
		text.truncate(line);
		return text;
	}
	const auto link = tail.lastIndexOf(QStringView(u"]("));
	if (link > 0 && tail.lastIndexOf(')') < link) {
		text.truncate(line + link + 1);
		return text;
	}
	if (tail.count('`') % 2) {
		text += '`';
	} else if (tail.count(QStringView(u"**")) % 2) {
		text += QStringView(u"**");
	}
	return text;
}

} // namespace HqAi
