#include "ayu/ai/hq_ai_markdown.h"

#include "ayu/ai/hq_ai_schema.h"
#include "iv/markdown/iv_markdown_parse.h"
#include "iv/markdown/iv_markdown_prepare.h"

#include <QtCore/QRegularExpression>
#include <QtCore/QUrl>

namespace HqAi {
namespace {

using Page = Iv::RichPage;
using Node = Iv::Markdown::MarkdownNode;
using Kind = Iv::Markdown::NodeKind;

struct Marker {
	QString original;
	QString text;
	QString url;
};

struct Builder {
	const MarkdownInput &input;
	std::map<QChar, Marker> markers;
	bool sending = false;
	int nextMarker = 0xE000;
	std::vector<Iv::Markdown::MathFormula> formulas;
	std::map<QString, QString> inlineFormulas;

	QString protect() {
		auto result = QString();
		auto used = QSet<ushort>();
		for (const auto ch : input.text) used.insert(ch.unicode());
		const auto pattern = QRegularExpression(u"^(?:\\[(\\d+(?:\\s*[,;]\\s*\\d+)*)\\]|\\{\\{c(\\d+)\\}\\})"_q);
		auto code = QChar();
		auto run = 0;
		for (auto i = 0; i < input.text.size();) {
			const auto ch = input.text[i];
			if (ch == '`' || ch == '~') {
				auto end = i;
				while (end < input.text.size() && input.text[end] == ch) ++end;
				const auto count = end - i;
				if (code.isNull() && (ch == '`' || count >= 3)) {
					code = ch;
					run = count;
				} else if (ch == code && count >= run) {
					code = QChar();
				}
				result += input.text.mid(i, count);
				i = end;
				continue;
			}
			const auto match = code.isNull() && (ch == '[' || ch == '{')
				? pattern.matchView(QStringView(input.text).mid(i))
				: QRegularExpressionMatch();
			if (match.hasMatch() && markers.size() < 6000) {
				const auto message = !match.captured(1).isEmpty();
				while (sending && message && !result.isEmpty()
					&& (result.back() == ' ' || result.back() == QChar::Nbsp)) {
					result.chop(1);
				}
				const auto numbers = match.captured(message ? 1 : 2).split(
					QRegularExpression(u"[,;]"_q));
				auto first = true;
				for (const auto &part : numbers) {
					const auto number = part.trimmed().toInt();
					const auto valid = number > 0 && number <= (message
						? input.messageCount : input.chatNames.size());
					while (nextMarker < 0xF8FF && used.contains(nextMarker)) ++nextMarker;
					if (nextMarker >= 0xF8FF) {
						result += match.captured();
						break;
					}
					const auto sentinel = QChar(nextMarker++);
					const auto display = message ? '[' + part.trimmed() + ']'
						: valid ? input.chatNames[number - 1] : match.captured();
					markers.emplace(sentinel, Marker{
						first ? match.captured() : QString(),
						sending && message && valid ? QString() : display,
						valid ? (message ? u"#hq-ai-message:"_q : u"#hq-ai-chat:c"_q)
							+ QString::number(number) : QString() });
					first = false;
					result += sentinel;
				}
				i += match.capturedLength();
			} else {
				result += ch;
				++i;
			}
		}
		return result;
	}

	void literal(TextWithEntities &to, const QString &text, bool code) {
		for (auto i = 0; i < text.size(); ++i) {
			const auto ch = text[i];
			auto formulaLength = 0;
			if (!code && (ch == '$' || ch == '(')) {
				for (const auto &[raw, tex] : inlineFormulas) {
					if (!QStringView(text).mid(i).startsWith(raw)) continue;
					formulaLength = raw.size();
					if (sending) {
						to.text += raw;
					} else {
						to.entities.push_back({EntityType::CustomEmoji, int(to.text.size()), 1,
							Iv::Markdown::SerializeInlineTextObjectEntity({
								.kind = Iv::Markdown::InlineTextObjectKind::Formula,
								.data = Iv::Markdown::InlineTextObjectFormulaData{raw, tex},
							})});
						to.text += QChar::ObjectReplacementCharacter;
					}
					break;
				}
			}
			if (formulaLength) {
				i += formulaLength - 1;
				continue;
			}
			const auto found = markers.find(ch);
			if (code && found != markers.end()) {
				to.text += found->second.original;
			} else if (found != markers.end()) {
				const auto &marker = found->second;
				if (!sending && !marker.url.isEmpty()) {
					to.entities.push_back({EntityType::CustomUrl,
						int(to.text.size()), int(marker.text.size()), marker.url});
				}
				to.text += marker.text;
			} else {
				to.text += ch;
			}
		}
	}

	void inlines(TextWithEntities &to, const Node &node, bool code = false) {
		const auto start = int(to.text.size());
		const auto isCode = code || node.kind == Kind::InlineCode || node.kind == Kind::CodeBlock;
		if (node.kind == Kind::SoftBreak || node.kind == Kind::LineBreak) {
			to.text += '\n';
		} else if (node.kind == Kind::InlineMath) {
			if (node.formulaIndex >= 0 && node.formulaIndex < int(formulas.size())) {
				const auto tex = formulas[node.formulaIndex].tex;
				if (sending) {
					to.text += '$' + tex + '$';
					return;
				}
				to.entities.push_back({EntityType::CustomEmoji, int(to.text.size()), 1,
					Iv::Markdown::SerializeInlineTextObjectEntity({
						.kind = Iv::Markdown::InlineTextObjectKind::Formula,
						.data = Iv::Markdown::InlineTextObjectFormulaData{
							.copySource = '$' + tex + '$', .trimmedTex = tex },
					})});
				to.text += QChar::ObjectReplacementCharacter;
			}
		} else if (node.children.empty()) {
			literal(to, node.text.isEmpty() ? node.raw : node.text, isCode);
		} else {
			for (const auto &child : node.children) inlines(to, child, isCode);
		}
		const auto type = node.kind == Kind::Strong ? EntityType::Bold
			: node.kind == Kind::Emphasis ? EntityType::Italic
			: node.kind == Kind::Strike ? EntityType::StrikeOut
			: node.kind == Kind::InlineCode ? EntityType::Code : EntityType::Invalid;
		if (type != EntityType::Invalid && to.text.size() > start) {
			to.entities.push_back({type, start, int(to.text.size()) - start});
		}
		if (node.kind == Kind::Link) {
			const auto scheme = QUrl(node.url).scheme().toLower();
			const auto visible = to.text.mid(start);
			if (visible != node.url) to.text += u" ("_q + node.url + ')';
			if ((scheme == u"https"_q || scheme == u"http"_q)
				&& input.allowedUrls.contains(node.url)) {
				to.entities.push_back({EntityType::CustomUrl, start,
					int(to.text.size()) - start, node.url});
			}
		}
	}

	std::vector<Page::Block> blocks(const Node &parent) {
		auto result = std::vector<Page::Block>();
		for (const auto &node : parent.children) {
			auto block = Page::Block();
			switch (node.kind) {
			case Kind::Heading:
				block.kind = Page::BlockKind::Heading;
				block.headingLevel = node.headingLevel;
				break;
			case Kind::ThematicBreak:
				block.kind = Page::BlockKind::Divider;
				break;
			case Kind::CodeBlock:
				block.kind = Page::BlockKind::Code;
				block.language = node.info.section(' ', 0, 0);
				break;
			case Kind::Blockquote:
				block.kind = Page::BlockKind::Quote;
				block.blocks = blocks(node);
				break;
			case Kind::List:
				block.kind = Page::BlockKind::List;
				block.listKind = node.listKind == Iv::Markdown::ListKind::Ordered
					? Page::ListKind::Ordered : Page::ListKind::Bullet;
				block.orderedList.start = node.listStart;
				for (const auto &child : node.children) {
					auto item = Page::ListItem();
					item.blocks = blocks(child);
					item.taskState = child.taskState == Iv::Markdown::TaskState::Checked
						? Page::TaskState::Checked : child.taskState == Iv::Markdown::TaskState::Unchecked
						? Page::TaskState::Unchecked : Page::TaskState::None;
					block.listItems.push_back(std::move(item));
				}
				break;
			case Kind::Table:
				block.kind = Page::BlockKind::Table;
				block.allowScrolling = true;
				for (const auto &row : node.children) {
					auto output = Page::TableRow();
					for (const auto &cell : row.children) {
						auto value = Page::TableCell();
						inlines(value.text.text, cell);
						value.header = row.tableHeader;
						const auto column = output.cells.size();
						if (column < node.tableAlignments.size()) {
							const auto alignment = node.tableAlignments[column];
							value.alignment = alignment == Iv::Markdown::TableAlignment::Center
								? Page::TableAlignment::Center
								: alignment == Iv::Markdown::TableAlignment::Right
								? Page::TableAlignment::Right : Page::TableAlignment::Left;
						}
						output.cells.push_back(std::move(value));
					}
					if (sending) {
						if (!block.text.text.text.isEmpty()) block.text.text.append('\n');
						for (auto column = 0; column < int(output.cells.size()); ++column) {
							if (column) block.text.text.append(u" | "_q);
							block.text.text.append(output.cells[column].text.text);
						}
					}
					block.tableRows.push_back(std::move(output));
				}
				if (sending) block.kind = Page::BlockKind::Paragraph;
				break;
			case Kind::DisplayMath:
				block.kind = Page::BlockKind::Math;
				if (node.formulaIndex >= 0 && node.formulaIndex < int(formulas.size())) {
					block.formula = formulas[node.formulaIndex].tex;
				}
				if (sending) {
					block.kind = Page::BlockKind::Paragraph;
					block.text.text.text = u"$$\n"_q + block.formula + u"\n$$"_q;
				}
				break;
			default: block.kind = Page::BlockKind::Paragraph; break;
			}
			if ((block.kind == Page::BlockKind::Paragraph
				|| block.kind == Page::BlockKind::Heading
				|| block.kind == Page::BlockKind::Code) && node.kind != Kind::Table && node.kind != Kind::DisplayMath) {
				inlines(block.text.text, node);
			}
			result.push_back(std::move(block));
		}
		return result;
	}
};

// Reasoning summaries mark their titles with **.
TextWithEntities Thought(const QString &line) {
	auto result = TextWithEntities();
	const auto parts = line.split(u"**"_q);
	for (auto i = 0; i != int(parts.size()); ++i) {
		const auto closed = (i + 1 < int(parts.size()));
		if ((i % 2) && closed && !parts[i].isEmpty()) {
			result.entities.push_back({ EntityType::Bold,
				int(result.text.size()), int(parts[i].size()) });
		}
		result.text += parts[i];
	}
	return result;
}

// The names of the tools mean nothing to the owner.
QStringList ShownThoughts(const QStringList &timeline) {
	static const auto names = [] {
		auto list = QStringList();
		const auto schema = AssistantSchema();
		for (const auto &key : { "read", "act" }) {
			for (const auto &tool : schema[QString::fromLatin1(key)].toArray()) {
				list.push_back(QRegularExpression::escape(tool.toObject()["name"].toString()));
			}
		}
		return QRegularExpression(u"\\b(?:%1)\\b"_q.arg(list.join('|')));
	}();
	auto result = QStringList();
	for (const auto &line : timeline) {
		if (!line.contains(names)) {
			result.push_back(line);
			continue;
		}
		auto parts = line.split('\n');
		parts.removeIf([](const QString &part) { return part.contains(names); });
		const auto left = parts.join('\n').trimmed();
		if (!left.isEmpty()) {
			result.push_back(left);
		}
	}
	return result;
}

Iv::RichPage BuildMarkdownPage(const MarkdownInput &input, bool sending) {
	auto builder = Builder{input, {}, sending};
	const auto parsed = Iv::Markdown::ParseMarkdownForIv(builder.protect().toUtf8());
	auto page = Page();
	if (parsed.ok) {
		builder.formulas = parsed.document.formulas;
		const auto source = parsed.document.sourceText.toUtf8();
		for (const auto &formula : builder.formulas) {
			if (formula.kind != Iv::Markdown::MathKind::Inline) continue;
			auto raw = QString::fromUtf8(source.mid(formula.range.startOffset,
				formula.range.endOffset - formula.range.startOffset));
			raw.replace(u"\\("_q, u"("_q).replace(u"\\)"_q, u")"_q);
			if (!raw.isEmpty()) builder.inlineFormulas.emplace(raw, formula.tex);
		}
		page.blocks = builder.blocks(parsed.document.document);
	} else {
		auto block = Page::Block();
		block.kind = Page::BlockKind::Paragraph;
		block.text.text.text = input.text;
		page.blocks.push_back(std::move(block));
	}
	const auto timeline = ShownThoughts(input.timeline);
	if (!timeline.empty() || !input.heading.isEmpty()) {
		auto details = Page::Block();
		details.kind = input.thinking ? Page::BlockKind::Thinking
			: timeline.empty() ? Page::BlockKind::Paragraph
			: Page::BlockKind::Details;
		details.text.text.text = input.heading;
		details.open = input.thinking || input.opened;
		details.anchorId = u"hq-ai-thinking"_q;
		if (input.thinking) {
			const auto lines = timeline.join('\n').remove(u"**"_q).split(
				'\n', Qt::SkipEmptyParts);
			details.text.text.text += '\n' + lines.mid(std::max(0, int(lines.size()) - 4)).join('\n');
		}
		for (const auto &line : timeline) {
			auto block = Page::Block();
			block.kind = Page::BlockKind::Paragraph;
			block.text.text = Thought(line);
			details.blocks.push_back(std::move(block));
		}
		page.blocks.insert(page.blocks.begin(), std::move(details));
	}
	return page;
}

} // namespace

Iv::RichPage BuildMarkdown(const MarkdownInput &input) {
	return BuildMarkdownPage(input, false);
}

TextWithEntities MarkdownForSending(const MarkdownInput &input) {
	auto clean = input;
	clean.timeline.clear();
	clean.heading.clear();
	auto result = Iv::FlattenRichPageToSimpleText(BuildMarkdownPage(clean, true));
	for (auto i = result.entities.size(); i > 0; --i) {
		if (result.entities[i - 1].data().startsWith(u"#hq-ai-"_q)) {
			result.entities.removeAt(i - 1);
		}
	}
	return result;
}

} // namespace HqAi
