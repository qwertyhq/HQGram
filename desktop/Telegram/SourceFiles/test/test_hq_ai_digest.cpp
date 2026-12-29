#include "ayu/ai/hq_ai_digest_logic.h"
#include "ayu/ai/hq_ai_dialog_logic.h"
#include <cassert>
#include <QTimeZone>

int main() {
	using namespace HqAi;
	auto text = QString("See [100], [3], [100].");
	assert(CompactDigestReferences(text, 100) == (std::vector<int>{99, 2}));
	assert(text == "See [1], [2], [1].");
	auto config = QJsonObject{{"enabled", true}, {"time", "20:00"}, {"days", QJsonArray{"mon"}}};
	const auto now = QDateTime(QDate(2026, 12, 28), QTime(20, 0), QTimeZone::UTC);
	assert(DigestDue(config, now.addSecs(-1)).isEmpty());
	assert(DigestDue(config, now.addSecs(6 * 3600)) == "2026-12-28");
	assert(DigestDue(config, now.addSecs(12 * 3600 + 1)).isEmpty());
	config["started"] = DigestDue(config, now);
	assert(DigestDue(config, now).isEmpty());
	assert(DigestDue(config, now.toOffsetFromUtc(7200)).isEmpty());
	assert(DigestDue(config, now.addDays(7)) == "2027-01-04");
	config["enabled"] = false;
	assert(DigestDue(config, now.addDays(7)).isEmpty());
	config = {{"enabled", true}, {"time", "02:30"}};
	const auto berlin = QTimeZone("Europe/Berlin");
	const auto spring = QDateTime(QDate(2026, 3, 29), QTime(4, 0), berlin);
	assert(DigestDue(config, spring) == "2026-03-29");
	const auto autumn = QDateTime(QDate(2026, 10, 25), QTime(3, 0), berlin);
	config["started"] = DigestDue(config, autumn.addSecs(-5400));
	assert(config["started"] == "2026-10-25" && DigestDue(config, autumn).isEmpty());
	auto saved = QJsonArray();
	for (auto i = 0; i < 40; ++i) {
		RememberDialogConversation(saved, {{"id", QString::number(i)}, {"entries", QJsonArray{1}}});
		RememberDialogConversation(saved, {{"id", "digest:a:" + QString::number(i)}, {"entries", QJsonArray{1}}});
	}
	assert(saved.size() == 50);
	assert(saved.first().toObject()["id"] == "digest:a:39");
}
