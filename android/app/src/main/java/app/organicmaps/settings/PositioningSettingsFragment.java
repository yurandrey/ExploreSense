package app.organicmaps.settings;

import android.annotation.SuppressLint;
import android.content.Context;
import android.location.Location;
import app.organicmaps.sdk.util.LocationUtils;
import app.organicmaps.sdk.util.PowerManagment;
import app.organicmaps.util.PaletteAlertDialogBuilder;
import android.os.Bundle;
import android.view.View;
import androidx.annotation.Keep;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.preference.Preference;
import androidx.preference.ListPreference;
import androidx.preference.TwoStatePreference;
import app.organicmaps.MwmApplication;
import app.organicmaps.R;
import app.organicmaps.sdk.location.LocationHelper;
import app.organicmaps.sdk.location.LocationUpdateInterval;
import app.organicmaps.sdk.util.Config;

@Keep
public final class PositioningSettingsFragment extends BaseXmlSettingsFragment
{
  @Override protected int getXmlResources() { return R.xml.prefs_positioning; }

  @Override
  public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState)
  {
    super.onViewCreated(view, savedInstanceState);
    initLocationInterval();
    initPlayServicesPrefsCallbacks();
    getPreference("exploresense_phone_sensors").setOnPreferenceClickListener(pref -> {
      PhoneSensorsDialog.show(requireContext());
      return true;
    });
    getPreference("exploresense_gnss_diagnostics").setOnPreferenceClickListener(pref -> {
      showGnssDiagnostics();
      return true;
    });
  }

  private void initLocationInterval()
  {
    final ListPreference pref = getPreference("exploresense_location_interval");
    int[] options = LocationUpdateInterval.optionsMillis();
    CharSequence[] entries = new CharSequence[options.length];
    CharSequence[] values = new CharSequence[options.length];
    for (int i = 0; i < options.length; ++i)
    {
      entries[i] = getString(R.string.es_location_interval_value, options[i] / 1000.0, 1000.0 / options[i]);
      values[i] = Integer.toString(options[i]);
    }
    pref.setEntries(entries);
    pref.setEntryValues(values);
    pref.setValue(Integer.toString(Config.getLocationUpdateIntervalMs()));
    pref.setSummaryProvider(ListPreference.SimpleSummaryProvider.getInstance());
    // ListPreference must not set a dialog message: it replaces the list content.
    pref.setOnPreferenceChangeListener((preference, value) -> {
      Config.setLocationUpdateIntervalMs(Integer.parseInt(value.toString()));
      MwmApplication.from(requireContext()).getLocationHelper().applyLocationUpdateInterval();
      return true;
    });
  }

  private void initPlayServicesPrefsCallbacks()
  {
    final Preference pref = findPreference(getString(R.string.pref_play_services));
    if (pref == null)
      return;

    if (!MwmApplication.from(requireContext())
             .getLocationProviderFactory()
             .isGoogleLocationAvailable(requireActivity().getApplicationContext()))
    {
      pref.setVisible(false);
    }
    else
    {
      pref.setEnabled(true);
      ((TwoStatePreference) pref).setChecked(Config.useGoogleServices());
      pref.setOnPreferenceChangeListener(new Preference.OnPreferenceChangeListener() {
        @SuppressLint("MissingPermission")
        @Override
        public boolean onPreferenceChange(@NonNull Preference preference, Object newValue)
        {
          final LocationHelper locationHelper = MwmApplication.from(requireContext()).getLocationHelper();
          boolean oldVal = Config.useGoogleServices();
          boolean newVal = (Boolean) newValue;
          if (oldVal != newVal)
          {
            Config.setUseGoogleService(newVal);
            locationHelper.refreshLocationProvider();
          }
          return true;
        }
      });
    }
  }

  @Override
  public void onResume()
  {
    super.onResume();
    getPreference("exploresense_gnss_diagnostics").setVisible(DebugSettings.isEnabled(requireContext()));
    getPreference("exploresense_measurement_diagnostics").setVisible(DebugSettings.isEnabled(requireContext()));
  }

  private void showGnssDiagnostics()
  {
    if (!isResumed()) return;
    Context context = requireContext();
    LocationHelper helper = MwmApplication.from(context).getLocationHelper();
    Location fix = helper.getSavedLocation();
    String age = fix == null ? "—" : Math.max(0L,
        (android.os.SystemClock.elapsedRealtimeNanos() - fix.getElapsedRealtimeNanos()) / 1_000_000_000L) + " s";
    String source = fix == null ? "—" : app.organicmaps.maplayer.LocationSourceLabel.describe(context, fix.getProvider());
    String yes = getString(R.string.es_diagnostic_yes);
    String no = getString(R.string.es_diagnostic_no);
    int visible = helper.getSatellitesVisible();
    int used = helper.getSatellitesUsed();
    String message = getString(R.string.es_gnss_diagnostics_details,
        LocationUtils.areLocationServicesTurnedOn(context) ? yes : no,
        LocationUtils.checkFineLocationPermission(context) ? yes : no,
        helper.isActive() ? yes : no, helper.getProviderName(), source, age,
        visible < 0 ? "—" : Integer.toString(visible),
        used < 0 ? "—" : Integer.toString(used),
        PowerManagment.isSystemPowerSaveMode(context) ? yes : no);
    message += "\n" + getString(R.string.es_gnss_agps_status, Config.isAgpsEnabled() ? yes : no);
    message += "\n" + getString(R.string.es_gnss_fix_counts, helper.getReceivedFixes(), helper.getAcceptedFixes());
    message += "\n" + getString(R.string.es_gnss_subscription, helper.getRegisteredProviders(),
        helper.isGnssCallbackRegistered() ? yes : no, helper.isGnssStarted() ? yes : no);
    long actualInterval = helper.getLastFixIntervalMs();
    String actual = actualInterval < 0 ? "—" :
        getString(R.string.es_gnss_interval_ms, actualInterval);
    message += "\n" + getString(R.string.es_gnss_interval_diagnostics, helper.getRequestedIntervalMs(), actual);
    for (app.organicmaps.sdk.location.ProviderDiagnostics.Stats stats : helper.getProviderDiagnostics())
    {
      String interval = stats.intervalNs < 0 ? "—" :
          getString(R.string.es_gnss_interval_ms, stats.intervalNs / 1_000_000L);
      String accuracy = Float.isNaN(stats.accuracyM) ? "—" :
          getString(R.string.es_provider_accuracy, stats.accuracyM);
      String providerAge = stats.lastFixNs < 0 ? "—" :
          getString(R.string.es_panel_seconds, Math.max(0,
              (android.os.SystemClock.elapsedRealtimeNanos() - stats.lastFixNs) / 1_000_000_000L));
      message += "\n\n" + getString(R.string.es_provider_stats,
          app.organicmaps.maplayer.LocationSourceLabel.describe(context, stats.provider),
          stats.received, stats.accepted, interval, accuracy, providerAge);
    }
    final String diagnostics = message;
    new PaletteAlertDialogBuilder(context)
        .setTitle(R.string.es_gnss_diagnostics)
        .setMessage(message)
        .setNeutralButton(R.string.es_gnss_refresh, (dialog, which) ->
            requireView().post(this::showGnssDiagnostics))
        .setNegativeButton(R.string.es_gnss_copy, (dialog, which) -> {
          android.content.ClipboardManager clipboard = (android.content.ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
          if (clipboard != null)
            clipboard.setPrimaryClip(android.content.ClipData.newPlainText("GNSS diagnostics", diagnostics));
        })
        .setPositiveButton(android.R.string.ok, null)
        .show();
  }
}
