#pragma once

#include <QtCore/QObject>
#include <memory>

namespace HqAi {

inline std::shared_ptr<void> AssistantActivity() {
	return {};
}

template <typename Work, typename Done>
void InBackground(QObject *, Work work, Done done) {
	done(work());
}

} // namespace HqAi
