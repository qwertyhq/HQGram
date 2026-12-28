#pragma once

#include <cstdint>
#include <iterator>
#include <map>
#include <set>

namespace AyuLock {

enum class Delay { Immediate, FiveMinutes, Minimize };

struct Policy {
	using Id = std::uint64_t;
	using Time = std::int64_t;

	static constexpr auto kGrace = Time(5 * 60 * 1000);
	static constexpr auto kGoneAfter = Time(500);
	static constexpr auto kNeverShownAfter = Time(15 * 1000);

	struct Opened {
		Time until = 0; // Zero while the chat is on the screen.
		Time shown = 0;
		bool seen = false;
	};

	std::set<Id> locked;
	std::map<Id, Opened> opened;
	Delay delay = Delay::Immediate;

	// The list could not be read: every chat needs the code until the list
	// is changed, and then it starts anew.
	bool failed = false;

	[[nodiscard]] bool needsCode(Id id) const {
		return failed || locked.contains(id);
	}

	[[nodiscard]] bool closed(Id id, Time now) const {
		if (!needsCode(id)) {
			return false;
		}
		const auto i = opened.find(id);
		return (i == opened.end())
			|| (i->second.until && i->second.until <= now);
	}

	void open(Id id, Time now) {
		if (needsCode(id)) {
			opened[id] = Opened{ .shown = now };
		}
	}

	void leave(Id id, Time now) {
		const auto i = opened.find(id);
		if (i == opened.end()) {
			return;
		} else if (delay == Delay::Immediate) {
			opened.erase(i);
		} else if (delay == Delay::FiveMinutes && !i->second.until) {
			i->second.until = now + kGrace;
		}
	}

	// Called regularly for each opened chat, catches every way to leave it.
	void track(Id id, bool visible, Time now) {
		const auto i = opened.find(id);
		if (i == opened.end() || closed(id, now)) {
			return;
		} else if (visible) {
			i->second = Opened{ .shown = now, .seen = true };
		} else if (now - i->second.shown
			>= (i->second.seen ? kGoneAfter : kNeverShownAfter)) {
			leave(id, now);
		}
	}

	// Chats that are still visible in another window stay as they are.
	template <typename Visible>
	void minimise(Time now, Visible &&visible) {
		for (auto i = opened.begin(); i != opened.end();) {
			if (visible(i->first)) {
				++i;
			} else if (delay != Delay::FiveMinutes) {
				i = opened.erase(i);
			} else {
				if (!i->second.until) {
					i->second.until = now + kGrace;
				}
				++i;
			}
		}
	}

	// Returns whether something was closed.
	bool expire(Time now) {
		const auto was = opened.size();
		for (auto i = opened.begin(); i != opened.end();) {
			i = closed(i->first, now) ? opened.erase(i) : std::next(i);
		}
		return opened.size() != was;
	}

	void lock(Id id) {
		locked.insert(id);
		opened.erase(id);
	}

	void unlock(Id id) {
		locked.erase(id);
		opened.erase(id);
	}

	void recover() {
		if (failed) {
			passcodeChanged(false);
		}
	}

	bool migrate(Id from, Id to) {
		if (!locked.contains(from) || !locked.insert(to).second) {
			return false;
		}
		opened.erase(from);
		return true;
	}

	void passcodeChanged(bool exists) {
		opened.clear();
		if (!exists) {
			locked.clear();
			delay = Delay::Immediate;
			failed = false;
		}
	}
};

} // namespace AyuLock
