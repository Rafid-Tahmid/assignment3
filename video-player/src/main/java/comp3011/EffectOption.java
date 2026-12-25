// Maps each effect's short and long flags to its label and processor.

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
    NUMBER('n', "--number-frames", "Frame numbers", FrameNumberer::new),
    SCRATCH('s', "--scratch-frames", "Film scratches", FrameScratcher::new),
    FLICKER('f', "--flicker-frames", "Flicker", FrameFlickerer::new),
    BLACK_AND_WHITE('w', "--black-and-white", "Black and white", FrameBlackAndWhiter::new),
    YELLOW('y', "--yellow-frames", "Warm tint", FrameYellower::new),
    VIGNETTE('v', "--vignette-frames", "Vignette", FrameVignetter::new),
    DUST('d', "--dust-frames", "Dust", FrameDuster::new),
    JITTER('j', "--jitter-frames", "Jitter", FrameJitterer::new),
    MOTTLE('m', "--mottle-frames", "Film mottling", FrameMottler::new),
    BLEED('b', "--bleed-frames", "Light bleed", FrameBleeder::new),
    PEPPER('p', "--pepper-frames", "Dark specks", FramePepperer::new);

    private final char shortOption;
    private final String longOption;
    private final String label;
    private final Supplier<FrameProcessor> factory;

    EffectOption(
            char shortOption,
            String longOption,
            String label,
            Supplier<FrameProcessor> factory) {
        this.shortOption = shortOption;
        this.longOption = longOption;
        this.label = label;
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

    public String label() {
        return label;
    }
}
