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

import java.util.function.BooleanSupplier;
import java.util.function.DoubleSupplier;

/**
 * The machine's audio output: takes the samples Paula writes into the ring, passes them
 * through the analogue stage of the machine and converts them to S16LE. Who plays them is
 * not its business: a {@link Player} pulls them with its own clock (the host's sound line),
 * or an external consumer through {@link #render}.
 */
public final class AudioOutput {

    /** Plays the output on the host with its own thread and clock. */
    public interface Player {
        void start();

        void stop();

        boolean isRunning();
    }


    /** Default output rate; {@link #setOutputRate} changes it for the whole chain. */
    public static final int OUTPUT_RATE = 44_100;
    /** Largest block {@link #render} accepts. */
    public static final int MAX_RENDER_FRAMES = 8192;
    // 512 samples, about 12 ms: the line holds between one and two of them.
    static final int CHUNK_FRAMES = 512;

    // The cushion of the ring (AudioRingBuffer.targetFrames) starts at its minimum and grows
    // by one step at each underrun that happens while the machine is emulating, at most one
    // step per RAISE_INTERVAL_NS: a host that cannot keep the short cushion filled gets a
    // longer one instead of a crackle every few seconds. Underruns during a pause, or in the
    // first seconds after the start (JIT warm-up) or after a resume, do not count. What has
    // been learned is kept for the rest of the session, across machine rebuilds.
    static final long START_GRACE_NS = 5_000_000_000L;
    static final long RESUME_GRACE_NS = 1_000_000_000L;
    static final long RAISE_INTERVAL_NS = 2_000_000_000L;
    static volatile int learnedTargetFrames = AudioRingBuffer.TARGET_MIN_FRAMES;

    // The machine's analogue chain, one per side (see AmigaAudioFilter): a single pole would
    // be darker than the real filter and have the wrong slope above the cut-off.
    final AudioRingBuffer ringBuffer;
    private volatile int outputRate = OUTPUT_RATE;
    // Read side of the ring: the local line and an external consumer may take turns, so the
    // read, the filters and the scratch buffers are used under this lock.
    final Object consumerLock = new Object();
    private AmigaAudioFilter filterLeft = new AmigaAudioFilter(AmigaAudioFilter.Model.A500, OUTPUT_RATE);
    private AmigaAudioFilter filterRight = new AmigaAudioFilter(AmigaAudioFilter.Model.A500, OUTPUT_RATE);
    final float[] tmpL = new float[MAX_RENDER_FRAMES];
    final float[] tmpR = new float[MAX_RENDER_FRAMES];

    private volatile boolean ledFilterEnabled;
    volatile boolean loggingEnabled = Boolean.getBoolean("amiga.audiolog"); // audio diagnostics (one line/sec on stdout); -Damiga.audiolog=true
    private Player player;

    DoubleSupplier correctionSupplier;

    // True while the machine is emulating (not paused); underruns count only then.
    volatile BooleanSupplier activeSupplier = () -> true;

    /** Tells the output whether the machine is emulating, so pauses are not taken for underruns. */
    public void setActiveSupplier(BooleanSupplier supplier) {
        this.activeSupplier = supplier != null ? supplier : () -> true;
    }

    /**
     * Whoever receives a copy of the PCM chunk just before it reaches the sound card.
     *
     * <p>The buffer is <b>reused</b>: the receiver consumes or copies it, it does not keep it.
     */
    public interface PcmTap {
        /** @param pcm interleaved stereo S16LE, {@code frames*4} bytes */
        void onChunk(byte[] pcm, int frames);
    }

    volatile PcmTap pcmTap;

    /**
     * Sounds of the host added to the local line after the machine's audio (the drive
     * sounds): they reach the sound card through the same line, so the emulator holds one.
     */
    public interface HostMix {
        /** Adds to {@code frames} interleaved stereo S16LE samples at {@code rate} Hz. */
        void mixInto(byte[] pcm, int frames, int rate);
    }

    volatile HostMix hostMix;

    /** Installs (or removes, with {@code null}) the host sounds mixed into the local line. */
    public void setHostMix(HostMix mix) {
        this.hostMix = mix;
    }

    /**
     * Another device that plays the audio with its own clock and pulls it through
     * {@link #render}. While it is active the local line plays silence and leaves the ring
     * alone; when it is not, the local line plays as usual.
     */
    public interface ExternalConsumer {
        boolean active();
    }

    private volatile ExternalConsumer externalConsumer;

    // The cushion learning of the local line, applied to the external consumer as well (see
    // the comment at learnedTargetFrames). Used under consumerLock.
    private long externalActiveSinceNs;
    private long externalGraceNs = START_GRACE_NS;
    private long externalLastRaiseNs;

    /** Installs (or removes, with {@code null}) the external consumer. */
    public void setExternalConsumer(ExternalConsumer consumer) {
        this.externalConsumer = consumer;
    }

    boolean externalActive() {
        ExternalConsumer c = externalConsumer;
        return c != null && c.active();
    }

    /** Sample rate of the whole chain: the producer's resampler, the filters and the line. */
    public int outputRate() {
        return outputRate;
    }

    /**
     * Changes the sample rate of the chain. The ring is emptied, since what it holds was
     * made for the old rate; a running line is reopened at the new one.
     */
    public synchronized void setOutputRate(int hz) {
        if (hz <= 0) {
            throw new IllegalArgumentException("rate " + hz);
        }
        if (hz == outputRate) {
            return;
        }
        boolean wasRunning = player != null && player.isRunning();
        stop();
        synchronized (consumerLock) {
            outputRate = hz;
            filterLeft = new AmigaAudioFilter(filterLeft.model(), hz);
            filterRight = new AmigaAudioFilter(filterRight.model(), hz);
            ringBuffer.clear();
        }
        if (wasRunning) {
            start();
        }
    }

    /**
     * Takes exactly {@code frames} samples from the ring for an external consumer, filtered
     * and converted as for the local line. A ring that cannot supply them all is faded to
     * silence and padded, so the consumer always gets the count it asked for.
     *
     * @param pcm receives interleaved stereo S16LE, {@code frames*4} bytes
     * @return the samples that came from the ring (less than {@code frames} on an underrun)
     */
    public int render(byte[] pcm, int frames) {
        if (frames < 0 || frames > MAX_RENDER_FRAMES || pcm.length < frames * 4) {
            throw new IllegalArgumentException("frames " + frames);
        }
        synchronized (consumerLock) {
            int target = ringBuffer.targetFrames();
            if (ringBuffer.available() > target * 4L) {
                ringBuffer.discardDownTo(target * 3L / 4);
            }
            int got = ringBuffer.read(tmpL, tmpR, frames);
            long nowNs = System.nanoTime();
            if (activeSupplier.getAsBoolean()) {
                if (externalActiveSinceNs == 0) externalActiveSinceNs = nowNs;
            } else if (externalActiveSinceNs != 0) {
                externalActiveSinceNs = 0;
                externalGraceNs = RESUME_GRACE_NS;
            }
            if (got < frames) {
                // Any shortfall is silence the consumer plays: the cushion grows as it does
                // for the local line.
                if (externalActiveSinceNs != 0 && nowNs - externalActiveSinceNs > externalGraceNs
                        && nowNs - externalLastRaiseNs > RAISE_INTERVAL_NS && ringBuffer.raiseTarget()) {
                    externalLastRaiseNs = nowNs;
                    learnedTargetFrames = ringBuffer.targetFrames();
                    System.out.printf("[AUDIO] Underrun: audio cushion lengthened to %d ms%n",
                            ringBuffer.targetFrames() * 1000 / outputRate);
                }
                fadeOut(got, frames);
            }
            convert(pcm, frames);
            return got;
        }
    }

    /** Ramps the {@code got} samples read down to zero and pads with silence up to {@code frames}. */
    void fadeOut(int got, int frames) {
        float n = got > 0 ? got : 1.0f;
        for (int i = 0; i < got; i++) {
            float ramp = (n - i) / n;
            tmpL[i] *= ramp;
            tmpR[i] *= ramp;
        }
        for (int i = got; i < frames; i++) {
            tmpL[i] = 0.0f;
            tmpR[i] = 0.0f;
        }
    }

    /** Filters {@code frames} samples of the scratch buffers and writes them as S16LE. */
    void convert(byte[] pcm, int frames) {
        boolean led = ledFilterEnabled;
        AmigaAudioFilter fl = filterLeft;
        AmigaAudioFilter fr = filterRight;
        for (int i = 0; i < frames; i++) {
            float l = fl.process(tmpL[i], led);
            float r = fr.process(tmpR[i], led);
            int li = (int) (clamp(l) * 32767.0f);
            int ri = (int) (clamp(r) * 32767.0f);
            int off = i * 4;
            pcm[off] = (byte) li;
            pcm[off + 1] = (byte) (li >>> 8);
            pcm[off + 2] = (byte) ri;
            pcm[off + 3] = (byte) (ri >>> 8);
        }
    }

    /**
     * Installs (or removes, with {@code null}) the tap of the PCM toward the network.
     *
     * <p>With the feature off the field is null and the cost on the audio path is a comparison.
     */
    public void setPcmTap(PcmTap tap) {
        this.pcmTap = tap;
    }

    public void setLoggingEnabled(boolean enabled) {
        loggingEnabled = enabled;
    }

    /** Optional source of the current ASR correction (diagnostics only). */
    public void setCorrectionSupplier(DoubleSupplier supplier) {
        this.correctionSupplier = supplier;
    }

    public AudioOutput(AudioRingBuffer ringBuffer) {
        this.ringBuffer = ringBuffer;
    }

    /** Installs the host player that {@link #start()} and {@link #stop()} drive; none by default. */
    public synchronized void setPlayer(Player player) {
        this.player = player;
    }

    /** Starts the host player, if one is installed. */
    public synchronized void start() {
        if (player != null) player.start();
    }

    /** Stops the host player, if one is installed. */
    public synchronized void stop() {
        if (player != null) player.stop();
    }

    /** Selects the output stage of the emulated machine; the filters start from rest. */
    public void setFilterModel(AmigaAudioFilter.Model model) {
        synchronized (consumerLock) {
            if (filterLeft.model() == model) {
                return;
            }
            filterLeft = new AmigaAudioFilter(model, outputRate);
            filterRight = new AmigaAudioFilter(model, outputRate);
        }
    }

    public AmigaAudioFilter.Model filterModel() {
        return filterLeft.model();
    }

    public void setLedFilterEnabled(boolean enabled) {
        ledFilterEnabled = enabled;
    }

    private static float clamp(float v) {
        if (v < -1.0f) return -1.0f;
        if (v > 1.0f) return 1.0f;
        return v;
    }
}
