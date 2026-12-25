# ExploreSense regional offline weather and barometer correction

Status: design proposal, not an implemented weather downloader. Keep V0.2 focused on measurements and the outstanding coverage transition defect. Weather integration is planned for the data/layers workstream. No new HTTP access or external sensor adapters in this change.

## Data

Use documented noncommercial weather APIs subject to their usage limits and attribution requirements; start with Open-Meteo. Download a user-selected region and time horizon (1–7 days, default 7), not each live location. Use explicit configured downloads and background updates only for requested regional data. A provider can see requested region/grid coordinates and IP; never send routes, position history, personal identifiers or measurements. Quantize requests to grid locations. The existing map-specific HTTP policy must not be bypassed: design a separate purpose-scoped, allowlisted weather client when implementing the downloader. No scraping Ventusky, paid-only tiles, embedded accounts or proprietary assets.

Store numerical gridded fields, coordinates, units, valid UTC timestamps, model/provider, model run when available, download time, missing values and spatial coverage. Keep observed values and model forecasts distinct. Interpolate valid points only, do not extrapolate outside the downloaded region or forecast horizon. Allow deletion and update of individual regions. Estimate download/storage cost before loading, avoid excessive requests, enforce provider limits; evaluate bulk openly licensed numerical model products for large grids rather than many individual forecast calls.

## Barometer

Three reference modes: standard 101325 Pa, explicit manual calibration, and opt-in weather reference. Use pressure_msl (not surface_pressure) at current location and valid time, interpolated from cached regional data. No per-fix network request. Keep manual reference separately, never silently overwrite it. Weather reference must include source, forecast valid time, download time and uncertainty where known. Mark stale reference clearly; if unavailable, show missing automatic altitude or explicitly labeled last reference rather than falsely reporting current correction. Retain raw pressure and ISA altitude separately. Forecast error 1 hPa corresponds to approximately 8.3 m near sea level; model temperature/profile mismatch adds error. At 2 hPa reference error expect roughly 17 m before sensor and temperature errors. Do not equate automatic barometric altitude with surveyed or GNSS ellipsoidal altitude. Later support hypsometric correction with appropriate air-column temperature data, geoid conversion and DEM comparison. Calibration mode selection and real weather data feed still pending.

## Prioritized fields and views

- Surface weather: temperature, apparent temperature, humidity, dew point, precipitation probability/rate/accumulation/type, wind vector and gusts, MSL pressure/isobars, low/mid/high clouds, visibility, snow depth, freezing level, CAPE (not a guaranteed thunderstorm forecast).
- Later: wind/temperature at height and pressure levels, geopotential height, soil moisture/temperature, UV and solar radiation, marine waves/currents/temperature, model comparison and ensemble spread. Radar and satellite observations require separate source/license/refresh and are not an offline forecast substitute.
- Shared layers: color fill, contour lines, wind arrows/optional animated particles, time slider, point forecasts and graphs, profile along route with ETA, warning thresholds with clear forecast uncertainty and validity. Disable expensive animation when hidden. Preserve offline map functionality and attribution.

References: https://open-meteo.com/en/docs ; https://github.com/open-meteo/open-meteo/blob/main/openapi/forecast.yml ; https://www.ventusky.com/help ; https://my.ventusky.com/guide/help/user-guide-7/ .
