package dev.rugburn.android;

import java.util.Locale;

/** The wrapper's own words: Russian on a Russian phone, English on any other. */
final class L {
    private L() {}

    static String t(String ru, String en) {
        return Locale.getDefault().getLanguage().equals("ru") ? ru : en;
    }
}
