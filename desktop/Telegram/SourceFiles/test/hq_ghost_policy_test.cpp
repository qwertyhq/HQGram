#include "ayu/hq_ghost_policy.h"

#include <cassert>

int main() {
	using namespace AyuGhost;
	assert(Hide(Rule::Default, true));
	assert(!Hide(Rule::Default, false));
	assert(Hide(Rule::Enabled, false));
	assert(!Hide(Rule::Disabled, true));
	assert(Hide(Rule::Enabled, true));
	assert(!Hide(Rule::Disabled, false));
	assert(!ReadAfterAction(Rule::Enabled, true, true));
	assert(!ReadAfterAction(Rule::Enabled, false, true));
	assert(ReadAfterAction(Rule::Default, true, true));
	assert(!ReadAfterAction(Rule::Default, true, false));
	for (const auto rule : { Rule::Default, Rule::Enabled, Rule::Disabled }) {
		for (const auto global : { true, false }) {
			for (const auto mention : { true, false }) {
				for (const auto reaction : { true, false }) {
					for (const auto media : { true, false }) {
						const auto allowed = rule == Rule::Disabled
							|| (rule == Rule::Default
								&& (!global || ((mention || reaction) && !media)));
						assert(SendContents(rule, global, mention, reaction, media)
							== allowed);
					}
				}
			}
		}
	}
	auto accounts = AccountRules();
	accounts[1][10] = { Rule::Enabled, Rule::Disabled, Rule::Default };
	accounts[2][10] = { Rule::Disabled, Rule::Enabled, Rule::Enabled };
	assert(Hide(accounts[1][10].read, false));
	assert(!Hide(accounts[2][10].read, true));
	Migrate(accounts[1], 10, 20);
	assert(!accounts[1].contains(10));
	assert(accounts[1][20].typing == Rule::Disabled);
	assert(accounts[2].contains(10));
	accounts[1][30] = { Rule::Disabled, Rule::Default, Rule::Enabled };
	Migrate(accounts[1], 20, 30);
	assert(accounts[1][30].read == Rule::Disabled);
	assert(accounts[1][30].typing == Rule::Disabled);
	assert(accounts[1][30].stories == Rule::Enabled);
	assert(!accounts[1].contains(20));
	assert(!Migrate(accounts[1], 30, 30));
	assert(!Migrate(accounts[1], 999, 30));
	assert(accounts[1][30].read == Rule::Disabled);
	assert(ChatRules().empty());
	static_assert(Summarize(true, true, true) == Status::On);
	static_assert(Summarize(false, false, false) == Status::Off);
	static_assert(Summarize(true, false, false) == Status::Partial);
	static_assert(Summarize(false, true, true) == Status::Partial);
}
