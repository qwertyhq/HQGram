#import <AppKit/AppKit.h>
#include <unistd.h>

int main() {
	@autoreleasepool {
		const auto info = [[NSBundle mainBundle] infoDictionary];
		if ([info[@"HQTestFail"] boolValue]) {
			return 1;
		}
		[NSApplication sharedApplication];
		[NSApp setActivationPolicy:NSApplicationActivationPolicyProhibited];
		[NSApp finishLaunching];
		const auto arguments = [[NSProcessInfo processInfo] arguments];
		const auto index = [arguments indexOfObject:@"-workdir"];
		if (index != NSNotFound && index + 1 < arguments.count) {
			const auto marker = [arguments[index + 1] stringByAppendingPathComponent:@"started"];
			const auto content = [NSString stringWithFormat:@"%d %@ %@", getpid(),
				info[@"CFBundleVersion"], [arguments componentsJoinedByString:@" "]];
			[content writeToFile:marker atomically:YES encoding:NSUTF8StringEncoding error:nil];
		}
		const auto ready = [[NSProcessInfo processInfo] environment][@"HQGRAM_UPDATE_READY"];
		if (ready) {
			[[NSString stringWithFormat:@"%d", getpid()] writeToFile:ready
				atomically:YES encoding:NSUTF8StringEncoding error:nil];
		}
		[NSApp run];
		return 0;
	}
}
