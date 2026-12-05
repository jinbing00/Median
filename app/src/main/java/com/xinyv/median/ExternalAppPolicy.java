// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2026 Median Browser contributors

package com.xinyv.median;

/** Pure policy for how non-HTTP(S) navigations hand off to external applications. */
final class ExternalAppPolicy {
    static final String KEY = "external_app_mode";
    static final String ASK = "ask";
    static final String ALLOW = "allow";
    static final String BLOCK = "block";

    /** Fresh installs (and unset/invalid values) never surface the external-app prompt. */
    static final String DEFAULT = BLOCK;

    private static final String[] MODES = new String[] { ASK, ALLOW, BLOCK };
    private static final String[] LABELS = new String[] { "每次询问", "总是允许", "总是阻止" };

    private ExternalAppPolicy() {}

    static String normalize(String value) {
        for (int i = 0; i < MODES.length; i++) if (MODES[i].equals(value)) return MODES[i];
        return DEFAULT;
    }

    static int indexOf(String value) {
        String mode = normalize(value);
        for (int i = 0; i < MODES.length; i++) if (MODES[i].equals(mode)) return i;
        return 0; // unreachable: normalize() always returns one of MODES
    }

    static String label(String value) { return LABELS[indexOf(value)]; }

    static String[] modes() { return MODES.clone(); }
    static String[] labels() { return LABELS.clone(); }
}
