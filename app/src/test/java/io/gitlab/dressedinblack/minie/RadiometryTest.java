package io.gitlab.dressedinblack.minie;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class RadiometryTest {

    private static Radiometry.Settings settings(float emissivity, float reflectedC,
                                                float distanceM, float humidity) {
        Radiometry.Settings s = new Radiometry.Settings();
        s.enabled = true;
        s.emissivity = emissivity;
        s.reflectedC = reflectedC;
        s.distanceM = distanceM;
        s.humidity = humidity;
        return s;
    }

    @Test
    public void planckRoundTrips() {
        for (double kelvin : new double[]{250, 300, 373.15, 450}) {
            assertEquals(kelvin, Radiometry.inversePlanck(Radiometry.planckK(kelvin)), 0.01);
        }
    }

    @Test
    public void perfectEmissivityAtZeroDistanceIsIdentity() {
        Radiometry.Settings s = settings(1f, 20f, 0f, 0.5f);
        assertEquals(37.5f, Radiometry.correct(37.5f, s), 0f);
        assertEquals(-12.25f, Radiometry.correct(-12.25f, s), 0f);
    }

    @Test
    public void recoversObjectTemperatureBehindReflectedBackground() {
        float objectC = 10f, reflectedC = 100f, emissivity = 0.5f;
        double lObj = Radiometry.planckK(objectC + 273.15);
        double lRefl = Radiometry.planckK(reflectedC + 273.15);
        double lApp = emissivity * lObj + (1 - emissivity) * lRefl;
        float apparentC = (float) (Radiometry.inversePlanck(lApp) - 273.15);
        assertTrue(apparentC > objectC);
        float corrected = Radiometry.correct(apparentC, settings(emissivity, reflectedC, 0f, 0.5f));
        assertEquals(objectC, corrected, 0.02f);
    }

    @Test
    public void recoversObjectTemperatureThroughHumidAir() {
        float objectC = 80f, reflectedC = 20f, emissivity = 0.8f, distanceM = 10f, humidity = 0.7f;
        double tau = Radiometry.transmittance(distanceM, humidity);
        double lObj = Radiometry.planckK(objectC + 273.15);
        double lAmb = Radiometry.planckK(reflectedC + 273.15);
        double lApp = emissivity * tau * lObj + (1 - emissivity) * lAmb + (1 - tau) * lAmb;
        float apparentC = (float) (Radiometry.inversePlanck(lApp) - 273.15);
        float corrected = Radiometry.correct(apparentC, settings(emissivity, reflectedC, distanceM, humidity));
        assertEquals(objectC, corrected, 0.05f);
    }

    @Test
    public void nanPassesThrough() {
        assertTrue(Float.isNaN(Radiometry.correct(Float.NaN, settings(0.9f, 20f, 1f, 0.5f))));
    }

    @Test
    public void offsetAppliesWithCorrectionOff() {
        Radiometry.Settings s = new Radiometry.Settings();
        s.offsetC = 5f;
        assertEquals(25f, Radiometry.correct(20f, s), 0f);
    }

    @Test
    public void unphysicalRadianceFallsBackToFirmwarePlusOffset() {
        Radiometry.Settings s = settings(0.01f, 200f, 0f, 0.5f);
        s.offsetC = 3f;
        assertEquals(-37f, Radiometry.correct(-40f, s), 0f);
    }
}
