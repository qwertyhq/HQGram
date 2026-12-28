#pragma once

#include <atomic>
#include <cstdint>
#include <memory>
#include <set>
#include <utility>

namespace AyuLock {

// The closed chats, or the opened ones if the list could not be read.
struct ExportSnapshot {
	std::set<std::uint64_t> ids;
	bool failed = false;

	[[nodiscard]] bool closed(std::uint64_t id) const {
		return id && (failed != ids.contains(id));
	}
};

class ExportFilter {
public:
	ExportFilter()
	: _snapshot(std::make_shared<ExportSnapshot>(ExportSnapshot{ {}, true })) {
	}

	void set(ExportSnapshot value) {
		std::atomic_store(&_snapshot,
			std::make_shared<const ExportSnapshot>(std::move(value)));
	}

	[[nodiscard]] std::shared_ptr<const ExportSnapshot> snapshot() const {
		return std::atomic_load(&_snapshot);
	}

	[[nodiscard]] bool closed(std::uint64_t id) const {
		return snapshot()->closed(id);
	}

private:
	std::shared_ptr<const ExportSnapshot> _snapshot;

};

} // namespace AyuLock
