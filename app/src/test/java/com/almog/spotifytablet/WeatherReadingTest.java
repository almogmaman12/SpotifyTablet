package com.almog.spotifytablet;

import org.junit.Test;
import static org.junit.Assert.*;

public class WeatherReadingTest {
    @Test public void preservesExistingHebrewLabelsAndIcon() throws Exception {
        WeatherReading r = WeatherReading.parse("{\"current\":{\"temp_c\":21.6,\"condition\":{\"text\":\"Partly cloudy\",\"icon\":\"//example.org/icon.png\"}}}");
        assertEquals("|   חלקית מעונן  •  22°", r.longLabel());
        assertEquals("22°C • חלקית מעונן", r.shortLabel());
        assertEquals("https://example.org/icon.png", r.iconUrl);
    }
    @Test public void keepsUnrecognizedConditionAndRounding() throws Exception {
        WeatherReading r = WeatherReading.parse("{\"current\":{\"temp_c\":-1.6,\"condition\":{\"text\":\"Fog\",\"icon\":\"//example.org/f.png\"}}}");
        assertEquals("-2°C • Fog", r.shortLabel());
    }
}
