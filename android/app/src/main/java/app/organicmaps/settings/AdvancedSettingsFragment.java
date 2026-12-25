package app.organicmaps.settings;
import androidx.annotation.Keep;

import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.View;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.preference.Preference;
import androidx.preference.PreferenceManager;
import androidx.preference.TwoStatePreference;
import app.organicmaps.R;
import app.organicmaps.dialog.CustomMapServerDialog;
import app.organicmaps.sdk.Framework;
import app.organicmaps.sdk.util.log.LogsManager;
import app.organicmaps.util.Utils;

@Keep
public class AdvancedSettingsFragment extends BaseXmlSettingsFragment
{
  @Override
  protected int getXmlResources()
  {
    return R.xml.prefs_advanced;
  }

  @Override
  public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState)
  {
    super.onViewCreated(view, savedInstanceState);

    initLoggingEnabledPrefsCallbacks();
    initDebugFunctions();
    initOpenExternalLinksPrefsCallback();
    initCustomMapDownloadUrlPrefsCallbacks();
  }

  @Override
  public boolean onPreferenceTreeClick(Preference preference)
  {
    final String key = preference.getKey();
    if (key == null)
      return super.onPreferenceTreeClick(preference);

    if (key.equals(getString(R.string.pref_open_external_links)))
    {
      final Intent intent = new Intent(Settings.ACTION_APP_OPEN_BY_DEFAULT_SETTINGS);
      intent.setData(Uri.fromParts("package", requireContext().getPackageName(), null));
      startActivity(intent);
    }
    return super.onPreferenceTreeClick(preference);
  }

  private void initDebugFunctions()
  {
    TwoStatePreference enabled = getPreference(DebugSettings.KEY);
    Preference logging = getPreference(getString(R.string.pref_enable_logging));
    enabled.setChecked(DebugSettings.isEnabled(requireContext()));
    logging.setVisible(enabled.isChecked());
    if (!enabled.isChecked() && LogsManager.INSTANCE.isFileLoggingEnabled())
    {
      LogsManager.INSTANCE.setFileLoggingEnabled(false);
      ((TwoStatePreference) logging).setChecked(false);
    }
    enabled.setOnPreferenceChangeListener((pref, value) -> {
      boolean visible = (Boolean) value;
      if (!visible)
      {
        if (!LogsManager.INSTANCE.setFileLoggingEnabled(false)) return false;
        ((TwoStatePreference) logging).setChecked(false);
      }
      logging.setVisible(visible);
      return true;
    });
  }

  private void initLoggingEnabledPrefsCallbacks()
  {
    final Preference pref = getPreference(getString(R.string.pref_enable_logging));
    ((TwoStatePreference) pref).setChecked(LogsManager.INSTANCE.isFileLoggingEnabled());
    pref.setOnPreferenceChangeListener((preference, newValue) -> {
      if (!LogsManager.INSTANCE.setFileLoggingEnabled((Boolean) newValue))
      {
        Utils.showSnackbar(requireView(), "ERROR: Can't create a logs folder!");
        return false;
      }
      return true;
    });
  }

  private void initOpenExternalLinksPrefsCallback()
  {
    Preference openExternalLinksPref = getPreference(getString(R.string.pref_open_external_links));
    openExternalLinksPref.setVisible(Build.VERSION.SDK_INT >= Build.VERSION_CODES.S);
  }

  private void initCustomMapDownloadUrlPrefsCallbacks()
  {
    Preference customUrlPref = getPreference(getString(R.string.pref_custom_map_download_url));

    SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(requireContext());

    String current = prefs.getString(getString(R.string.pref_custom_map_download_url), "");
    String normalizedUrl = Framework.normalizeServerUrl(current);

    customUrlPref.setSummary(normalizedUrl.isEmpty() ? getString(R.string.download_resources_custom_url_summary_none)
                                                     : normalizedUrl);

    Framework.applyCustomMapDownloadUrl(requireContext(), normalizedUrl);

    customUrlPref.setOnPreferenceClickListener(preference -> {
      CustomMapServerDialog.show(
          requireContext(),
          url
          -> preference.setSummary(url.isEmpty() ? getString(R.string.download_resources_custom_url_summary_none)
                                                 : url));
      return true;
    });
  }
}
