#include "base/unixtime.h"
#include "data/data_peer.h"
#include "lang/lang_keys.h"
#include "styles/style_iv.h"
#include "ui/text/text_utilities.h"

#include <cstdlib>

namespace {
const auto Icon = style::IconEmoji{};
} // namespace

namespace style::internal {
IconData::~IconData() = default;
} // namespace style::internal

namespace st {
const style::IconEmoji &ivSummaryMathIcon = Icon;
const style::IconEmoji &ivSummaryAudioIcon = Icon;
const style::IconEmoji &ivSummaryMediaIcon = Icon;
const style::IconEmoji &ivSummaryTableIcon = Icon;
const style::IconEmoji &ivSummaryLocationIcon = Icon;
const style::IconEmoji &ivSummaryPullquoteIcon = Icon;
const style::IconEmoji &ivSummaryBlockquoteIcon = Icon;
const style::IconEmoji &ivSummaryTaskCheckedIcon = Icon;
const style::IconEmoji &ivSummaryTaskUncheckedIcon = Icon;
} // namespace st

namespace Ui::Text {
TextWithEntities IconEmoji(not_null<const style::IconEmoji*>, QString text) {
	return {std::move(text)};
}
bool IsTrimmed(QChar ch) {
	return ch.isSpace();
}
} // namespace Ui::Text

namespace Lang::details {
QString Current(ushort) {
	return u"Empty"_q;
}
} // namespace Lang::details

namespace base::unixtime {
QDateTime parse(TimeId value) {
	return QDateTime::fromSecsSinceEpoch(value);
}
} // namespace base::unixtime

namespace base::assertion {
void log(const char*, const char*, int) {
	std::abort();
}
} // namespace base::assertion

QString langDateTimeFull(const QDateTime &date) {
	return date.toString(Qt::ISODate);
}

const QString &PeerData::name() const {
	std::abort();
}
