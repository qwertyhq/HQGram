#include "ayu/ai/hq_ai_document.h"

#include "ayu/ai/hq_ai_stream_text.h"
#include "crl/crl_async.h"
#include "crl/crl_on_main.h"
#include "iv/markdown/iv_markdown_article.h"
#include "iv/markdown/iv_markdown_prepare.h"
#include "iv/markdown/iv_markdown_view_widget.h"
#include "styles/style_ayu_styles.h"
#include "styles/style_iv.h"
#include "styles/palette.h"
#include "ui/text/text_utilities.h"
#include "ui/widgets/popup_menu.h"

#include <QtCore/QPointer>

namespace HqAi {
namespace {
constexpr auto kParseInterval = crl::time(100);
constexpr auto kRevealInterval = crl::time(20);
} // namespace

Document::Document(QWidget *parent)
: Ui::RpWidget(parent)
, _view(new Iv::Markdown::MarkdownDocumentWidget(this))
, _timer([=] { prepare(); })
, _revealTimer([=] { animate(); }) {
	style::PaletteChanged() | rpl::on_next([=] {
		_view->refreshPalette();
	}, lifetime());
	_view->setObjectName(u"assistant-document"_q);
	_view->heightValue() | rpl::on_next([=](int height) {
		resize(width(), height);
	}, lifetime());
}

void Document::visibleTopBottomUpdated(int top, int bottom) {
	_view->setVisibleTopBottom(top, bottom);
}

void Document::setData(MarkdownInput input) {
	if (_input.text == input.text && _input.timeline == input.timeline
		&& _input.heading == input.heading && _input.chatNames == input.chatNames
		&& _input.messageCount == input.messageCount
		&& _input.allowedUrls == input.allowedUrls
		&& _input.streaming == input.streaming && _input.thinking == input.thinking) {
		return;
	}
	if (!input.text.startsWith(_input.text)) {
		_shownLines = 0;
	}
	_input = std::move(input);
	++_generation;
	if (!_article && !_input.streaming && !_preparing) {
		_timer.cancel();
		prepare();
	} else if (!_timer.isActive() && !_preparing) {
		_timer.callOnce(kParseInterval);
	}
}

Document::Prepared Document::Make(
		const MarkdownInput &input,
		Iv::Markdown::MarkdownPrepareDimensions dimensions) {
	auto snapshot = input;
	if (input.streaming) {
		snapshot.text = StreamingMarkdown(input.text);
	}
	const auto make = [&](Iv::RichPage page) {
		return Iv::Markdown::TryPrepareNativeInstantView({
			.richPage = std::make_shared<Iv::RichPage>(std::move(page)),
			.dimensionsOverride = dimensions,
			.disableButtons = true,
		});
	};
	auto prepared = make(BuildMarkdown(snapshot));
	if (!prepared.supported()) {
		auto fallback = Iv::RichPage();
		auto paragraph = Iv::RichPage::Block();
		paragraph.kind = Iv::RichPage::BlockKind::Paragraph;
		paragraph.text.text.text = input.text;
		fallback.blocks.push_back(std::move(paragraph));
		prepared = make(std::move(fallback));
	}
	return {
		std::move(prepared.content),
		input.streaming ? TextWithEntities() : MarkdownForSending(input),
	};
}

void Document::prepare() {
	if (_preparing) {
		return;
	}
	auto input = _input;
	input.opened = _opened;
	const auto dimensions = Iv::Markdown::CaptureMarkdownPrepareDimensions(
		st::hqAiMarkdown);
	if (!_article && !input.streaming) {
		// A finished answer scrolled into view must have its height right away.
		apply(Make(input, dimensions), input);
		return;
	}
	_preparing = true;
	const auto generation = _generation;
	const auto weak = QPointer<Document>(this);
	crl::async([=] {
		auto prepared = Make(input, dimensions);
		crl::on_main([=, prepared = std::move(prepared)]() mutable {
			if (!weak) {
				return;
			}
			weak->_preparing = false;
			if (weak->_generation != generation) {
				weak->_timer.callOnce(kParseInterval);
			}
			weak->apply(std::move(prepared), input);
		});
	});
}

void Document::apply(Prepared prepared, const MarkdownInput &input) {
	_formatted = std::move(prepared.formatted);
	auto article = std::make_shared<Iv::Markdown::MarkdownArticle>(
		st::hqAiMarkdown);
	article->setContent(std::move(prepared.content));
	_article = article;
	_view->setArticle(article);
	resizeToWidth(width());
	// Another width would lay the article out again and break the height.
	_totalLines = int(article->countRevealLinesGeometry(
		std::clamp(width(), 1, article->maxWidth())).size());
	if (input.streaming && !input.thinking) {
		_view->setRevealLine(_shownLines);
		_revealTimer.callEach(kRevealInterval);
	} else {
		_revealTimer.cancel();
		_shownLines = _totalLines;
		_view->setRevealLine(-1);
	}
}

void Document::animate() {
	if (++_shownLines >= _totalLines) {
		_revealTimer.cancel();
		_view->setRevealLine(-1);
	} else {
		_view->setRevealLine(_shownLines);
	}
}

void Document::setLinkCallback(Fn<void(QString)> callback) {
	_view->setLinkActivationCallback([this, callback = std::move(callback)](
			const Iv::Markdown::PreparedLink &link, Qt::MouseButton button) {
		if (button == Qt::LeftButton || button == Qt::MiddleButton) {
			using Kind = Iv::Markdown::PreparedLinkKind;
			if (link.kind == Kind::ToggleDetails) {
				_opened = !_opened;
				_view->toggleDetails(link.target);
			} else if (link.kind == Kind::ToggleBlockquote) {
				_view->toggleBlockquote(link.target);
			} else if (link.kind == Kind::External || link.kind == Kind::Anchor) {
				callback(link.target);
			}
		}
	});
}

void Document::setMenuCallback(
		Fn<void(not_null<Ui::PopupMenu*>)> callback) {
	_view->setMenuCallback(std::move(callback));
}

TextWithEntities Document::formattedText() const {
	return _formatted;
}

void Document::selectAll() {
	_view->selectAll();
}

void Document::copy() {
	TextUtilities::SetClipboardText(TextForMimeData::Rich(formattedText()));
}

int Document::resizeGetHeight(int newWidth) {
	if (_view->width() != newWidth) {
		_view->resizeToWidth(newWidth);
	}
	return _view->height();
}

} // namespace HqAi
