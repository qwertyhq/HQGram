#pragma once

#include "ayu/ai/hq_ai_markdown.h"
#include "iv/markdown/iv_markdown_prepare.h"
#include "base/timer.h"
#include "ui/rp_widget.h"

namespace Ui { class PopupMenu; }
namespace Iv::Markdown { class MarkdownDocumentWidget; class MarkdownArticle; }

namespace HqAi {

class Document final : public Ui::RpWidget {
public:
	explicit Document(QWidget *parent);
	void setData(MarkdownInput input);
	void setLinkCallback(Fn<void(QString)> callback);
	void setMenuCallback(Fn<void(not_null<Ui::PopupMenu*>)> callback);
	[[nodiscard]] TextWithEntities formattedText() const;
	void selectAll();
	void copy();
	int resizeGetHeight(int newWidth) override;

private:
	void visibleTopBottomUpdated(int top, int bottom) override;
	struct Prepared {
		Iv::Markdown::MarkdownArticleContent content;
		TextWithEntities formatted;
	};
	[[nodiscard]] static Prepared Make(
		const MarkdownInput &input,
		Iv::Markdown::MarkdownPrepareDimensions dimensions);

	void prepare();
	void apply(Prepared prepared, const MarkdownInput &input);
	void animate();

	Iv::Markdown::MarkdownDocumentWidget *_view = nullptr;
	std::shared_ptr<Iv::Markdown::MarkdownArticle> _article;
	MarkdownInput _input;
	TextWithEntities _formatted;
	base::Timer _timer;
	base::Timer _revealTimer;
	int _generation = 0;
	int _shownLines = 0;
	int _totalLines = 0;
	bool _preparing = false;
	bool _opened = false;
};

} // namespace HqAi
