package app.organicmaps.settings;
import android.os.Bundle;
import android.view.View;
import androidx.annotation.Keep;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.preference.Preference;
import androidx.preference.TwoStatePreference;
import app.organicmaps.R;
import app.organicmaps.sdk.search.SearchRecents;
import app.organicmaps.sdk.util.Config;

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
    getPreference("exploresense_network_activity").setOnPreferenceClickListener(preference -> {
      showNetworkActivity();
      return true;
    });
    initSearchPrivacyPrefsCallbacks();
  }

  private void showNetworkActivity()
  {
    StringBuilder message = new StringBuilder(getString(R.string.es_net_monitor_explanation));
    int uid = android.os.Process.myUid();
    long rx = android.net.TrafficStats.getUidRxBytes(uid);
    long tx = android.net.TrafficStats.getUidTxBytes(uid);
    message.append("\n\n").append(getString(R.string.es_net_uid_bytes,
        rx < 0 ? "—" : android.text.format.Formatter.formatFileSize(requireContext(), rx),
        tx < 0 ? "—" : android.text.format.Formatter.formatFileSize(requireContext(), tx)));
    for (app.organicmaps.sdk.util.NetworkActivityMonitor.Record record :
        app.organicmaps.sdk.util.NetworkActivityMonitor.snapshot())
    {
      int kind = switch (record.kind)
      {
      case MAP_FILE -> R.string.es_net_maps;
      case MAP_METADATA -> R.string.es_net_metadata;
      case BLOCKED -> R.string.es_net_other;
      };
      message.append("\n\n").append(getString(R.string.es_net_monitor_row, record.host,
          getString(kind), record.attempts(), record.blocked(),
          android.text.format.Formatter.formatFileSize(requireContext(), record.receivedBytes()),
          record.lastStatus() < 0 ? "—" : Integer.toString(record.lastStatus())));
    }
    final String report = message.toString();
    new app.organicmaps.util.PaletteAlertDialogBuilder(requireContext())
        .setTitle(R.string.es_net_monitor)
        .setMessage(report)
        .setNegativeButton(R.string.es_net_reset, (dialog, which) -> {
          app.organicmaps.sdk.util.NetworkActivityMonitor.reset();
        })
        .setNeutralButton(R.string.es_gnss_copy, (dialog, which) -> {
          android.content.ClipboardManager clipboard = (android.content.ClipboardManager)
              requireContext().getSystemService(android.content.Context.CLIPBOARD_SERVICE);
          if (clipboard != null)
            clipboard.setPrimaryClip(android.content.ClipData.newPlainText("ExploreSense network", report));
        })
        .setPositiveButton(android.R.string.ok, null).show();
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
