/*
 * AmiJa - a cycle-exact Amiga emulator in Java.
 * Copyright (C) 2026 zolfrik
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 *
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package io.github.zolfrik.amija.input;

import io.github.zolfrik.amija.hardware.custom.Keyboard;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.IntSupplier;
import javax.swing.Timer;

/**
 * Types a text on the Amiga keyboard, one character at a time, as a person would.
 *
 * <p>Each character becomes the raw key that produces it on the Amiga's default keymap (USA),
 * with the left Shift pressed around it when the keymap needs it. A line break is Return, a
 * tab is Tab; typographic quotes, dashes and non-breaking spaces become their plain ASCII
 * counterparts; anything else the keymap cannot produce is skipped.
 *
 * <p>Pacing: the next character is queued only when the keyboard has sent everything queued
 * before it and at least {@link #TICK_MS} have passed, so the Amiga sees an ordinary, if fast,
 * typist and its input buffers never overflow. Before the first character the typer waits for
 * the host keys to be released (the shortcut that started the paste is usually still held:
 * its Ctrl and Shift would modify the text), for at most {@link #RELEASE_WAIT_MS}.
 */
public final class TextTyper {

    /** Interval between two characters, in milliseconds. */
    static final int TICK_MS = 20;

    /** Longest wait for the host keys to be released before typing starts anyway. */
    static final int RELEASE_WAIT_MS = 1500;

    /** One character on the Amiga keyboard: its raw key and whether Shift is needed. */
    public record Stroke(int rawKey, boolean shift) {}

    /** Raw key of each printable ASCII character (0x20-0x7E) on the USA keymap, or -1. */
    private static final int[] KEY = new int[128];
    /** Whether that character needs Shift. */
    private static final boolean[] SHIFT = new boolean[128];

    static {
        java.util.Arrays.fill(KEY, -1);
        String lower = "qwertyuiop";
        for (int i = 0; i < lower.length(); i++) letter(lower.charAt(i), 0x10 + i);
        lower = "asdfghjkl";
        for (int i = 0; i < lower.length(); i++) letter(lower.charAt(i), 0x20 + i);
        lower = "zxcvbnm";
        for (int i = 0; i < lower.length(); i++) letter(lower.charAt(i), 0x31 + i);

        pair('`', '~', 0x00);
        String digits = "1234567890";
        String shifted = "!@#$%^&*()";
        for (int i = 0; i < digits.length(); i++) pair(digits.charAt(i), shifted.charAt(i), 0x01 + i);
        pair('-', '_', 0x0B);
        pair('=', '+', 0x0C);
        pair('\\', '|', 0x0D);
        pair('[', '{', 0x1A);
        pair(']', '}', 0x1B);
        pair(';', ':', 0x29);
        pair('\'', '"', 0x2A);
        pair(',', '<', 0x38);
        pair('.', '>', 0x39);
        pair('/', '?', 0x3A);
        KEY[' '] = Keyboard.KEY_SPACE;
        KEY['\t'] = Keyboard.KEY_TAB;
        KEY['\n'] = Keyboard.KEY_RETURN;
    }

    private static void letter(char c, int rawKey) {
        pair(c, Character.toUpperCase(c), rawKey);
    }

    private static void pair(char plain, char withShift, int rawKey) {
        KEY[plain] = rawKey;
        KEY[withShift] = rawKey;
        SHIFT[withShift] = true;
    }

    /**
     * Translates a text into keystrokes. CR LF and a lone CR are one Return; characters the
     * keymap cannot produce are left out.
     */
    public static List<Stroke> strokes(String text) {
        List<Stroke> out = new ArrayList<>(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\r') {
                if (i + 1 < text.length() && text.charAt(i + 1) == '\n') continue;
                c = '\n';
            }
            String plain = plainAscii(c);
            for (int j = 0; j < plain.length(); j++) {
                char p = plain.charAt(j);
                if (p < 128 && KEY[p] >= 0) out.add(new Stroke(KEY[p], SHIFT[p]));
            }
        }
        return out;
    }

    /** The ASCII spelling of the typographic characters text copied from a page often holds. */
    private static String plainAscii(char c) {
        return switch (c) {
            case ' ', ' ', ' ' -> " ";
            case '‘', '’', '‚', '′' -> "'";
            case '“', '”', '„', '″' -> "\"";
            case '‐', '‑', '‒', '–', '—', '−' -> "-";
            case '…' -> "...";
            default -> String.valueOf(c);
        };
    }

    private final AmigaKeyTarget keys;
    private final IntSupplier pendingKeys;
    private final BooleanSupplier hostKeysHeld;
    private final List<Stroke> strokes;
    private int next;
    private long waitStart;
    private Timer timer;

    /**
     * @param keys          where the keys go
     * @param pendingKeys   number of key codes the keyboard has not sent yet
     * @param hostKeysHeld  true while keys of the host keyboard are held on the Amiga
     * @param text          what to type
     */
    public TextTyper(AmigaKeyTarget keys, IntSupplier pendingKeys, BooleanSupplier hostKeysHeld,
            String text) {
        this.keys = keys;
        this.pendingKeys = pendingKeys;
        this.hostKeysHeld = hostKeysHeld;
        this.strokes = strokes(text);
        this.waitStart = System.nanoTime();
    }

    /** Number of keystrokes the text became. */
    public int length() {
        return strokes.size();
    }

    /** Starts typing on the Swing thread. Does nothing for a text with no typable character. */
    public void start() {
        if (strokes.isEmpty()) return;
        timer = new Timer(TICK_MS, e -> step());
        timer.setCoalesce(true);
        timer.start();
    }

    /** Stops typing; what was already queued still reaches the Amiga. */
    public void stop() {
        if (timer != null) {
            timer.stop();
            timer = null;
        }
    }

    /** True until every keystroke has been queued or the typer was stopped. */
    public boolean isRunning() {
        return timer != null;
    }

    /** One tick: queues the next character if the keyboard is ready for it. */
    void step() {
        if (next == 0 && hostKeysHeld.getAsBoolean()
                && System.nanoTime() - waitStart < RELEASE_WAIT_MS * 1_000_000L) {
            return;
        }
        if (pendingKeys.getAsInt() > 0) return;
        type(strokes.get(next++));
        if (next >= strokes.size()) stop();
    }

    private void type(Stroke s) {
        if (s.shift()) keys.pressKey(Keyboard.KEY_L_SHIFT);
        keys.pressKey(s.rawKey());
        keys.releaseKey(s.rawKey());
        if (s.shift()) keys.releaseKey(Keyboard.KEY_L_SHIFT);
    }
}
