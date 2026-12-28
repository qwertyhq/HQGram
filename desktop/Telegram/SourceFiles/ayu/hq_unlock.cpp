#include "ayu/hq_unlock.h"

#include "ayu/hq_unlock_lang.h"
#include "base/system_unlock.h"
#include "base/weak_ptr.h"
#include "boxes/passcode_box.h"
#include "core/application.h"
#include "core/core_settings.h"
#include "lang/lang_keys.h"
#include "main/main_domain.h"
#include "main/main_session.h"
#include "settings/settings_common.h"
#include "storage/storage_domain.h"
#include "ui/layers/generic_box.h"
#include "ui/vertical_list.h"
#include "ui/widgets/buttons.h"
#include "ui/widgets/fields/password_input.h"
#include "ui/widgets/labels.h"
#include "window/window_lock_widgets.h"
#include "window/window_session_controller.h"

#include "styles/style_boxes.h"
#include "styles/style_settings.h"

namespace AyuLock {
namespace {

rpl::event_stream<> VerificationCancelled;

struct Verification {
	Fn<void()> success;
	Fn<void()> cancel;
	bool reported = false;
};

void Finish(
		const std::shared_ptr<Verification> &flow,
		bool success,
		Fn<void()> close = nullptr) {
	if (flow->reported) {
		return;
	}
	flow->reported = true;
	auto callback = success ? base::take(flow->success) : base::take(flow->cancel);
	flow->success = nullptr;
	flow->cancel = nullptr;
	if (close) {
		close();
	}
	if (callback) {
		callback();
	}
}

void CreatePasscode(
		not_null<Window::SessionController*> controller,
		std::shared_ptr<Verification> flow) {
	const auto weakController = base::make_weak(controller);
	controller->show(Box([=](not_null<Ui::GenericBox*> box) {
		VerificationCancelled.events() | rpl::on_next([=] {
			Finish(flow, false, [=] { box->closeBox(); });
		}, box->lifetime());
		const auto creating = box->lifetime().make_state<bool>(false);
		box->setTitle(rpl::single(UnlockText(UnlockPhrase::Title)));
		Ui::AddDividerText(
			box->verticalLayout(),
			rpl::single(UnlockText(UnlockPhrase::Setup)));
		box->addButton(rpl::single(UnlockText(UnlockPhrase::Create)), [=] {
			if (*creating || !weakController || flow->reported) {
				return;
			}
			if (weakController->session().domain().local().hasPasscode()) {
				Finish(flow, false, [=] { box->closeBox(); });
				return;
			}
			*creating = true;
			auto content = Box<PasscodeBox>(&weakController->session(), false);
			const auto setup = content.data();
			const auto created = setup->lifetime().make_state<bool>(false);
			weakController->session().domain().local().localPasscodeChanged(
			) | rpl::on_next([=] {
				*created = weakController
					&& weakController->session().domain().local().hasPasscode();
			}, setup->lifetime());
			const auto weakBox = base::make_weak(box);
			setup->boxClosing() | rpl::on_next([=] {
				Finish(flow, *created && bool(weakController), [=] {
					if (weakBox) {
						weakBox->closeBox();
					}
				});
			}, setup->lifetime());
			setup->lifetime().add([=] { Finish(flow, false); });
			weakController->show(std::move(content), Ui::LayerOption::KeepOther);
		});
		box->addButton(rpl::single(UnlockText(UnlockPhrase::Cancel)), [=] {
			box->closeBox();
		});
		box->boxClosing() | rpl::on_next([=] {
			Finish(flow, false);
		}, box->lifetime());
		box->lifetime().add([=] { Finish(flow, false); });
	}), Ui::LayerOption::KeepOther);
}

void CheckPasscode(
		not_null<Window::SessionController*> controller,
		std::shared_ptr<Verification> flow) {
	const auto weakController = base::make_weak(controller);
	controller->show(Box([=](not_null<Ui::GenericBox*> box) {
		VerificationCancelled.events() | rpl::on_next([=] {
			Finish(flow, false, [=] { box->closeBox(); });
		}, box->lifetime());
		struct State {
			bool busy = false;
			bool available = false;
			QPointer<Ui::RoundButton> submit;
		};
		const auto state = box->lifetime().make_state<State>();
		const auto weakBox = base::make_weak(box);
		box->setTitle(rpl::single(UnlockText(UnlockPhrase::Title)));
		Ui::AddDividerText(
			box->verticalLayout(),
			rpl::single(UnlockText(UnlockPhrase::Enter)));
		const auto wrap = box->addRow(object_ptr<Ui::RpWidget>(box));
		const auto field = Ui::CreateChild<Ui::PasswordInput>(
			wrap,
			st::defaultInputField,
			tr::lng_passcode_enter());
		field->heightValue() | rpl::on_next([=](int height) {
			wrap->resize(wrap->width(), height);
		}, field->lifetime());
		wrap->widthValue() | rpl::on_next([=](int width) {
			field->resize(width, field->height());
		}, field->lifetime());
		box->setFocusCallback([=] { field->setFocusFast(); });
		const auto error = box->addRow(object_ptr<Ui::FlatLabel>(
			box,
			QString(),
			st::settingLocalPasscodeError));
		error->hide();
		const auto showError = [=](QString text) {
			error->setText(std::move(text));
			error->show();
			field->showError();
			field->setFocusFast();
		};
		QObject::connect(field, &Ui::MaskedInputField::changed, box, [=] {
			error->hide();
		});
		const auto setBusy = [=](bool busy) {
			state->busy = busy;
			field->setDisabled(busy);
			if (state->submit) {
				state->submit->setDisabled(busy);
			}
		};
		const auto passed = [=] {
			if (!weakController
				|| Core::App().passcodeLocked()
				|| !weakController->session().domain().local().hasPasscode()) {
				Finish(flow, false, [=] { box->closeBox(); });
				return;
			}
			Finish(flow, true, [=] { box->closeBox(); });
		};
		const auto submit = [=] {
			if (state->busy || flow->reported || !weakController) {
				return;
			}
			auto done = crl::guard(box, [=](bool correct) {
				setBusy(false);
				if (correct) {
					passed();
				} else {
					field->selectAll();
					showError(tr::lng_passcode_wrong(tr::now));
				}
			});
			switch (Window::TryPasscode(field->text(), std::move(done))) {
			case Window::PasscodeAttempt::Empty:
				field->showError();
				break;
			case Window::PasscodeAttempt::Flood:
				showError(tr::lng_flood_error(tr::now));
				break;
			case Window::PasscodeAttempt::Busy:
				break;
			case Window::PasscodeAttempt::Started:
				setBusy(true);
				break;
			}
		};
		QObject::connect(field, &Ui::MaskedInputField::submitted, box, submit);
		state->submit = box->addButton(
			rpl::single(UnlockText(UnlockPhrase::Open)),
			submit);
		if (Core::App().settings().systemUnlockEnabled()) {
			const auto system = Settings::AddButtonWithIcon(
				box->verticalLayout(),
				rpl::single(UnlockText(UnlockPhrase::System)),
				st::settingsButton);
			base::SystemUnlockStatus(true) | rpl::on_next([=](
					base::SystemUnlockAvailability status) {
				state->available = status.available;
				system->setVisible(status.available);
			}, system->lifetime());
			const auto ask = [=] {
				if (state->busy || !state->available || flow->reported
					|| !Core::App().settings().systemUnlockEnabled()) {
					return;
				}
				setBusy(true);
				base::SuggestSystemUnlock(
					box,
					UnlockText(UnlockPhrase::Title),
					[=](base::SystemUnlockResult result) {
						crl::on_main(weakBox, [=] {
							setBusy(false);
							if (result == base::SystemUnlockResult::Success
								&& Core::App().settings().systemUnlockEnabled()) {
								passed();
							} else if (result == base::SystemUnlockResult::FloodError) {
								showError(tr::lng_flood_error(tr::now));
							}
						});
					});
			};
			system->setClickedCallback(ask);
			box->showFinishes() | rpl::take(1) | rpl::on_next(ask, box->lifetime());
		}
		controller->session().domain().local().localPasscodeChanged(
		) | rpl::on_next([=] { box->closeBox(); }, box->lifetime());
		box->addButton(rpl::single(UnlockText(UnlockPhrase::Cancel)), [=] {
			box->closeBox();
		});
		box->boxClosing() | rpl::on_next([=] {
			Finish(flow, false);
		}, box->lifetime());
		box->lifetime().add([=] { Finish(flow, false); });
	}), Ui::LayerOption::KeepOther);
}

} // namespace

rpl::producer<> Cancelled() {
	return VerificationCancelled.events();
}

void CancelVerification() {
	VerificationCancelled.fire({});
}

void Verify(
		not_null<Window::SessionController*> controller,
		Fn<void()> success,
		Fn<void()> cancel) {
	Expects(success != nullptr);
	const auto flow = std::make_shared<Verification>();
	flow->success = crl::guard(controller, std::move(success));
	if (cancel) {
		flow->cancel = crl::guard(controller, std::move(cancel));
	}
	if (controller->session().domain().local().hasPasscode()) {
		CheckPasscode(controller, flow);
	} else {
		CreatePasscode(controller, flow);
	}
}

} // namespace AyuLock
