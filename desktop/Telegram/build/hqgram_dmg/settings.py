"""dmgbuild settings for the macOS disk image.

pip install dmgbuild
dmgbuild -s Telegram/build/hqgram_dmg/settings.py -D app=out/HQGram.app HQGram out/HQGram-7.5.4-7540200-macos-arm64.dmg
"""

import os

here = os.path.join('Telegram', 'build', 'hqgram_dmg')
app = defines.get('app', 'out/HQGram.app')  # noqa: F821, provided by dmgbuild

format = 'ULFO'
filesystem = 'APFS'
files = [app]
symlinks = {'Программы': '/Applications'}
icon = os.path.join(app, 'Contents', 'Resources', 'AppIcon-Default.icns')
background = os.path.join(here, 'background.tiff')
window_rect = ((240, 180), (660, 420))
default_view = 'icon-view'
show_status_bar = show_tab_view = show_toolbar = show_pathbar = show_sidebar = False
icon_size = 112
text_size = 13
icon_locations = {'HQGram.app': (170, 210), 'Программы': (490, 210)}
