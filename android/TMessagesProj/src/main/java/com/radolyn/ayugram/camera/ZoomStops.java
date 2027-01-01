/*

 This is the source code of exteraGram for Android.

 We do not and cannot prevent the use of our code,
 but be respectful and credit the original author.

 Copyright @exteraGram, 2022-2026

 Licensed under the GNU GPL v. 3 or later, with the additional terms
 in ADDITIONAL_TERMS.md at the root of the repository.

*/

package com.radolyn.ayugram.camera;

import org.telegram.messenger.Utilities;

import java.util.ArrayList;

/** The numbers of the zoom slider: the lenses of the phone and round steps between them. */
final class ZoomStops {
    private static final float EPSILON = 0.0001f;
    private static final float[] NO_RATIOS = new float[0];
    private static final float[] SNAP_RATIOS = {
            1.0f, 2.0f, 3.0f, 4.0f, 5.0f, 6.0f, 7.0f, 8.0f, 10.0f, 12.0f, 15.0f, 20.0f
    };
    private static final float[] MARKETED_RATIOS = {2.0f, 3.0f, 5.0f, 10.0f};
    private static final float[] ROUND_RATIOS = {1.5f, 2.0f, 3.0f, 5.0f, 10.0f, 15.0f, 20.0f, 30.0f};
    private static final float[] RULER_LADDER = {1.0f, 2.0f, 5.0f, 10.0f, 30.0f};
    private static final float SNAP_TOLERANCE_BELOW = 0.03f;
    private static final float SNAP_TOLERANCE_ABOVE = 0.10f;
    private static final float MARKETED_TOLERANCE = 0.12f;
    private static final float MIN_TELEPHOTO_RATIO = 1.15f;
    private static final float REACH_FACTOR = 2.0f;
    private static final double MIN_GAP_OCTAVES = 2.0;
    private static final double MIN_RULER_OCTAVES = 0.55;
    private static final int TARGET_TOGGLE_STOPS = 4;
    /** Four numbers fit beside the record controls of a narrow phone. */
    private static final int MAX_TOGGLE_STOPS = 4;

    private ZoomStops() {
    }

    /** The numbers for a side of the device, its own lenses among them. */
    static float[] of(Lenses lenses, boolean front, float min, float max) {
        float[] optical = new float[lenses == null ? 0 : lenses.stops.length];
        for (int i = 0; i < optical.length; i++) optical[i] = lenses.stops[i].zoom;
        return buildToggleStops(front, min, max, optical);
    }

    static float[] buildToggleStops(boolean front, float min, float max, float[] opticalRatios) {
        float[] telephotoRatios = telephotoRatios(opticalRatios, max);
        if (telephotoRatios.length == 0) {
            return boundStops(
                    front ? new float[]{min, 1.0f, 2.0f} : new float[]{min, 1.0f, 2.0f, 5.0f},
                    min, max, false);
        }
        ArrayList<Float> stops = new ArrayList<>(MAX_TOGGLE_STOPS + 1);
        if (min < 1.0f - EPSILON) {
            addDistinctStop(stops, min);
        }
        addDistinctStop(stops, Utilities.clamp(1.0f, max, min));
        for (float ratio : telephotoRatios) {
            addDistinctStop(stops, ratio);
        }
        fillWideGaps(stops);
        addReachStop(stops, telephotoRatios[telephotoRatios.length - 1], max);
        dropCrowdedStops(stops);
        return toArray(stops);
    }

    static float[] buildRulerStops(float min, float max, float[] toggleStops) {
        ArrayList<Float> stops = new ArrayList<>(toggleStops.length + RULER_LADDER.length + 2);
        addDistinctStop(stops, min);
        for (float stop : toggleStops) {
            addDistinctStop(stops, Utilities.clamp(stop, max, min));
        }
        addDistinctStop(stops, max);
        for (float candidate : RULER_LADDER) {
            if (candidate < min - EPSILON || candidate > max + EPSILON) {
                continue;
            }
            if (nearestOctaveDistance(stops, candidate) < MIN_RULER_OCTAVES) {
                continue;
            }
            addDistinctStop(stops, candidate);
        }
        return toArray(stops);
    }

    private static float[] telephotoRatios(float[] opticalRatios, float max) {
        if (opticalRatios == null || opticalRatios.length == 0) {
            return NO_RATIOS;
        }
        ArrayList<Float> ratios = new ArrayList<>(opticalRatios.length);
        for (float ratio : opticalRatios) {
            if (ratio >= MIN_TELEPHOTO_RATIO && ratio <= max + EPSILON) {
                addDistinctStop(ratios, ratio);
            }
        }
        return toArray(ratios);
    }

    private static void fillWideGaps(ArrayList<Float> stops) {
        while (stops.size() < TARGET_TOGGLE_STOPS) {
            int widestIndex = -1;
            double widestGap = MIN_GAP_OCTAVES;
            for (int i = 1; i < stops.size(); i++) {
                double gap = octaves(stops.get(i - 1), stops.get(i));
                if (gap > widestGap) {
                    widestGap = gap;
                    widestIndex = i;
                }
            }
            if (widestIndex < 0) {
                return;
            }
            float candidate = chooseRoundRatio(stops.get(widestIndex - 1), stops.get(widestIndex));
            if (candidate <= 0.0f) {
                return;
            }
            int size = stops.size();
            addDistinctStop(stops, candidate);
            if (stops.size() == size) {
                return;
            }
        }
    }

    private static float chooseRoundRatio(float lower, float upper) {
        double target = Math.sqrt((double) lower * upper);
        float best = 0.0f;
        double bestDistance = Double.MAX_VALUE;
        for (float candidate : ROUND_RATIOS) {
            if (candidate <= lower + EPSILON || candidate >= upper - EPSILON) {
                continue;
            }
            double distance = Math.abs(octaves(candidate, (float) target));
            if (distance < bestDistance) {
                bestDistance = distance;
                best = candidate;
            }
        }
        return best;
    }

    private static void addReachStop(ArrayList<Float> stops, float topTelephoto, float max) {
        if (stops.size() >= TARGET_TOGGLE_STOPS || stops.isEmpty()) {
            return;
        }
        float reach = snapToNiceRatio(topTelephoto * REACH_FACTOR);
        if (reach > max + EPSILON || reach <= stops.get(stops.size() - 1) + EPSILON) {
            return;
        }
        addDistinctStop(stops, reach);
    }

    private static void dropCrowdedStops(ArrayList<Float> stops) {
        while (stops.size() > MAX_TOGGLE_STOPS) {
            int tightestIndex = -1;
            double tightestGap = Double.MAX_VALUE;
            for (int i = 1; i < stops.size() - 1; i++) {
                if (stops.get(i) == 1.0f) continue;
                double gap = octaves(stops.get(i - 1), stops.get(i));
                if (gap < tightestGap) {
                    tightestGap = gap;
                    tightestIndex = i;
                }
            }
            if (tightestIndex < 0) {
                return;
            }
            stops.remove(tightestIndex);
        }
    }

    private static float snapToNiceRatio(float ratio) {
        if (!Float.isFinite(ratio) || ratio <= 0.0f) {
            return 0.0f;
        }
        float best = 0.0f;
        float bestDistance = Float.MAX_VALUE;
        for (float candidate : MARKETED_RATIOS) {
            float distance = Math.abs(candidate - ratio) / ratio;
            if (distance <= MARKETED_TOLERANCE && distance < bestDistance) {
                bestDistance = distance;
                best = candidate;
            }
        }
        if (best > 0.0f) {
            return best;
        }
        for (float candidate : SNAP_RATIOS) {
            float offset = (candidate - ratio) / ratio;
            if (offset < -SNAP_TOLERANCE_BELOW || offset > SNAP_TOLERANCE_ABOVE) {
                continue;
            }
            float distance = Math.abs(offset);
            if (distance < bestDistance) {
                bestDistance = distance;
                best = candidate;
            }
        }
        return best > 0.0f ? best : Math.round(ratio * 10.0f) / 10.0f;
    }

    private static double nearestOctaveDistance(ArrayList<Float> stops, float value) {
        double nearest = Double.MAX_VALUE;
        for (int i = 0; i < stops.size(); i++) {
            nearest = Math.min(nearest, Math.abs(octaves(stops.get(i), value)));
        }
        return nearest;
    }

    private static double octaves(float from, float to) {
        if (from <= 0.0f || to <= 0.0f) {
            return 0.0;
        }
        return Math.log((double) to / from) / Math.log(2.0);
    }

    private static float[] boundStops(float[] source, float min, float max, boolean includeEndpoints) {
        ArrayList<Float> result = new ArrayList<>(source.length + 2);
        if (includeEndpoints) {
            addDistinctStop(result, min);
        }
        for (float value : source) {
            if (value <= 0.0f || !Float.isFinite(value)) {
                continue;
            }
            if (value < min - EPSILON) {
                if (!includeEndpoints) {
                    addDistinctStop(result, min);
                }
            } else if (value <= max + EPSILON) {
                addDistinctStop(result, Utilities.clamp(value, max, min));
            }
        }
        if (includeEndpoints) {
            addDistinctStop(result, max);
        }
        return toArray(result);
    }

    private static void addDistinctStop(ArrayList<Float> values, float value) {
        if (value <= 0.0f || !Float.isFinite(value)) {
            return;
        }
        for (int i = 0; i < values.size(); i++) {
            float existing = values.get(i);
            if (Math.abs(existing - value) <= EPSILON) {
                return;
            }
            if (existing > value) {
                values.add(i, value);
                return;
            }
        }
        values.add(value);
    }

    private static float[] toArray(ArrayList<Float> values) {
        float[] result = new float[values.size()];
        for (int i = 0; i < result.length; i++) {
            result[i] = values.get(i);
        }
        return result;
    }
}
