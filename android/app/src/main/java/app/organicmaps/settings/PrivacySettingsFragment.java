package app.organicmaps.settings;
import android.annotation.SuppressLint;
import android.os.Bundle;
import android.view.View;
import androidx.annotation.Keep;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.preference.Preference;
import androidx.preference.ListPreference;
import androidx.work.WorkManager;
import androidx.preference.TwoStatePreference;
import app.organicmaps.MwmApplication;
import app.organicmaps.R;
import app.organicmaps.sdk.location.LocationHelper;
import app.organicmaps.sdk.location.LocationUpdateInterval;
import app.organicmaps.sdk.search.SearchRecents;
import app.organicmaps.sdk.util.Config;
import app.organicmaps.sdk.util.ExploreNetworkPolicy;

@Keep
public class PrivacySettingsFragment extends BaseXmlSettingsFragment
{
  @Override
  protected int getXmlResources()
  {
    return R.xml.prefs_privacy;
  }

  @Override
  public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState)
  {
    super.onViewCreated(view, savedInstanceState);
    initNetworkMode();
    initAgpsPreference();
    initLocationInterval();
    initCombinedLocation();
    initPlayServicesPrefsCallbacks();
    initSearchPrivacyPrefsCallbacks();
  }

  private void initNetworkMode()
  {
    final ListPreference pref = getPreference("exploresense_network_mode_ui");
    pref.setEntries(new CharSequence[] {getString(R.string.es_network_offline),
        getString(R.string.es_network_downloads), getString(R.string.es_network_full)});
    pref.setEntryValues(new CharSequence[] {"offline", "downloads", "full"});
    pref.setValue(ExploreNetworkPolicy.getMode().value);
    pref.setSummary(pref.getEntry());
    pref.setOnPreferenceChangeListener((preference, value) -> {
      final ExploreNetworkPolicy.Mode next = ExploreNetworkPolicy.Mode.fromValue(value.toString());
      ExploreNetworkPolicy.setMode(next);
      if (!ExploreNetworkPolicy.allowsOnlineFeatures())
        WorkManager.getInstance(requireContext()).cancelUniqueWork("UploadOsmChanges");
      final int index = pref.findIndexOfValue(next.value);
      if (index >= 0)
        pref.setSummary(pref.getEntries()[index]);
      final Preference combined = findPreference("exploresense_combined_location");
      if (combined != null)
        combined.setEnabled(next == ExploreNetworkPolicy.Mode.DOWNLOADS);
      final Preference play = findPreference(getString(R.string.pref_play_services));
      if (play != null)
        play.setEnabled(ExploreNetworkPolicy.allowsOnlineFeatures());
      MwmApplication.from(requireContext()).getLocationHelper().refreshLocationProvider();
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

  private void initCombinedLocation()
  {
    final TwoStatePreference pref = getPreference("exploresense_combined_location");
    pref.setChecked(Config.isCombinedLocationEnabled());
    pref.setEnabled(ExploreNetworkPolicy.getMode() == ExploreNetworkPolicy.Mode.DOWNLOADS);
    pref.setOnPreferenceChangeListener((preference, value) -> {
      Config.setCombinedLocationEnabled((Boolean) value);
      MwmApplication.from(requireContext()).getLocationHelper().refreshLocationProvider();
      return true;
    });
  }

  private void initAgpsPreference()
  {
    final TwoStatePreference pref = getPreference("exploresense_agps");
    pref.setChecked(Config.isAgpsEnabled());
    pref.setOnPreferenceChangeListener((preference, value) -> {
      final boolean enabled = (Boolean) value;
      Config.setAgpsEnabled(enabled);
      final LocationHelper helper = MwmApplication.from(requireContext()).getLocationHelper();
      if (enabled && helper.isActive())
        helper.checkForAgpsUpdates();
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
      pref.setEnabled(ExploreNetworkPolicy.allowsOnlineFeatures());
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

  private void initSearchPrivacyPrefsCallbacks()
  {
    final Preference pref = findPreference(getString(R.string.pref_search_history));
    if (pref == null)
      return;

    final boolean isHistoryEnabled = Config.isSearchHistoryEnabled();
    ((TwoStatePreference) pref).setChecked(isHistoryEnabled);
    pref.setOnPreferenceChangeListener((preference, newValue) -> {
      boolean newVal = (Boolean) newValue;
      if (newVal != Config.isSearchHistoryEnabled())
      {
        Config.setSearchHistoryEnabled(newVal);
        if (newVal)
          SearchRecents.refresh();
        else
          SearchRecents.clear();
      }
      return true;
    });
  }
}
