package org.phoenixpersonal.gr.palette;

/** Critical damping keeps a unit step within its endpoints. All rates are per second. */
final class PaletteSpring {
    static final double DEFAULT_FREQUENCY = 31;
    private final double frequency;
    private final double rest;
    private double value;
    private double target;
    private double velocity;

    PaletteSpring(boolean open) {
        this(open ? 1 : 0, .002);
    }

    PaletteSpring(double value, double rest) {
        this(value, rest, DEFAULT_FREQUENCY);
    }

    PaletteSpring(double value, double rest, double frequency) {
        this.rest = rest;
        this.frequency = frequency;
        jump(value);
    }

    double value() { return value; }
    double velocity() { return velocity; }
    boolean settled() { return value == target && velocity == 0; }

    void retarget(boolean open) { retarget(open ? 1.0 : 0.0); }

    void retarget(double next) { target = next; }

    void jump(boolean open) { jump(open ? 1.0 : 0.0); }

    void jump(double next) {
        value = target = next;
        velocity = 0;
    }

    static double elapsedSeconds(long now, long previous) {
        return Math.min(.05, Math.max(0, now - previous) / 1_000_000_000d);
    }

    void advance(double seconds) {
        // Closed form of y'' + 2*w*y' + w*w*y = 0, with y = value - target.
        double offset = value - target;
        double slope = velocity + frequency * offset;
        double decay = Math.exp(-frequency * seconds);
        value = target + (offset + slope * seconds) * decay;
        velocity = (velocity - frequency * slope * seconds) * decay;
        if (Math.abs(value - target) <= rest && Math.abs(velocity) <= rest * frequency) jump(target);
    }
}
