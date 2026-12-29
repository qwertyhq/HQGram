#include "ayu/ai/hq_ai_markdown.h"

#include <cassert>

namespace {

void Collect(const std::vector<Iv::RichPage::Block> &blocks,
		QSet<int> &kinds, QSet<int> &entities, bool &checked) {
	for (const auto &block : blocks) {
		kinds.insert(int(block.kind));
		for (const auto &entity : block.text.text.entities) entities.insert(int(entity.type()));
		Collect(block.blocks, kinds, entities, checked);
		for (const auto &item : block.listItems) {
			checked |= item.taskState == Iv::RichPage::TaskState::Checked;
			Collect(item.blocks, kinds, entities, checked);
		}
	}
}

void CheckBlocks(const std::vector<Iv::RichPage::Block> &blocks, int &citations) {
	for (const auto &block : blocks) {
		assert(block.photo == nullptr && block.document == nullptr);
		assert(block.url.isEmpty() && block.html.isEmpty());
		for (const auto &entity : block.text.text.entities) {
			if (entity.type() != EntityType::CustomUrl) continue;
			assert(entity.data().startsWith(u"#hq-ai-"_q)
				|| entity.data() == u"https://good.test"_q);
			citations += entity.data().startsWith(u"#hq-ai-message:"_q);
		}
		CheckBlocks(block.blocks, citations);
		for (const auto &item : block.listItems) CheckBlocks(item.blocks, citations);
		for (const auto &row : block.tableRows) {
			for (const auto &cell : row.cells) {
				for (const auto &entity : cell.text.text.entities) {
					citations += entity.data().startsWith(u"#hq-ai-message:"_q);
				}
			}
		}
	}
}

} // namespace

int main() {
#ifdef NDEBUG
#error Assertions must be enabled for this test.
#endif

	auto input = HqAi::MarkdownInput();
	input.text = u"# Title\n\n[1]: fact\n\n[1][2] {{c1}}\n\n`[1] {{c1}}`\n\n![image](https://evil.test/image)\n\n[hidden](https://evil.test)\n\n[known](https://good.test)\n\n| A | B |\n|---|---|\n| [1] | **b** |\n\n```cpp\n[1] {{c1}}\n```"_q;
	input.messageCount = 2;
	input.chatNames = { u"Alice"_q };
	input.allowedUrls.insert(u"https://good.test"_q);
	const auto page = HqAi::BuildMarkdown(input);
	auto citations = 0;
	CheckBlocks(page.blocks, citations);
	assert(citations == 4);
	assert(!page.blocks.empty());
	assert(page.blocks.front().kind == Iv::RichPage::BlockKind::Heading);
	const auto sent = HqAi::MarkdownForSending(input);
	assert(sent.text.contains(u"[1] {{c1}}"_q));
	assert(sent.text.contains(u"Alice"_q));
	assert(sent.text.contains(u"A | B"_q));
	assert(sent.text.contains(u" | b"_q));
	assert(sent.text.contains(u"https://good.test"_q));
	for (const auto &entity : sent.entities) {
		assert(!entity.data().startsWith(u"#hq-ai-"_q));
		assert(entity.data() != u"https://evil.test"_q);
	}
	{
		auto formatting = HqAi::MarkdownInput();
		formatting.text = u"**bold** *italic* ~~strike~~ `code` $x^2$\n\n- [x] done\n  - nested\n\n1. ordered\n\n> quote\n\n$$\nx^2 + y^2\n$$\n\n---"_q;
		auto kinds = QSet<int>();
		auto entities = QSet<int>();
		auto checked = false;
		Collect(HqAi::BuildMarkdown(formatting).blocks, kinds, entities, checked);
		for (const auto kind : {Iv::RichPage::BlockKind::List,
			Iv::RichPage::BlockKind::Quote, Iv::RichPage::BlockKind::Math,
			Iv::RichPage::BlockKind::Divider}) assert(kinds.contains(int(kind)));
		for (const auto type : {EntityType::Bold, EntityType::Italic,
			EntityType::StrikeOut, EntityType::Code,
			EntityType::CustomEmoji}) {
			assert(entities.contains(int(type)));
		}
		assert(checked);
	}
	input.timeline = { u"Thinking about the question"_q, u"Read Alice"_q };
	input.heading = u"Thought for 2 s"_q;
	assert(HqAi::BuildMarkdown(input).blocks.front().kind == Iv::RichPage::BlockKind::Details);
	input.timeline = { u"First read_news, then answer"_q, u"The news\n\nCall read_messages for c1\nThe rest"_q };
	auto shown = HqAi::BuildMarkdown(input);
	assert(shown.blocks.front().blocks.size() == 1);
	assert(shown.blocks.front().blocks.front().text.text.text == u"The news\n\nThe rest"_q);
	input.timeline = { u"Use read_news"_q };
	shown = HqAi::BuildMarkdown(input);
	assert(shown.blocks.front().kind == Iv::RichPage::BlockKind::Paragraph && shown.blocks.front().blocks.empty());
	assert(shown.blocks.front().text.text.text == input.heading);
	input.timeline = { u"**Dates** of the trip\n\nand **open"_q };
	const auto thought = HqAi::BuildMarkdown(input).blocks.front().blocks.front().text.text;
	assert(thought.text == u"Dates of the trip\n\nand open"_q);
	assert(thought.entities.size() == 1 && thought.entities[0].type() == EntityType::Bold
		&& thought.entities[0].offset() == 0 && thought.entities[0].length() == 5);
	input.thinking = true;
	assert(HqAi::BuildMarkdown(input).blocks.front().kind == Iv::RichPage::BlockKind::Thinking);
	for (auto i = 0; i != input.text.size(); ++i) {
		auto partial = input;
		partial.timeline.clear();
		partial.heading.clear();
		partial.text = input.text.left(i);
		assert(i == 0 || !HqAi::BuildMarkdown(partial).blocks.empty());
	}
}
