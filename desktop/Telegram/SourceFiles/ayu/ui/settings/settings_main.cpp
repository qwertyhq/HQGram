// This is the source code of AyuGram for Desktop.
//
// We do not and cannot prevent the use of our code,
// but be respectful and credit the original author.
//
// Copyright @Radolyn, 2026
#include "ayu/ui/settings/settings_main.h"

#include "lang_auto.h"
#include "ayu/ui/settings/settings_appearance.h"
#include "ayu/ui/settings/settings_ayu.h"
#include "ayu/ui/settings/settings_chats.h"
#include "ayu/ui/settings/settings_filters.h"
#include "ayu/ui/settings/settings_general.h"
#include "ayu/ui/settings/settings_other.h"
#include "ayu/ui/ayu_logo.h"
#include "ayu/ayu_settings.h"
#include "ayu/ai/hq_ai_settings.h"
#include "ayu/hq_build.h"
#include "ayu/hq_lock_ui.h"
#include "ayu/hq_rotation.h"
#include "ayu/hq_rotation_lang.h"
#include "ayu/hq_online.h"
#include "ayu/hq_online_lang.h"
#include "ayu/hq_typing.h"
#include "ayu/hq_typing_lang.h"
#include "ayu/hq_news.h"
#include "ayu/hq_news_lang.h"
#include "ayu/hq_retention_lang.h"
#include "ayu/ui/settings/hq_archive_settings.h"
#include "ayu/hq_update_lang.h"
#include "ayu/report/hq_report.h"
#include "ayu/ui/settings/ayu_builder.h"
#include "core/update_hq.h"
#include "boxes/about_box.h"
#include "core/version.h"
#include "settings/sections/settings_main.h"
#include "settings/settings_builder.h"
#include "settings/settings_common.h"
#include "ui/widgets/buttons.h"
#include "ui/widgets/labels.h"
#include "ui/wrap/vertical_layout.h"
#include "ui/painter.h"
#include "window/window_session_controller.h"

#include "styles/style_ayu_settings.h"
#include "styles/style_layers.h"
#include "styles/style_menu_icons.h"
#include "styles/style_settings.h"

#include <QDesktopServices>

namespace Settings {

using namespace Builder;

namespace {

void BuildLogo(SectionBuilder &builder) {
	builder.add([](const WidgetContext &ctx) -> SectionBuilder::WidgetToAdd {
		auto logo = object_ptr<Ui::RpWidget>(ctx.container);
		const auto logoRaw = logo.data();
		logoRaw->resize(
			st::settingsCloudPasswordIconSize,
			st::settingsCloudPasswordIconSize);
		logoRaw->setNaturalWidth(st::settingsCloudPasswordIconSize);
		logoRaw->paintRequest(
		) | rpl::on_next([=] {
			auto p = QPainter(logoRaw);
			const auto image = AyuAssets::currentAppLogoPad();
			if (!image.isNull()) {
				const auto size = st::settingsCloudPasswordIconSize;
				const auto scaled = image.scaled(
					size * style::DevicePixelRatio(),
					size * style::DevicePixelRatio(),
					Qt::KeepAspectRatio,
					Qt::SmoothTransformation);
				p.drawImage(QRect(0, 0, size, size), scaled);
			}
		}, logoRaw->lifetime());
		return { .widget = std::move(logo), .align = style::al_top };
	});
}

void BuildVersionInfo(SectionBuilder &builder) {
	builder.add([](const WidgetContext &ctx) -> SectionBuilder::WidgetToAdd {
		return {
			.widget = object_ptr<Ui::FlatLabel>(
				ctx.container,
				rpl::single(
					AppName.utf16() + u" v"_q
						+ QString::fromLatin1(AppVersionStr)
						+ u" (%1)"_q.arg(Ayu::kHQBuild)),
				st::boxTitle),
			.align = style::al_top,
		};
	});

	builder.addSkip();

	builder.add([](const WidgetContext &ctx) -> SectionBuilder::WidgetToAdd {
		return {
			.widget = object_ptr<Ui::FlatLabel>(
				ctx.container,
				tr::ayu_SettingsDescription(),
				st::centeredBoxLabel),
			.align = style::al_top,
		};
	});
}

void BuildCategories(SectionBuilder &builder) {
	builder.addSkip();
	builder.addSkip();
	builder.addSkip();
	builder.addSkip();
	builder.addDivider();
	builder.addSkip();

	builder.addSubsectionTitle(tr::ayu_CategoriesHeader());

	builder.addSectionButton({
		.title = tr::ayu_CategoryGhostMode(),
		.targetSection = AyuGhost::Id(),
		.icon = { &st::menuIconGroupReactions },
	});
	const auto controller = builder.controller();
	builder.addButton({
		.id = u"hq/ai"_q,
		.title = HqAi::SettingsTitle(),
		.icon = { &st::menuIconAiPrompt },
		.onClick = [=] { HqAi::ShowSettings(controller); },
	});
	builder.addButton({
		.id = u"hq/news"_q,
		.title = rpl::single(Ayu::NewsText()),
		.icon = { &st::menuIconShowAll },
		.toggled = Ayu::NewsShownValue(),
		.onClick = [] { Ayu::SetNewsShown(!Ayu::NewsShown()); },
	});
	builder.addButton({
		.id = u"hq/typing"_q,
		.title = rpl::single(AyuTyping::Text(AyuTyping::Phrase::Chats)),
		.icon = { &st::menuIconChatBubble },
		.onClick = [=] { AyuTyping::ShowChats(controller); },
	});
	builder.addButton({
		.id = u"hq/online"_q,
		.title = Ayu::Online::TextValue(Ayu::Online::Phrase::Setting),
		.icon = { &st::menuIconGroupReactions },
		.toggled = Ayu::Online::EnabledValue(builder.session()),
		.onClick = [session = builder.session()] {
			Ayu::Online::SetEnabled(session, !Ayu::Online::Enabled(session));
		},
	});
	builder.addButton({
		.id = u"hq/rotation"_q,
		.title = AyuRotation::TextValue(AyuRotation::Phrase::Title),
		.icon = { &st::menuIconTagFilter },
		.onClick = [=] { AyuRotation::Show(controller); },
	});
	builder.addButton({
		.id = u"hq/locked-chats"_q,
		.title = rpl::single(AyuLock::SettingsText()),
		.icon = { &st::menuIconLock },
		.onClick = [=] { AyuLock::ShowSettings(controller); },
	});
	builder.addButton({
		.id = u"hq/archive"_q,
		.title = Ayu::Archive::TextValue(Ayu::Archive::ArchivePhrase::Title),
		.icon = { &st::menuIconArchive },
		.onClick = [=] { Ayu::Archive::ShowSettings(controller); },
	});
	builder.addSectionButton({
		.title = tr::ayu_CategoryFilters(),
		.targetSection = AyuFilters::Id(),
		.icon = { &st::menuIconTagFilter },
	});
	builder.addSectionButton({
		.title = tr::ayu_CategoryGeneral(),
		.targetSection = AyuGeneral::Id(),
		.icon = { &st::menuIconShowAll },
	});
	builder.addSectionButton({
		.title = tr::ayu_CategoryAppearance(),
		.targetSection = AyuAppearance::Id(),
		.icon = { &st::menuIconPalette },
	});
	builder.addSectionButton({
		.title = tr::ayu_CategoryChats(),
		.targetSection = AyuChats::Id(),
		.icon = { &st::menuIconChatBubble },
	});
	builder.addSectionButton({
		.title = tr::ayu_CategoryOther(),
		.targetSection = AyuOther::Id(),
		.icon = { &st::menuIconFave },
	});
}

void BuildLinks(SectionBuilder &builder) {
	builder.addSkip();
	builder.addDivider();
	builder.addSkip();

	builder.addSubsectionTitle(tr::ayu_LinksHeader());

#if defined Q_OS_WIN || defined Q_OS_MACOS || defined HQGRAM_PORTABLE_LINUX
	AyuBuilder::AyuSectionBuilder(builder).addToggle({
		.id = u"hq/updates/daily"_q,
		.title = rpl::single(Ayu::UpdateDailyText()),
		.getter = Core::HQUpdatesEnabled,
		.setter = Core::SetHQUpdatesEnabled,
	});
	builder.addButton({
		.id = u"hq/updates/check"_q,
		.title = Core::HQUpdateSettingsText(),
		.icon = { &st::menuIconChannel },
		.onClick = Core::ShowHQUpdate,
	});
#endif // Q_OS_WIN || Q_OS_MACOS || HQGRAM_PORTABLE_LINUX
	builder.addButton({
		.id = u"ayu/website"_q,
		.title = rpl::single(u"HQGram · GitHub"_q),
		.icon = { &st::menuIconIpAddress },
		.onClick = [] {
			QDesktopServices::openUrl(QUrl(u"https://github.com/qwertyhq/HQGram"_q));
		},
	});
	builder.addButton({
		.id = u"hq/report"_q,
		.title = rpl::single(HqReport::Title()),
		.icon = { &st::menuIconReport },
		.onClick = [controller = builder.controller()] { HqReport::Show(controller); },
	});
	builder.addSkip();
	builder.add([](const WidgetContext &ctx) -> SectionBuilder::WidgetToAdd {
		auto label = object_ptr<Ui::FlatLabel>(
			ctx.container,
			HQGramCredits(),
			st::centeredBoxLabel);
		label->setLinksTrusted();
		return { .widget = std::move(label), .align = style::al_top };
	});
	builder.addSkip();
}

const auto kMeta = BuildHelper({
	.id = AyuMain::Id(),
	.parentId = MainId(),
	.title = &tr::ayu_AyuPreferences,
	.icon = &st::menuIconPremium,
}, [](SectionBuilder &builder) {
	BuildLogo(builder);
	builder.addSkip();
	BuildVersionInfo(builder);
	BuildCategories(builder);
	BuildLinks(builder);
});

} // namespace

rpl::producer<QString> AyuMain::title() {
	return tr::ayu_AyuPreferences();
}

AyuMain::AyuMain(
		QWidget *parent,
		not_null<Window::SessionController*> controller)
: Section(parent, controller) {
	setupContent();
}

void AyuMain::setupContent() {
	const auto content = Ui::CreateChild<Ui::VerticalLayout>(this);
	build(content, kMeta.build);
	Ui::ResizeFitChild(this, content);
}

Type AyuMainId() {
	return AyuMain::Id();
}

} // namespace Settings
