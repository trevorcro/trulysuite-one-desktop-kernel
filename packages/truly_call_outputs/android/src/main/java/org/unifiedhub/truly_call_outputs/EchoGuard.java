package org.unifiedhub.truly_call_outputs;

/**
 * Turns the microphone down while the other people are heard on the
 * loudspeaker, so they do not hear themselves come back (2026-12-28, the
 * user: with a headset and the speaker playing together, "my bluetooth
 * headset microphone detects what is coming out of the speakerphone"). The
 * phone's own echo canceller only knows the call's own output.
 *
 * It learns how loud their voice comes back; a voice well above that is
 * this person talking, and opens the microphone again. Until it has learnt
 * it, and for a voice no louder than the echo, the microphone stays down.
 *
 * Sums only, no Android in it, so tool/EchoGuardCheck.java can try it on a
 * computer. {@link #heard} comes on the thread that plays the call,
 * {@link #gainFor} on the microphone's; neither ever waits for long.
 */
final class EchoGuard {
    /** What the microphone is turned down to: about 30 dB. */
    static final float DOWN = 0.03f;

    /** Their sound counts from this loudness (16-bit samples, RMS). */
    static final float SOUND = 100f;

    /**
     * How long after their sound its echo may still arrive: the speaker's
     * own delay, the room and the headset's way back.
     */
    static final long TAIL_MS = 450;

    /** This much louder than the echo is this person's own voice (8 dB). */
    static final float LOUDER = 2.5f;

    /** The microphone stays open this long after the person's last sound. */
    static final long OPEN_MS = 250;

    private static final int SLOT_MS = 50;
    private static final int SLOTS = (int) (TAIL_MS / SLOT_MS) + 1;

    /** One listening for the echo: a second of their sound. */
    private static final int LISTEN_FRAMES = 100;

    /** The echo is the quietest of the last this many listenings. */
    private static final int LISTENINGS = 5;

    private final long[] slotAt = new long[SLOTS];
    private final float[] slotLevel = new float[SLOTS];

    // The microphone's thread only, from here.
    private final float[] echoes = new float[LISTENINGS];
    private int listened = 0;
    private int frames = 0;
    private float loudest = 0;
    private int voiced = 0;
    private long openUntil = Long.MIN_VALUE;
    private float gain = 1f;

    EchoGuard() {
        java.util.Arrays.fill(slotAt, Long.MIN_VALUE);
    }

    /** Their sound, [level] loud (RMS), was given to the speaker at [now]. */
    void heard(float level, long now) {
        final long slot = now / SLOT_MS;
        final int i = (int) (slot % SLOTS);
        synchronized (slotAt) {
            if (slotAt[i] != slot) {
                slotAt[i] = slot;
                slotLevel[i] = level;
            } else if (level > slotLevel[i]) {
                slotLevel[i] = level;
            }
        }
    }

    /** The loudest of their sound that can still be coming back at [now]. */
    private float comingBack(long now) {
        final long slot = now / SLOT_MS;
        float most = 0;
        synchronized (slotAt) {
            for (int i = 0; i < SLOTS; i++) {
                if (slotAt[i] > slot - SLOTS && slotLevel[i] > most) most = slotLevel[i];
            }
        }
        return most;
    }

    /**
     * How loud to send the next 10 ms of microphone, [level] loud (RMS), at
     * [now]: 1 as it is, {@link #DOWN} turned down, between them on the way.
     */
    float gainFor(float level, long now) {
        final float theirs = comingBack(now);
        if (theirs < SOUND) {
            // Quiet at the other end: nothing to come back.
            frames = 0;
            loudest = 0;
            voiced = 0;
            openUntil = Long.MIN_VALUE;
            return step(1f);
        }
        final float ratio = level / theirs;
        listen(ratio);
        final float echo = echo();
        voiced = echo > 0 && ratio > echo * LOUDER ? voiced + 1 : 0;
        // 30 ms of it: a click or a knock opens nothing.
        if (voiced >= 3) openUntil = now + OPEN_MS;
        return step(now < openUntil ? 1f : DOWN);
    }

    private void listen(float ratio) {
        frames++;
        // The echo of the first of it is still on its way.
        if (frames <= TAIL_MS / 10) return;
        if (ratio > loudest) loudest = ratio;
        if (frames < TAIL_MS / 10 + LISTEN_FRAMES) return;
        echoes[listened % LISTENINGS] = loudest;
        listened++;
        frames = (int) (TAIL_MS / 10);
        loudest = 0;
    }

    /** How loud their sound comes back, against how it was played; 0 unknown. */
    float echo() {
        final int n = Math.min(listened, LISTENINGS);
        if (n == 0) return 0;
        float least = Float.MAX_VALUE;
        for (int i = 0; i < n; i++) least = Math.min(least, echoes[i]);
        // Never quite none: the microphone's own hiss would then open it.
        return Math.max(least, 0.01f);
    }

    /** Down within 20 ms, up within about 60, so nothing clicks. */
    private float step(float to) {
        gain = to < gain ? Math.max(to, gain - 0.5f) : Math.min(to, gain + 0.17f);
        return gain;
    }
}
