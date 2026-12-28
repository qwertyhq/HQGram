/*
This file is part of Telegram Desktop,
the official desktop application for the Telegram messaging service.

For license and copyright information please follow this link:
https://github.com/telegramdesktop/tdesktop/blob/master/LEGAL
*/
#pragma once

#include "base/const_string.h"

#define TDESKTOP_REQUESTED_ALPHA_VERSION (0ULL)

#ifdef TDESKTOP_ALLOW_CLOSED_ALPHA
#define TDESKTOP_ALPHA_VERSION TDESKTOP_REQUESTED_ALPHA_VERSION
#else // TDESKTOP_ALLOW_CLOSED_ALPHA
#define TDESKTOP_ALPHA_VERSION (0ULL)
#endif // TDESKTOP_ALLOW_CLOSED_ALPHA

// used in Updater.cpp and Setup.iss for Windows
#ifdef Q_OS_WIN
constexpr auto AppId = "{E01275B2-6297-4FD8-AC1D-22F9D89A6C7C}"_cs;
constexpr auto AppNameOld = "HQGram for Windows"_cs;
#else
constexpr auto AppId = "{53F49750-6209-4FBF-9CA8-7A333C87D666}"_cs;
constexpr auto AppNameOld = "AyuGram for Windows"_cs;
#endif // Q_OS_WIN
#if defined Q_OS_WIN || (defined Q_OS_MAC && !defined OS_MAC_STORE)
constexpr auto AppName = "HQGram"_cs;
constexpr auto AppFile = AppName;
#else
constexpr auto AppName = "AyuGram Desktop"_cs;
constexpr auto AppFile = "AyuGram"_cs;
#endif // Q_OS_WIN || (Q_OS_MAC && !OS_MAC_STORE)
constexpr auto AppVersion = 7005004;
constexpr auto AppVersionStr = "7.5.4";
constexpr auto AppBetaVersion = false;
constexpr auto AppAlphaVersion = TDESKTOP_ALPHA_VERSION;
