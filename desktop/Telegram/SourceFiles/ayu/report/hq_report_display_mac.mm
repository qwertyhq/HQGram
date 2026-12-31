#include "ayu/report/hq_report.h"

#include <QtCore/QObject>
#include <Cocoa/Cocoa.h>

namespace HqReport {

void WatchDisplay(QObject *owner, Fn<void(bool)> changed) {
	const auto center = NSWorkspace.sharedWorkspace.notificationCenter;
	const auto queue = NSOperationQueue.mainQueue;
	const auto sleep = [center addObserverForName:NSWorkspaceScreensDidSleepNotification
		object:nil queue:queue usingBlock:^(NSNotification *) {
			changed(true);
		}];
	const auto wake = [center addObserverForName:NSWorkspaceScreensDidWakeNotification
		object:nil queue:queue usingBlock:^(NSNotification *) {
			changed(false);
		}];
	QObject::connect(owner, &QObject::destroyed, [=] {
		[center removeObserver:sleep];
		[center removeObserver:wake];
	});
}

} // namespace HqReport
