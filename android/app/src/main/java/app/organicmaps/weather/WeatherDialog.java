package app.organicmaps.weather;

import android.app.Dialog;
import android.os.Bundle;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.DialogFragment;
import app.organicmaps.R;
import app.organicmaps.util.PaletteAlertDialogBuilder;

/** Entry point reserved for regional offline weather. No network request yet. */
public final class WeatherDialog extends DialogFragment
{
  @NonNull @Override public Dialog onCreateDialog(@Nullable Bundle savedInstanceState)
  {
    return new PaletteAlertDialogBuilder(requireContext())
        .setTitle(R.string.es_weather)
        .setMessage(R.string.es_weather_pending)
        .setPositiveButton(android.R.string.ok, null).create();
  }
}
