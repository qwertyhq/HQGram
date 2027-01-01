#include "ayu/ai/hq_ai_photo.h"

#include "ayu/ai/hq_ai_messages.h"

#include "base/invoke_queued.h"
#include "crl/crl_on_main.h"
#include "data/data_file_origin.h"
#include "data/data_media_types.h"
#include "data/data_photo.h"
#include "data/data_photo_media.h"
#include "data/data_session.h"
#include "history/history_item.h"
#include "rpl/lifetime.h"
#include "rpl/rpl.h"
#include "ui/image/image.h"
#include "ui/layers/generic_box.h"

namespace HqAi {
namespace {

struct PhotoLoad {
	std::shared_ptr<Data::PhotoMedia> media;
	Fn<void(QByteArray)> done;
	rpl::lifetime lifetime;
	bool started = false;
	bool finished = false;
};

} // namespace

bool IsPhoto(HistoryItem *item) {
	return item && dynamic_cast<Data::MediaPhoto*>(item->media());
}

Fn<void()> LoadPhoto(
		not_null<Ui::GenericBox*> box,
		not_null<HistoryItem*> item,
		Fn<void(QByteArray)> done) {
	if (!Allowed(item) || !IsPhoto(item)) {
		InvokeQueued(box, [done = std::move(done)] {
			done({});
		});
		return [] {};
	}
	const auto photo = item->media()->photo();
	const auto size = Data::PhotoSize::Large;
	const auto state = std::make_shared<PhotoLoad>();
	state->media = photo->createMediaView();
	state->done = std::move(done);
	state->started = !state->media->image(size) && !photo->loading(size);
	const auto cancel = [=] {
		state->done = {};
		if (state->finished) {
			return;
		}
		state->finished = true;
		state->lifetime.destroy();
		if (state->started && photo->loading(size)) {
			photo->cancel();
		}
	};
	box->boxClosing() | rpl::on_next(cancel, box->lifetime());
	box->lifetime().add(cancel);
	if (state->started) {
		photo->clearFailed(size);
	}
	state->media->wanted(size, item->fullId());
	const auto weak = std::weak_ptr<PhotoLoad>(state);
	rpl::single(not_null(photo)) | rpl::then(
		photo->owner().photoLoadProgress()
	) | rpl::filter([=](not_null<PhotoData*> changed) {
		const auto active = weak.lock();
		return active
			&& !active->finished
			&& (changed == photo)
			&& (active->media->image(size)
				|| !photo->loading(size)
				|| photo->failed(size)
				|| photo->cancelled());
	}) | rpl::take(1) | rpl::on_next([=] {
		const auto active = weak.lock();
		if (!active || active->finished) {
			return;
		}
		const auto image = active->media->image(size);
		auto bytes = image ? EncodePhoto(image->original()) : QByteArray();
		active->finished = true;
		InvokeQueued(box, [active, bytes = std::move(bytes)] {
			if (auto ready = std::exchange(active->done, {})) {
				ready(bytes);
			}
		});
	}, state->lifetime);
	return crl::guard(box, cancel);
}

} // namespace HqAi
