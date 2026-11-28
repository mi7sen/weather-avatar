# Weather Avatar

Android app and home-screen widget. It checks the weather at your location every hour, sends alerts, and shows an animated pixel avatar that says what to wear.

## Alerts (next 24 hours)
| Alert | Rule |
|---|---|
| Cool | Temperature below 13 °C |
| Cold | Temperature below 8 °C (high-priority alert) |
| Humidity | 75% or more |
| Wind | Steady wind over 40 km/h |
| Rain | Chance over 50% |
| Heat | 45 °C or more |
| Dust storm | PM10 1000 µg/m³ or more (avatar wears a mask) |

Each alert, the morning summary and the kids' outfit can be switched on or off in the app.

## Kids
Next school morning (Sunday to Thursday) at 07:00: below 13 °C jumper and zip hoodie, below 20 °C school jumper, else polo only.

## Updates
The app checks this repo's latest release when opened and shows an Update button.

- Morning summary at 07:00.
- New alerts between 23:00 and 07:00 wait for the morning summary.
- Thresholds live in `Rules` in `app/src/main/java/com/mi7sen/weatheravatar/Weather.kt`.

## Outfit order
Rain → Cold → Cool → Windy → Humid (if 24 °C or more) → Hot (above 28 °C) → Mild.

## Install
1. Open the latest release on this repo from your phone.
2. Download `WeatherAvatar.apk` and open it. Allow installs from this source.
3. Open the app. Allow location and notifications.
4. Set location to "Allow all the time".
5. Tap "Set battery: unrestricted".
6. Long-press the home screen → Widgets → Weather Avatar.

Weather data: [Open-Meteo](https://open-meteo.com) (free, no key).
