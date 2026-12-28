package app.organicmaps.settings;

import android.content.Context;
import android.os.Bundle;
import android.text.InputType;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.annotation.Keep;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import app.organicmaps.R;
import app.organicmaps.sdk.measurements.Geodesy;

@Keep
public final class GeodesyFragment extends Fragment
{
  private EditText lat1, lon1, lat2, lon2, azimuth, distance;
  private TextView inverseResult, directResult;

  @Nullable @Override public View onCreateView(@NonNull LayoutInflater inflater,
      @Nullable ViewGroup parent, @Nullable Bundle state)
  {
    InstrumentPage page = new InstrumentPage(requireContext());
    LinearLayout origin=page.card(page.body);
    page.heading(origin,R.string.es_ui_geo_origin);
    lat1 = field(origin, R.string.es_geo_start_lat, state, "lat1", true);
    lon1 = field(origin, R.string.es_geo_start_lon, state, "lon1", true);
    LinearLayout inverse=page.card(page.body);
    page.heading(inverse,R.string.es_geo_inverse);
    lat2 = field(inverse, R.string.es_geo_end_lat, state, "lat2", true);
    lon2 = field(inverse, R.string.es_geo_end_lon, state, "lon2", true);
    page.primaryButton(inverse, R.string.es_astro_calculate).setOnClickListener(v -> inverse());
    inverseResult = page.text(inverse, 16, false);
    LinearLayout direct=page.card(page.body);
    page.heading(direct,R.string.es_geo_direct);
    azimuth = field(direct, R.string.es_geo_azimuth, state, "azimuth", false);
    distance = field(direct, R.string.es_geo_distance, state, "distance", false);
    page.primaryButton(direct, R.string.es_astro_calculate).setOnClickListener(v -> direct());
    directResult = page.text(direct, 16, false);
    page.description(page.body,R.string.es_geo_help);
    android.text.TextWatcher watcher = new android.text.TextWatcher() {
      @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
      @Override public void onTextChanged(CharSequence s, int start, int before, int count)
      {
        if (inverseResult != null) inverseResult.setText("");
        if (directResult != null) directResult.setText("");
      }
      @Override public void afterTextChanged(android.text.Editable s) {}
    };
    for (EditText field : new EditText[]{lat1, lon1, lat2, lon2, azimuth, distance})
      field.addTextChangedListener(watcher);
    return page.root;
  }

  private EditText field(LinearLayout body, int hint, Bundle state, String key, boolean signed)
  {
    Context context = body.getContext();
    TextView label=new TextView(context);
    label.setText(hint);
    label.setTextSize(14);
    body.addView(label,new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT));
    EditText field = new EditText(context);
    field.setId(View.generateViewId());
    field.setSaveEnabled(false);
    label.setLabelFor(field.getId());
    field.setSingleLine(true);
    field.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL |
        (signed ? InputType.TYPE_NUMBER_FLAG_SIGNED : 0));
    if (state != null) field.setText(state.getString(key, ""));
    body.addView(field, new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    return field;
  }

  private static double number(EditText field)
  {
    try { return Double.parseDouble(field.getText().toString().trim().replace(',', '.')); }
    catch (NumberFormatException ex) { return Double.NaN; }
  }

  private String angle(double value)
  {
    return Double.isNaN(value) ? "—" : getString(R.string.es_astro_angle, value);
  }

  private void inverse()
  {
    try
    {
      Geodesy.Inverse result = Geodesy.inverse(number(lat1), number(lon1), number(lat2), number(lon2));
      inverseResult.setText(getString(R.string.es_geo_inverse_result, result.distanceM,
          angle(result.initialDeg), angle(result.finalDeg)) + (result.approximate ?
          "\n" + getString(R.string.es_geo_approximate) : ""));
    }
    catch (IllegalArgumentException ex) { inverseResult.setText(R.string.es_geo_invalid); }
  }

  private void direct()
  {
    try
    {
      Geodesy.Point point = Geodesy.direct(number(lat1), number(lon1), number(azimuth), number(distance));
      directResult.setText(getString(R.string.es_geo_direct_result, point.lat, point.lon));
    }
    catch (IllegalArgumentException ex) { directResult.setText(R.string.es_geo_invalid); }
  }

  @Override public void onSaveInstanceState(@NonNull Bundle out)
  {
    if (lat1 != null)
    {
      EditText[] fields = {lat1, lon1, lat2, lon2, azimuth, distance};
      String[] keys = {"lat1", "lon1", "lat2", "lon2", "azimuth", "distance"};
      for (int i = 0; i < keys.length; i++) out.putString(keys[i], fields[i].getText().toString());
    }
    super.onSaveInstanceState(out);
  }

  @Override public void onDestroyView()
  {
    lat1 = lon1 = lat2 = lon2 = azimuth = distance = null;
    inverseResult = directResult = null;
    super.onDestroyView();
  }
}
