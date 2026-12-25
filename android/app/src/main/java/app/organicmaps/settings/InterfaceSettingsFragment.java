package app.organicmaps.settings;
import androidx.annotation.Keep;

import static app.organicmaps.leftbutton.LeftButtonsHolder.DISABLE_BUTTON_CODE;

import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.View;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatDelegate;
import androidx.core.os.LocaleListCompat;
import androidx.preference.ListPreference;
import androidx.preference.MultiSelectListPreference;
import androidx.preference.Preference;
import androidx.preference.TwoStatePreference;
import app.organicmaps.R;
import app.organicmaps.leftbutton.LeftButton;
import app.organicmaps.leftbutton.LeftButtonsHolder;
import app.organicmaps.maplayer.MapDataPanel;
import app.organicmaps.sdk.util.Config;
import app.organicmaps.util.ThemeSwitcher;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;

@Keep
public class InterfaceSettingsFragment extends BaseXmlSettingsFragment implements AppLanguagesFragment.Listener
{
  @Override
  protected int getXmlResources()
  {
    return R.xml.prefs_interface;
  }

  @Override
  public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState)
  {
    super.onViewCreated(view, savedInstanceState);

    initMapStylePrefsCallbacks();
    initZoomPrefsCallbacks();
    initVolumeZoomAndCrosshair();
    initInterfaceScale();
    initDataPanel();
    initLeftButtonPrefs();
  }

  @Override
  public void onResume()
  {
    super.onResume();
    updateAppLanguageCodeSummary();
  }

  @Override
  public boolean onPreferenceTreeClick(Preference preference)
  {
    final String key = preference.getKey();
    if (key == null)
      return super.onPreferenceTreeClick(preference);

    if (key.equals(getString(R.string.pref_app_locale)))
    {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
      {
        Intent intent = new Intent(Settings.ACTION_APP_LOCALE_SETTINGS);
        intent.setData(Uri.fromParts("package", requireContext().getPackageName(), null));
        startActivity(intent);
      }
      else
      {
        AppLanguagesFragment langFragment = (AppLanguagesFragment) getSettingsActivity().stackFragment(
            AppLanguagesFragment.class, getString(R.string.change_app_locale), null);
        langFragment.setListener(this);
      }
    }
    return super.onPreferenceTreeClick(preference);
  }

  @Override
  public void onAppLanguageSelected()
  {
    getSettingsActivity().onBackPressed();
  }

  private void updateAppLanguageCodeSummary()
  {
    final Preference pref = getPreference(getString(R.string.pref_app_locale));
    pref.setVisible(true);
    LocaleListCompat appLocales = AppCompatDelegate.getApplicationLocales();
    Locale currentLocale = appLocales.get(0);
    if (appLocales.isEmpty())
      pref.setSummary(getString(R.string.setting_value_system_default));
    else if (currentLocale != null)
      pref.setSummary(currentLocale.getDisplayLanguage());
  }

  private void initMapStylePrefsCallbacks()
  {
    final ListPreference pref = getPreference(getString(R.string.pref_map_style));
    pref.setEntries(new CharSequence[] {getString(R.string.es_theme_light), getString(R.string.es_theme_dark),
        getString(R.string.es_theme_red_night), getString(R.string.es_theme_high_contrast),
        getString(R.string.es_theme_high_contrast_dark)});
    pref.setEntryValues(new CharSequence[] {Config.UiTheme.DEFAULT, Config.UiTheme.NIGHT, Config.UiTheme.RED_NIGHT,
        Config.UiTheme.HIGH_CONTRAST, Config.UiTheme.HIGH_CONTRAST_DARK});
    pref.setValue(Config.UiTheme.getUiThemeSettings());
    pref.setSummary(pref.getEntry());
    pref.setOnPreferenceChangeListener((preference, newValue) -> {
      final String themeName = (String) newValue;
      if (!Config.UiTheme.setUiThemeSettings(themeName))
        return true;
      ThemeSwitcher.INSTANCE.restart(false);
      final int index = pref.findIndexOfValue(themeName);
      if (index >= 0)
        pref.setSummary(pref.getEntries()[index]);
      return true;
    });
  }

  private void initDataPanel()
  {
    final TwoStatePreference enabled = getPreference(MapDataPanel.ENABLED_KEY);
    enabled.setChecked(MapDataPanel.isEnabled(requireContext()));
    enabled.setOnPreferenceChangeListener((preference, value) -> {
      MapDataPanel.setEnabled(requireContext(), (Boolean) value);
      return true;
    });

    final MultiSelectListPreference fields = getPreference(MapDataPanel.FIELDS_KEY);
    fields.setPersistent(false);
    MapDataPanel.Field[] options = MapDataPanel.availableFields(requireContext());
    CharSequence[] names = new CharSequence[options.length];
    CharSequence[] values = new CharSequence[options.length];
    for (int i = 0; i < options.length; i++)
    {
      names[i] = getString(options[i].label);
      values[i] = options[i].key;
    }
    fields.setEntries(names);
    fields.setEntryValues(values);
    fields.setValues(MapDataPanel.visibleFields(requireContext()));
    fields.setOnPreferenceChangeListener((preference, value) -> {
      MapDataPanel.setVisibleFields(requireContext(), (java.util.Set<String>) value);
      return true;
    });
  }

  private void initVolumeZoomAndCrosshair()
  {
    final TwoStatePreference enabled = getPreference("exploresense_volume_zoom");
    final ListPreference step = getPreference("exploresense_volume_zoom_step");
    enabled.setChecked(Config.isVolumeZoomEnabled());
    String[] values = {"110", "125", "150", "175", "200", "250", "300"};
    String[] labels = {"×1.10", "×1.25", "×1.50", "×1.75", "×2.00", "×2.50", "×3.00"};
    step.setEntries(labels);
    step.setEntryValues(values);
    step.setValue(Integer.toString(Config.getVolumeZoomStep()));
    step.setSummary(step.getEntry());
    step.setEnabled(enabled.isChecked());
    enabled.setOnPreferenceChangeListener((preference, value) -> {
      Config.setVolumeZoomEnabled((Boolean) value);
      step.setEnabled((Boolean) value);
      return true;
    });
    step.setOnPreferenceChangeListener((preference, value) -> {
      Config.setVolumeZoomStep(Integer.parseInt(value.toString()));
      int index = step.findIndexOfValue(value.toString());
      if (index >= 0)
        step.setSummary(step.getEntries()[index]);
      return true;
    });
    final TwoStatePreference crosshair = getPreference("exploresense_map_crosshair");
    crosshair.setChecked(Config.isMapCrosshairEnabled());
    crosshair.setOnPreferenceChangeListener((preference, value) -> {
      Config.setMapCrosshairEnabled((Boolean) value);
      return true;
    });
  }

  private void initInterfaceScale()
  {
    final ListPreference pref = getPreference("exploresense_interface_scale");
    CharSequence[] values = {"100", "110", "120", "130", "140", "150"};
    CharSequence[] labels = {"100%", "110%", "120%", "130%", "140%", "150%"};
    pref.setEntries(labels);
    pref.setEntryValues(values);
    pref.setValue(Integer.toString(Config.getInterfaceScale()));
    pref.setSummaryProvider(ListPreference.SimpleSummaryProvider.getInstance());
    pref.setOnPreferenceChangeListener((preference, value) -> {
      Config.setInterfaceScale(Integer.parseInt(value.toString()));
      return true;
    });
  }

  private void initZoomPrefsCallbacks()
  {
    final Preference pref = getPreference(getString(R.string.pref_show_zoom_buttons));
    ((TwoStatePreference) pref).setChecked(Config.showZoomButtons());
    pref.setOnPreferenceChangeListener((preference, newValue) -> {
      Config.setShowZoomButtons((boolean) newValue);
      return true;
    });
  }

  private void initLeftButtonPrefs()
  {
    final String leftButtonPreferenceKey = getString(R.string.pref_left_button);
    final ListPreference pref = getPreference(leftButtonPreferenceKey);
    LeftButtonsHolder holder = LeftButtonsHolder.getInstance(requireContext());

    LeftButton currentButton = holder.getActiveButton();
    Collection<LeftButton> buttons = holder.getAllButtons();

    List<String> entryList = new ArrayList<>(buttons.size());
    List<String> valueList = new ArrayList<>(buttons.size());

    for (LeftButton button : buttons)
    {
      entryList.add(button.getPrefsName());
      valueList.add(button.getCode());
    }

    pref.setEntries(entryList.toArray(new CharSequence[0]));
    pref.setEntryValues(valueList.toArray(new CharSequence[0]));

    if (currentButton != null)
    {
      pref.setSummary(currentButton.getPrefsName());
      pref.setValue(currentButton.getCode());
    }
    else
    {
      pref.setSummary(R.string.pref_left_button_disable);
      pref.setValue(DISABLE_BUTTON_CODE);
    }

    pref.setOnPreferenceChangeListener((preference, newValue) -> {
      int index = pref.findIndexOfValue(newValue.toString());
      if (index >= 0)
        pref.setSummary(pref.getEntries()[index]);

      Intent intent = new Intent();
      intent.putExtra(leftButtonPreferenceKey, newValue.toString());
      requireActivity().setResult(-1, intent);
      return true;
    });
  }

}
