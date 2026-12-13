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

package io.github.zolfrik.amija.audio;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.DataLine;
import javax.sound.sampled.LineUnavailableException;
import javax.sound.sampled.Mixer;
import javax.sound.sampled.SourceDataLine;

/**
 * Plays an {@link AudioOutput} on the host's sound card through Java Sound, on a thread of
 * its own whose clock is the sound line.
 */
public final class JavaSoundPlayer implements AudioOutput.Player, Runnable {

    private static final int LINE_BUFFER_FRAMES = AudioOutput.CHUNK_FRAMES * 2;
    // Below this the ring is treated as empty (underrun); above it a short read is played.
    private static final int MIN_READ_FRAMES = AudioOutput.CHUNK_FRAMES / 4;

    private final AudioOutput out;
    private volatile boolean running;
    private Thread thread;
    private SourceDataLine line;

    public JavaSoundPlayer(AudioOutput out) {
        this.out = out;
    }

    @Override
    public synchronized void start() {
        if (running) return;
        running = true;
        thread = new Thread(this, "amiga-audio");
        thread.setDaemon(true);
        thread.setPriority(Math.max(Thread.NORM_PRIORITY, Thread.MAX_PRIORITY - 1));
        thread.start();
    }

    @Override
    public synchronized void stop() {
        running = false;
        if (thread != null) {
            thread.interrupt();
            try {
                thread.join(1000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            thread = null;
        }
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    @Override
    public void run() {
        int rate = out.outputRate();
        AudioFormat format = new AudioFormat(rate, 16, 2, true, false);
        byte[] pcm = new byte[AudioOutput.CHUNK_FRAMES * 4];
        byte[] silence = new byte[AudioOutput.CHUNK_FRAMES * 4];

        try {
            line = openLine(format);
            if (line == null) {
                running = false;
                return;
            }
            line.start();
            // A line granted less than a chunk is fed what it can take, never waited on for more.
            int wantBytes = Math.min(pcm.length, line.getBufferSize() & ~3);

            out.ringBuffer.setTargetFrames(AudioOutput.learnedTargetFrames);

            // Priming: accumulate an initial cushion before draining the buffer. Kept a little
            // below the target level of the producer's ASR, so it is always reached.
            while (running && !out.externalActive()
                    && out.ringBuffer.available() < out.ringBuffer.targetFrames() * 3L / 4) {
                Thread.sleep(2);
            }

            // Diagnostic statistics (reset every second)
            long statLastNs = System.nanoTime();
            long statMinFill = Long.MAX_VALUE;
            long statMaxFill = 0;
            long statSumFill = 0;
            int  statChunks = 0;
            int  statUnderflows = 0;
            long statOverflowBase = out.ringBuffer.overflowCount();

            long activeSinceNs = 0;          // 0 = not emulating
            long graceNs = AudioOutput.START_GRACE_NS;
            long lastRaiseNs = 0;

            while (running) {
                // Read only when the line has room for a whole chunk: it then still holds
                // about one, and the ring has had that long to refill since the last read.
                while (running && line.available() < wantBytes) {
                    Thread.sleep(1);
                }
                if (out.externalActive()) {
                    // Another device is the clock: the line keeps running on silence, ready
                    // to take over again, and the ring is left to that device.
                    activeSinceNs = 0;
                    graceNs = AudioOutput.RESUME_GRACE_NS;
                    line.write(silence, 0, silence.length);
                    continue;
                }
                if (out.activeSupplier.getAsBoolean()) {
                    if (activeSinceNs == 0) activeSinceNs = System.nanoTime();
                } else if (activeSinceNs != 0) {
                    activeSinceNs = 0;
                    graceNs = AudioOutput.RESUME_GRACE_NS;
                }
                int frames;
                synchronized (out.consumerLock) {
                    // A ring this full means the consumer was held up (the sound device
                    // starting, a stall of the host): everything beyond the cushion is pure
                    // latency, and draining it through the ASR would take seconds at a
                    // lowered pitch.
                    int target = out.ringBuffer.targetFrames();
                    if (out.ringBuffer.available() > target * 4L) {
                        out.ringBuffer.discardDownTo(target * 3L / 4);
                    }
                    long fillBefore = out.ringBuffer.available();
                    if (fillBefore < statMinFill) statMinFill = fillBefore;
                    if (fillBefore > statMaxFill) statMaxFill = fillBefore;
                    statSumFill += fillBefore;
                    statChunks++;

                    int got = out.ringBuffer.read(out.tmpL, out.tmpR, AudioOutput.CHUNK_FRAMES);
                    // A short read is played as it is: the line still holds about a chunk,
                    // so a brief dip of the ring costs nothing audible. Only a nearly empty
                    // ring is an underrun.
                    frames = got;
                    if (got < MIN_READ_FRAMES) {
                        statUnderflows++;
                        long nowNs = System.nanoTime();
                        if (activeSinceNs != 0 && nowNs - activeSinceNs > graceNs
                                && nowNs - lastRaiseNs > AudioOutput.RAISE_INTERVAL_NS && out.ringBuffer.raiseTarget()) {
                            lastRaiseNs = nowNs;
                            AudioOutput.learnedTargetFrames = out.ringBuffer.targetFrames();
                            System.out.printf("[AUDIO] Underrun: audio cushion lengthened to %d ms%n",
                                    out.ringBuffer.targetFrames() * 1000 / rate);
                        }
                        // Underrun: instead of a hard cut or a DC hold (click), fade the
                        // available samples to zero and fill the rest with silence.
                        out.fadeOut(got, AudioOutput.CHUNK_FRAMES);
                        frames = AudioOutput.CHUNK_FRAMES;
                    }
                    out.convert(pcm, frames);
                }

                // Remote play (docs/remote-play-plan.md section 4.2): the chunk is already
                // converted and filtered, so the guest hears EXACTLY what the host hears. That
                // is why the tee is here and not elsewhere. It costs a comparison with null when
                // the feature is off, and is outside the emulation thread anyway.
                AudioOutput.PcmTap tap = out.pcmTap;
                if (tap != null) {
                    tap.onChunk(pcm, frames);
                }

                AudioOutput.HostMix mix = out.hostMix;
                if (mix != null) {
                    mix.mixInto(pcm, frames, rate);
                }

                line.write(pcm, 0, frames * 4);

                long now = System.nanoTime();
                if (out.loggingEnabled && now - statLastNs >= 1_000_000_000L) {
                    long overflows = out.ringBuffer.overflowCount() - statOverflowBase;
                    long avgFill = statChunks > 0 ? statSumFill / statChunks : 0;
                    double corr = out.correctionSupplier != null ? out.correctionSupplier.getAsDouble() : 0.0;
                    System.out.printf(
                        "[AUDIO] fill avg=%d min=%d max=%d (cap=%d) underrun=%d/s overflow=%d/s asr=%+.0fHz%n",
                        avgFill, statMinFill == Long.MAX_VALUE ? 0 : statMinFill, statMaxFill,
                        out.ringBuffer.capacity(), statUnderflows, overflows, corr);
                    statLastNs = now;
                    statMinFill = Long.MAX_VALUE;
                    statMaxFill = 0;
                    statSumFill = 0;
                    statChunks = 0;
                    statUnderflows = 0;
                    statOverflowBase = out.ringBuffer.overflowCount();
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            running = false;
        } catch (RuntimeException e) {
            System.out.println("[AUDIO] Output stopped: " + e);
            running = false;
        } finally {
            if (line != null) {
                line.flush();
                line.close();
                line = null;
            }
        }
    }

    /**
     * Opens a line for {@code format}: on the default device first, then on every other
     * device that offers one; on each, with the short buffer first and then with the size the
     * driver prefers. Says on stdout which line it got, or why it got none.
     */
    private static SourceDataLine openLine(AudioFormat format) {
        DataLine.Info info = new DataLine.Info(SourceDataLine.class, format);
        StringBuilder failures = new StringBuilder();
        SourceDataLine got = tryOpen(null, info, format, failures);
        if (got == null) {
            for (Mixer.Info mi : AudioSystem.getMixerInfo()) {
                got = tryOpen(mi, info, format, failures);
                if (got != null) break;
            }
        }
        if (got == null) {
            System.out.println("[AUDIO] No sound output for " + format + ":" + failures);
        }
        return got;
    }

    /** One device ({@code null} = the system default), two buffer sizes. */
    private static SourceDataLine tryOpen(Mixer.Info mixer, DataLine.Info info, AudioFormat format,
                                          StringBuilder failures) {
        SourceDataLine line;
        try {
            if (mixer == null) {
                line = (SourceDataLine) AudioSystem.getLine(info);
            } else {
                Mixer m = AudioSystem.getMixer(mixer);
                if (!m.isLineSupported(info)) return null;
                line = (SourceDataLine) m.getLine(info);
            }
        } catch (LineUnavailableException | IllegalArgumentException | SecurityException e) {
            failures.append(System.lineSeparator()).append("  ")
                    .append(mixer == null ? "default" : mixer.getName()).append(": ").append(e);
            return null;
        }
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                if (attempt == 0) {
                    line.open(format, LINE_BUFFER_FRAMES * 4);
                } else {
                    line.open(format);
                }
                System.out.printf("[AUDIO] Output: %s, %d Hz, buffer %d ms%n",
                        mixer == null ? "default device" : mixer.getName(),
                        (int) format.getSampleRate(),
                        line.getBufferSize() / 4 * 1000 / (int) format.getSampleRate());
                return line;
            } catch (LineUnavailableException | IllegalArgumentException | SecurityException e) {
                failures.append(System.lineSeparator()).append("  ")
                        .append(mixer == null ? "default" : mixer.getName())
                        .append(attempt == 0 ? " (short buffer): " : ": ").append(e);
            }
        }
        return null;
    }
}
