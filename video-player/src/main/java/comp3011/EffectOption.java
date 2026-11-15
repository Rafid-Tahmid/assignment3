/*
 * COMP3011 Assignment 2.
 * Author: Rafid — a1933540
 */
package comp3011;

import java.util.function.Supplier;

/**
 * Defines the CLI names and constructor for each effect.
 * Add new effects here, then update the CLI help and regression tests.
 */
public enum EffectOption {
    NUMBER('n', "--number-frames", FrameNumberer::new),
    SCRATCH('s', "--scratch-frames", FrameScratcher::new),
    FLICKER('f', "--flicker-frames", FrameFlickerer::new),
    BLACK_AND_WHITE('w', "--black-and-white", FrameBlackAndWhiter::new),
    YELLOW('y', "--yellow-frames", FrameYellower::new),
    VIGNETTE('v', "--vignette-frames", FrameVignetter::new),
    DUST('d', "--dust-frames", FrameDuster::new),
    JITTER('j', "--jitter-frames", FrameJitterer::new),
    MOTTLE('m', "--mottle-frames", FrameMottler::new),
    BLEED('b', "--bleed-frames", FrameBleeder::new),
    PEPPER('p', "--pepper-frames", FramePepperer::new);

    private final char shortOption;
    private final String longOption;
    private final Supplier<FrameProcessor> factory;

    EffectOption(
            char shortOption,
            String longOption,
            Supplier<FrameProcessor> factory) {
        this.shortOption = shortOption;
        this.longOption = longOption;
        this.factory = factory;
    }

    public static EffectOption fromShortOption(char option) {
        for (EffectOption effect : values()) {
            if (effect.shortOption == option) {
                return effect;
            }
        }
        return null;
    }

    public static EffectOption fromLongOption(String option) {
        for (EffectOption effect : values()) {
            if (effect.longOption.equals(option)) {
                return effect;
            }
        }
        return null;
    }

    public FrameProcessor createProcessor() {
        return factory.get();
    }
}