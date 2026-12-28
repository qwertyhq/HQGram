from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest


SOURCE = Path(__file__).resolve().parents[1]


def body(source, name):
    start = source.index(name)
    opening = start
    parentheses = 0
    while source[opening] != '{' or parentheses:
        parentheses += (source[opening] == '(') - (source[opening] == ')')
        opening += 1
    depth = 1
    end = opening + 1
    while depth:
        depth += (source[end] == '{') - (source[end] == '}')
        end += 1
    return source[opening + 1:end - 1]


class NewsTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.feed = (SOURCE / 'api/api_news_feed.cpp').read_text()
        cls.settings = (SOURCE / 'api/api_news_settings.cpp').read_text()
        cls.section = (SOURCE / 'dialogs/dialogs_news_section.cpp').read_text()

    def test_default_and_persistence(self):
        getter = body(self.feed, 'bool NewsShown()')
        setter = body(self.feed, 'void SetNewsShown(')
        self.assertRegex(getter, r'readPref<bool>\(kShowNewsPref, true\)')
        self.assertIn('writePref<bool>(kShowNewsPref, shown)', setter)
        self.assertIn('NewsChanges().fire({})', setter)

    def test_preference_transitions(self):
        compiler = shutil.which('c++')
        self.assertIsNotNone(compiler, 'A C++ compiler is required')
        source = r'''
#include <cassert>
#include <map>
#include <string>
#include <string_view>
struct Preferences {
    std::map<std::string, bool> values;
    int writes = 0;
    template <typename T> T readPref(std::string_view key, bool fallback) {
        const auto i = values.find(std::string(key));
        return (i == values.end()) ? fallback : i->second;
    }
    template <typename T> void writePref(std::string_view key, bool value) {
        values[std::string(key)] = value;
        ++writes;
    }
};
namespace Core {
struct Application {
    Preferences prefs;
    Preferences &settings() { return prefs; }
};
Application &App() { static auto app = Application(); return app; }
}
struct Changes {
    int count = 0;
    void fire(int) { ++count; }
};
Changes &NewsChanges() { static auto changes = Changes(); return changes; }
constexpr auto kShowNewsPref = "hqgram/show-news";
'''
        source += 'bool NewsShown() {' + body(self.feed, 'bool NewsShown()') + '}\n'
        source += 'void SetNewsShown(bool shown) {' + body(self.feed, 'void SetNewsShown(') + '}\n'
        source += r'''
int main() {
    auto &prefs = Core::App().settings();
    assert(NewsShown());
    SetNewsShown(true);
    assert(prefs.writes == 0 && NewsChanges().count == 0);
    SetNewsShown(false);
    assert(!NewsShown());
    assert(prefs.writes == 1 && NewsChanges().count == 1);
    SetNewsShown(false);
    assert(prefs.writes == 1 && NewsChanges().count == 1);
    SetNewsShown(true);
    assert(NewsShown());
    assert(prefs.writes == 2 && NewsChanges().count == 2);
}
'''
        with tempfile.TemporaryDirectory(prefix='hq-news-test-') as directory:
            path = Path(directory)
            (path / 'test.cpp').write_text(source)
            subprocess.run([compiler, '-std=c++20', str(path / 'test.cpp'), '-o',
                            str(path / 'test')], check=True, capture_output=True)
            subprocess.run([str(path / 'test')], check=True)

    def test_shared_visibility_hides_menu_and_badge(self):
        available = body(self.feed, 'bool NewsAvailable(')
        self.assertIn('!Ayu::NewsShown()', available)
        self.assertLess(available.index('!Ayu::NewsShown()'), available.index('appConfig()'))
        producer = body(self.feed, 'rpl::producer<bool> NewsAvailableValue(')
        self.assertIn('Ayu::NewsShownValue() | rpl::to_empty', producer)
        menu = (SOURCE / 'window/window_main_menu.cpp').read_text()
        self.assertRegex(menu, r'tr::lng_menu_news\(\),\s*\{ &st::menuIconNews \},\s*Api::NewsAvailableValue\(session\)')

    def test_disabled_feed_and_ads_do_not_request(self):
        for name in ('void NewsFeed::requestNext(', 'void NewsFeed::requestAds('):
            with self.subTest(name=name):
                function = body(self.feed, name)
                self.assertIn('!Ayu::NewsShown()', function)
                self.assertLess(function.index('!Ayu::NewsShown()'), function.index('_api.request('))
        constructor = body(self.feed, 'NewsFeed::NewsFeed(')
        self.assertRegex(constructor, r'Ayu::NewsShownValue\(\s*\)')
        self.assertIn('_api.request(base::take(_requestId)).cancel()', constructor)
        self.assertIn('_api.request(base::take(_adsRequestId)).cancel()', constructor)

    def test_disabled_background_reload_stops(self):
        reload = body(self.settings, 'void NewsSettings::reload(')
        self.assertIn('!NewsAvailable(_session)', reload)
        self.assertLess(reload.index('!NewsAvailable(_session)'), reload.index('_api.request('))
        constructor = body(self.settings, 'NewsSettings::NewsSettings(')
        self.assertIn('_refreshTimer.cancel()', constructor)
        self.assertIn('_api.request(base::take(_loadRequestId)).cancel()', constructor)
        sources = body(self.settings, 'void NewsSettings::saveSources(')
        self.assertLess(sources.index('!NewsAvailable(_session)'), sources.index('_api.request('))

    def test_pending_read_cannot_reload_hidden_feed(self):
        for name in ('void NewsReadMark::send()', 'void NewsReadMark::requestConfirmation('):
            with self.subTest(name=name):
                function = body(self.feed, name)
                self.assertIn('!Ayu::NewsShown()', function)
                self.assertLess(function.index('!Ayu::NewsShown()'), function.index('_api.request('))
        constructor = body(self.feed, 'NewsReadMark::NewsReadMark(')
        self.assertIn('Ayu::NewsShownValue()', constructor)
        self.assertIn('dropPending()', constructor)
        self.assertIn('_api.request(base::take(_requestId)).cancel()', constructor)

    def test_open_section_closes_and_direct_links_stay_available(self):
        constructor = body(self.section, 'NewsSection::NewsSection(')
        self.assertRegex(constructor, r'Ayu::NewsShownValue\(\s*\)')
        self.assertIn('Core::App().closeWindow(', constructor)
        self.assertIn('controller->closeNews()', constructor)
        urls = (SOURCE / 'core/local_url_handlers.cpp').read_text()
        self.assertNotIn('NewsShown', urls)
        self.assertNotIn('NewsAvailable', urls)


if __name__ == '__main__':
    unittest.main()
