package com.thinkoff.tensorfold;

import java.util.Locale;

/**
 * LUXE feelings (2026-12-28): five axes computed from the senses, never asked of the model.
 * Feelings are guideposts, not facts — the axes are inputs the model reads, not verdicts it obeys.
 * Rendered as one clause (~10 tokens): "you feel warm and a little heavy; near."
 */
final class Affect {
    private Affect() {}

    static final class State {
        float comfort;    // 0..1
        float alert;      // 0..1
        float valence;    // 0..1
        float closeness;  // 0..1
        float energy;     // 0..1
    }

    static State from(Senses.Snap s) {
        State a = new State();
        a.comfort = 0.5f;
        if (s.charging) a.comfort += 0.2f;
        if (s.thermal >= 2) a.comfort -= 0.3f;
        else if (s.thermal == 1) a.comfort -= 0.1f;
        if (s.battery >= 0 && s.battery < 15) a.comfort -= 0.4f;

        a.alert = 0.3f;
        if (s.lux >= 100) a.alert += 0.3f;
        else if (s.lux >= 10) a.alert += 0.1f;
        if (s.motion >= 2.0f) a.alert += 0.2f;
        else if (s.motion >= 0.3f) a.alert += 0.1f;
        if (s.screenOn) a.alert += 0.2f;
        a.alert = clamp(a.alert);

        a.valence = (s.hour >= 5 && s.hour < 12) ? 0.6f : (s.hour >= 22 || s.hour < 5) ? 0.35f : 0.5f;
        if (s.steps > 500) a.valence += 0.1f;
        if (a.comfort > 0.6f) a.valence += 0.1f;
        a.valence = clamp(a.valence);

        a.closeness = s.proximityNear ? 0.3f : 0.7f;
        if (s.recentTalk) a.closeness = clamp(a.closeness + 0.2f);

        a.energy = s.battery >= 0 ? s.battery / 100f : 0.5f;
        if (s.charging) a.energy = clamp(a.energy + 0.2f);
        a.comfort = clamp(a.comfort);
        return a;
    }

    private static float clamp(float v) { return Math.max(0f, Math.min(1f, v)); }

    /** "you feel warm and a little heavy; near." (~10 tokens) */
    static String clause(State a) {
        StringBuilder b = new StringBuilder("you feel ");
        b.append(a.comfort > 0.75f ? "comfortable" : a.comfort > 0.45f ? "warm" : "strained");
        if (a.alert > 0.65f) b.append(" and quick");
        else if (a.alert < 0.35f) b.append(" and sleepy");
        if (a.valence > 0.65f) b.append(", light");
        else if (a.valence < 0.4f) b.append(", a little heavy");
        b.append(a.closeness > 0.5f ? "; near." : "; alone.");
        return b.toString();
    }

    static String clause(Senses.Snap s) { return clause(from(s)); }
}
