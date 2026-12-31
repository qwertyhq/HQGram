#include "ayu/ai/hq_ai_digest_notify.h"

#include "ayu/ai/hq_ai_background.h"
#include "core/application.h"
#include "crl/crl_on_main.h"
#include "platform/mac/notifications_manager_mac.h"
#include "platform/mac/notifications_manager_mac_un.h"

#include <Cocoa/Cocoa.h>
#include <UserNotifications/UserNotifications.h>

#include <map>

namespace HqAi {
namespace {

std::map<QString, bool> Backends;

NSString *Identifier(const QString &token) {
	return (u"hqgram.digest."_q + token).toNSString();
}

} // namespace

std::shared_ptr<void> AssistantActivity() {
	@autoreleasepool {
		auto token = [[[NSProcessInfo processInfo]
			beginActivityWithOptions:NSActivityUserInitiated
			reason:@"Assistant request"] retain];
		return std::shared_ptr<void>(token, [](void *value) {
			@autoreleasepool {
				[[NSProcessInfo processInfo] endActivity:(id)value];
				[(id)value release];
			}
		});
	}
}

bool PostDigestNotification(
		const QString &token,
		const QString &text,
		Fn<void()> failed) {
	const auto manager = &Core::App().notifications().manager();
	if (dynamic_cast<Platform::Notifications::UNManager*>(manager)) {
		if (@available(macOS 10.14, *)) {
			Backends[token] = true;
			@autoreleasepool {
				[[UNUserNotificationCenter currentNotificationCenter]
					getNotificationSettingsWithCompletionHandler:^(UNNotificationSettings *settings) {
						const auto allowed = settings.authorizationStatus == UNAuthorizationStatusAuthorized
							|| settings.authorizationStatus == UNAuthorizationStatusProvisional;
						crl::on_main([=] {
							if (!allowed) return;
							const auto body = DigestNotificationBody(token);
							const auto title = DigestNotificationTitle(token);
							if (title.isEmpty()) return;
							@autoreleasepool {
								auto content = [[[UNMutableNotificationContent alloc] init] autorelease];
								content.title = title.toNSString();
								content.body = body.toNSString();
								content.userInfo = @{ @"hqgramDigest": token.toNSString() };
								auto request = [UNNotificationRequest requestWithIdentifier:Identifier(token)
									content:content trigger:nil];
								[[UNUserNotificationCenter currentNotificationCenter]
									addNotificationRequest:request withCompletionHandler:^(NSError *error) {
										if (error) {
											crl::on_main([=] { failed(); });
										}
									}];
							}
						});
					}];
			}
			return true;
		}
	} else if (dynamic_cast<Platform::Notifications::Manager*>(manager)) {
		Backends[token] = false;
		@autoreleasepool {
			auto notification = [[[NSUserNotification alloc] init] autorelease];
			notification.identifier = Identifier(token);
			notification.title = DigestNotificationTitle(token).toNSString();
			notification.informativeText = text.toNSString();
			notification.userInfo = @{ @"hqgramDigest": token.toNSString() };
			[[NSUserNotificationCenter defaultUserNotificationCenter]
				deliverNotification:notification];
		}
		return true;
	}
	return false;
}

void ClearDigestNotification(const QString &token) {
	const auto found = Backends.find(token);
	if (found == Backends.end()) {
		return;
	}
	const auto modern = found->second;
	Backends.erase(found);
	if (modern) {
		if (@available(macOS 10.14, *)) {
			@autoreleasepool {
				auto center = [UNUserNotificationCenter currentNotificationCenter];
				[center removePendingNotificationRequestsWithIdentifiers:@[Identifier(token)]];
				[center removeDeliveredNotificationsWithIdentifiers:@[Identifier(token)]];
			}
		}
	} else {
		@autoreleasepool {
			auto center = [NSUserNotificationCenter defaultUserNotificationCenter];
			for (NSUserNotification *notification in center.deliveredNotifications) {
				if ([notification.identifier isEqualToString:Identifier(token)]) {
					[center removeDeliveredNotification:notification];
				}
			}
		}
	}
}

} // namespace HqAi
