#!/usr/bin/env python3
"""Adapt published NagramXF Monet assets to HQGram's Telegram color keys.

This command deliberately fails on a new key without a specified color, so
upgrading Telegram requires reviewing new surfaces. Source files are read only.
"""
import argparse
from pathlib import Path
import re

ROOT = Path(__file__).resolve().parents[1]


def load(path):
    return {key.strip(): value.strip() for line in path.read_text().splitlines()
            if "=" in line and not line.startswith("//")
            for key, value in [line.split("=", 1)]}


def modern_colors(dark, black):
    surface = "n1_1000" if black else "n1_900" if dark else "n1_10"
    raised = "n2_800" if dark else "n2_50"
    text = "n1_50" if dark else "n1_900"
    secondary = "n1_300" if dark else "n1_600"
    accent = "a1_200" if dark else "a1_600"
    on_accent = "n1_900" if dark else "n1_0"
    subtle = "n2_700" if dark else "n2_200"
    out = "a1_200" if dark else "a1_600"
    out_text = "n1_900" if dark else "n1_0"
    result = {
        "wallpaperFileOffset": "-1",
        "voipgroup_overlayAlertMutedByAdmin2": "monetRedDark" if dark else "monetRedLight",
        "buttonNeutral": raised, "buttonNeutralText": text,
        "glass_defaultIcon": text, "glass_defaultText": text,
        "glass_targetMainTabs": surface, "glass_targetMainTopPanel": surface,
        "glass_tabSelected": accent, "glass_tabSelectedText": accent, "glass_tabUnselected": secondary,
        "telegram_color": accent, "telegram_color_text": accent, "telegram_color_dialogsLogo": text,
        "chat_inDivider": subtle, "chat_outDivider": on_accent + " (a=50)",
        "chat_inCodeBackground": raised, "chat_outCodeBackground": on_accent + " (a=25)",
        "chat_inArticleCodeBackground": raised, "chat_outArticleCodeBackground": on_accent + " (a=25)",
        "chat_inArticleCodeScrollbarBackground": subtle, "chat_inArticleCodeScrollbar": secondary,
        "chat_outArticleCodeScrollbarBackground": on_accent + " (a=25)", "chat_outArticleCodeScrollbar": on_accent + " (a=80)",
        "chat_inArticleDetailsArrow": secondary, "chat_outArticleDetailsArrow": out_text,
        "chat_inArticleDetailsLine": subtle, "chat_outArticleDetailsLine": on_accent + " (a=50)",
        "chat_tagAdmin": accent, "chat_tagCreator": "a3_200" if dark else "a3_700",
        "chat_mediaTimeBackground": "n1_1000 (a=180)",
        "chat_mediaLoaderPhoto": "n1_1000 (a=150)", "chat_mediaLoaderPhotoSelected": "n1_1000 (a=180)",
        "chat_mediaLoaderPhotoIcon": "n1_0", "chat_mediaLoaderPhotoIconSelected": "n1_50",
        "chat_inBubbleLocationPlaceholder": accent + " (a=30)", "chat_outBubbleLocationPlaceholder": on_accent + " (a=30)",
        "chat_inBubbleSelectedOverlay": text + " (a=20)", "chat_outBubbleSelectedOverlay": on_accent + " (a=20)",
        "chat_outBubbleGradient": "0", "chat_outBubbleGradient2": "0", "chat_outBubbleGradient3": "0",
        "chat_wallpaper_gradient_to": "0", "key_chat_wallpaper_gradient_to2": "0", "key_chat_wallpaper_gradient_to3": "0", "chat_wallpaper_gradient_rotation": "0",
        "stories_circle_live1": "monetRedDark" if dark else "monetRedLight", "stories_circle_live2": "a3_300" if dark else "a3_600",
        "color_cyan": "a3_300" if dark else "a3_600",
        "share_linkBackground": raised,
        "botKeyboard_button_danger": "monetRedDark" if dark else "monetRedLight", "botKeyboard_button_primary": accent, "botKeyboard_button_success": "monetGreenCall",
        "chat_compact_background": surface, "chat_compact_backgroundGradient": "0",
        "chat_compact_glassOutline": text + " (a=36)", "chat_compact_glassShadow": "n1_1000 (a=20)",
        "chat_compact_glassHairline": text + " (a=13)", "chat_compact_inputGlassOutline": text + " (a=36)",
        "chat_compact_buttonGlassOutline": text + " (a=36)",
        "chat_compact_fadeEdge": surface, "chat_compact_fadeMiddle": surface + " (a=163)",
        "chat_compact_actionBackground": text + " (a=20)", "chat_compact_outBackground": accent + " (a=15)",
        "chat_compact_outReplyBackground": accent + " (a=25)",
        "chat_compact_outTimeText": secondary, "chat_compact_inTimeText": secondary,
        "chat_compact_replyText": secondary, "chat_compact_outSecondaryText": secondary,
        "chat_compact_inWaveformBackground": text + " (a=77)",
        "chat_compact_outAccent": accent, "chat_compact_outAccentFill": accent, "chat_compact_outAccentIcon": on_accent,
        "chat_compact_outAccentLight": accent + " (a=26)", "chat_compact_outAccentBorder": accent + " (a=38)",
        "chat_compact_reactionBackground": text + " (a=20)", "chat_compact_reactionText": text,
        "chat_compact_reactionBackgroundSelected": accent, "chat_compact_reactionTextSelected": on_accent,
        "code_keyword": "a3_200" if dark else "a3_700",
        "code_constant": "a3_200" if dark else "a3_700",
        "code_function": "a1_200" if dark else "a1_700",
        "code_string": "a2_200" if dark else "a2_700",
        "code_number": accent, "code_operator": text, "code_comment": secondary,
    }
    for key in ("chat_mediaSentCheck", "chat_mediaSentClock", "chat_mediaViews", "chat_mediaMenu", "chat_mediaProgress", "chat_mediaTimeText", "chat_mediaInfoText"):
        result[key] = "n1_0"
    for suffix in ("topicSeparatorText", "actionText", "actionIcon", "botButtonText", "pullingDownText", "topicEmptyText", "sideButtonIcon", "inAudioDuration", "inWaveform", "inTranscribeButton", "outTranscribeButton", "spokenWord"):
        result["chat_compact_" + suffix] = text
    for suffix in ("progress", "outCheck", "outReplyLine", "outReplyText"):
        result["chat_compact_" + suffix] = accent
    for direction in ("In", "Out"):
        for kind in ("Default", "Primary", "Danger", "Success", "DefaultInline"):
            background = raised
            foreground = text
            if kind == "Primary":
                background, foreground = accent, on_accent
            elif kind == "Danger":
                foreground = "monetRedDark" if dark else "monetRedLight"
            elif kind == "Success":
                foreground = "a2_200" if dark else "a2_700"
            elif kind == "DefaultInline":
                background, foreground = accent + " (a=25)", accent
            prefix = "chat_msgIvButton" + kind + direction
            result[prefix] = background
            result[prefix + "Pressed"] = background
            result[prefix + "Text"] = foreground
    return result


def adapt(source, name, keys, fallback):
    original = load(source)
    dark = name != "light"
    colors = {key: value for key, value in original.items() if key in keys}
    colors.update({key: value for key, value in modern_colors(dark, name == "black").items() if key in keys})
    for _ in range(len(fallback)):
        added = {key: colors[target] for key, target in fallback.items() if key not in colors and target in colors}
        if not added:
            break
        colors.update(added)
    missing = keys - colors.keys()
    if missing:
        raise ValueError(f"Review new {name} keys: {sorted(missing)}")
    header = "// Monet colors adapted from published NagramXF, GPL-3.0. See NOTICE.\n// Additional color keys adapted for Telegram 13.4.6 in HQGram.\n"
    return header + "\n".join(f"{key}={colors[key]}" for key in sorted(keys)) + "\n"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source", type=Path, default=ROOT.parent / "ref/nagramxf/TMessagesProj/src/main/assets")
    args = parser.parse_args()
    text = (ROOT / "TMessagesProj/src/main/java/org/telegram/ui/ActionBar/ThemeColors.java").read_text()
    key_map = dict(re.findall(r'colorKeysMap\.put\((key_\w+),\s*"([^"]+)"\)', text))
    theme = (ROOT / "TMessagesProj/src/main/java/org/telegram/ui/ActionBar/Theme.java").read_text()
    fallback = {key_map[key]: key_map[target] for key, target in re.findall(r"fallbackKeys.put\((key_\w+),\s*(?:Theme\.)?(key_\w+)\)", theme) if key in key_map and target in key_map}
    for name in ("light", "dark", "black"):
        original = "amoled" if name == "black" else name
        result = adapt(args.source / f"monet_{original}.attheme", name, set(key_map.values()), fallback)
        (ROOT / f"TMessagesProj/src/main/assets/monet_{name}.attheme").write_text(result)
        print(f"monet_{name}.attheme covers {len(key_map)} serialized colors")


if __name__ == "__main__":
    main()
