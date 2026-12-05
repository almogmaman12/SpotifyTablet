package com.almog.spotifytablet;

import org.json.JSONObject;
import org.json.JSONException;
import java.util.Locale;

/** Pure weather decoding and existing dashboard text formatting, independent of the Activity. */
final class WeatherReading {
    final double temperatureC;
    final String description, iconUrl;

    private WeatherReading(double temperatureC, String description, String iconUrl) {
        this.temperatureC = temperatureC;
        this.description = description;
        this.iconUrl = iconUrl;
    }

    static WeatherReading parse(String response) throws JSONException {
        JSONObject current = new JSONObject(response).getJSONObject("current");
        JSONObject condition = current.getJSONObject("condition");
        String desc = condition.getString("text");
        switch (desc.toLowerCase(Locale.ROOT)) {
            case "clear": case "sunny": desc = "בהיר"; break;
            case "partly cloudy": case "partlycloudy": desc = "חלקית מעונן"; break;
            case "cloudy": desc = "מעונן"; break;
            case "mist": desc = "ערפל"; break;
            case "rain": desc = "גשם"; break;
            case "snow": desc = "שלג"; break;
            default: break;
        }
        return new WeatherReading(current.getDouble("temp_c"), desc, "https:" + condition.getString("icon"));
    }

    String longLabel() { return "|   " + description + "  •  " + Math.round(temperatureC) + "°"; }
    String shortLabel() { return Math.round(temperatureC) + "°C • " + description; }
}
