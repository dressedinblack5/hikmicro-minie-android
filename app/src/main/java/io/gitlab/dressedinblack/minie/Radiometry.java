package io.gitlab.dressedinblack.minie;

/**
 * Approximate radiometric corrections on top of the firmware's linear
 * counts-to-degC map. The sensor's spectral response is unknown, so this uses
 * a band-effective 10 um Planck curve: good enough to order readings, not a
 * calibrated radiometer.
 */
final class Radiometry {

    private static final double LAMBDA_M = 10e-6;
    private static final double LAMBDA5 = Math.pow(LAMBDA_M, 5);
    /** Second radiation constant, m*K. */
    private static final double C2 = 1.4388e-2;
    private static final double KELVIN = 273.15;

    /** User-tunable correction inputs; shared by reference with the view. */
    static final class Settings {
        boolean enabled;
        float emissivity = 0.95f;
        float reflectedC = 20f;
        float distanceM = 1f;
        float humidity = 0.5f;
        float offsetC;

        Settings copy() {
            Settings s = new Settings();
            s.enabled = enabled;
            s.emissivity = emissivity;
            s.reflectedC = reflectedC;
            s.distanceM = distanceM;
            s.humidity = humidity;
            s.offsetC = offsetC;
            return s;
        }
    }

    private Radiometry() {
    }

    /** Corrects one firmware temperature; NaN passes through untouched. */
    static float correct(float tC, Settings s) {
        if (Float.isNaN(tC)) return tC;
        if (!s.enabled) return tC + s.offsetC;
        double e = Math.max(0.01, Math.min(1.0, s.emissivity));
        double tau = transmittance(s.distanceM, s.humidity);
        // Reflected background and atmosphere share the reflected temperature:
        // the UI has one ambient input, and both are near scene ambient anyway.
        double lAmbient = planckK(s.reflectedC + KELVIN);
        double lObj = (planckK(tC + KELVIN) - (1 - e) * lAmbient - (1 - tau) * lAmbient)
                / (e * tau);
        if (lObj <= 0) return tC + s.offsetC;
        return (float) (inversePlanck(lObj) - KELVIN + s.offsetC);
    }

    /** Rough LWIR attenuation: 0.05-0.25 % per metre, growing with humidity. */
    static double transmittance(double distanceM, double humidity) {
        double alpha = (0.5 + 2.0 * Math.max(0, Math.min(1, humidity))) / 1000.0;
        return Math.exp(-Math.max(0, distanceM) * alpha);
    }

    static double planckK(double kelvin) {
        return 1.0 / (LAMBDA5 * (Math.exp(C2 / (LAMBDA_M * kelvin)) - 1.0));
    }

    static double inversePlanck(double radiance) {
        double lo = 100, hi = 2000;
        for (int i = 0; i < 60; i++) {
            double mid = (lo + hi) / 2;
            if (planckK(mid) > radiance) hi = mid;
            else lo = mid;
        }
        return (lo + hi) / 2;
    }
}
