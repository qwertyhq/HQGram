#pragma once

#include "iv/iv_rich_page.h"

#include <QtCore/QSet>
#include <QtCore/QStringList>

namespace HqAi {

struct MarkdownInput {
	QString text;
	QStringList timeline;
	QString heading;
	QStringList chatNames;
	int messageCount = 0;
	QSet<QString> allowedUrls;
	bool streaming = false;
	bool thinking = false;
	bool opened = false;
};

[[nodiscard]] Iv::RichPage BuildMarkdown(const MarkdownInput &input);
[[nodiscard]] TextWithEntities MarkdownForSending(const MarkdownInput &input);

} // namespace HqAi
