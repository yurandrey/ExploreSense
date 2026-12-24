package app.organicmaps.settings;

import android.Manifest;
import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.Keep;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.preference.Preference;
import app.organicmaps.R;
import app.organicmaps.external.BluetoothGnssReader;
import app.organicmaps.sdk.external.ExternalGnssSession;
import app.organicmaps.sdk.external.NmeaEpochAssembler;
import app.organicmaps.util.PaletteAlertDialogBuilder;
import java.util.ArrayList;
import java.util.List;

@Keep
public final class ExternalDevicesSettingsFragment extends BaseXmlSettingsFragment
{
  private final Handler handler = new Handler(Looper.getMainLooper());
  private BluetoothGnssReader reader;
  private boolean started;
  private final ActivityResultLauncher<String> permission = registerForActivityResult(
      new ActivityResultContracts.RequestPermission(), granted -> {
        if (!started || !isAdded()) return;
        if (granted) chooseDevice();
        else showMessage(R.string.es_external_permission_denied);
      });

  private final Runnable refresh = new Runnable() {
    @Override public void run()
    {
      if (!started || !isAdded()) return;
      updateStatus();
      handler.postDelayed(this, 500);
    }
  };

  @Override protected int getXmlResources() { return R.xml.prefs_external_devices; }

  @Override
  public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState)
  {
    super.onViewCreated(view, savedInstanceState);
    getPreference("es_external_connect").setOnPreferenceClickListener(pref -> {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
          ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.BLUETOOTH_CONNECT)
              != PackageManager.PERMISSION_GRANTED)
        permission.launch(Manifest.permission.BLUETOOTH_CONNECT);
      else chooseDevice();
      return true;
    });
    getPreference("es_external_disconnect").setOnPreferenceClickListener(pref -> {
      disconnect();
      updateStatus();
      return true;
    });
    updateStatus();
  }

  @Override public void onStart()
  {
    super.onStart();
    started = true;
    handler.post(refresh);
  }

  @Override public void onStop()
  {
    started = false;
    handler.removeCallbacks(refresh);
    disconnect();
    super.onStop();
  }

  @SuppressLint("MissingPermission")
  private void chooseDevice()
  {
    BluetoothManager manager = (BluetoothManager) requireContext().getSystemService(Context.BLUETOOTH_SERVICE);
    BluetoothAdapter adapter = manager == null ? null : manager.getAdapter();
    try
    {
      if (adapter == null || !adapter.isEnabled())
      {
        showMessage(R.string.es_external_bluetooth_disabled);
        return;
      }
      List<BluetoothDevice> devices = new ArrayList<>(adapter.getBondedDevices());
      if (devices.isEmpty())
      {
        showMessage(R.string.es_external_no_paired);
        return;
      }
      CharSequence[] names = new CharSequence[devices.size()];
      for (int i = 0; i < devices.size(); i++)
      {
        BluetoothDevice device = devices.get(i);
        String name = device.getName();
        names[i] = (name == null || name.isEmpty() ? getString(R.string.es_external_unnamed) : name)
            + " (" + device.getAddress() + ")";
      }
      new PaletteAlertDialogBuilder(requireContext())
          .setTitle(R.string.es_external_connect)
          .setItems(names, (dialog, index) -> {
            if (!started) return;
            disconnect();
            reader = new BluetoothGnssReader(devices.get(index));
            updateStatus();
          })
          .setNegativeButton(android.R.string.cancel, null).show();
    }
    catch (SecurityException ignored)
    {
      showMessage(R.string.es_external_permission_denied);
    }
  }

  private void showMessage(int message)
  {
    new PaletteAlertDialogBuilder(requireContext()).setMessage(message)
        .setPositiveButton(android.R.string.ok, null).show();
  }

  private void disconnect()
  {
    if (reader != null)
    {
      reader.close();
      reader = null;
    }
  }

  private void updateStatus()
  {
    Preference status = getPreference("es_external_status");
    Preference disconnect = getPreference("es_external_disconnect");
    if (reader == null)
    {
      status.setSummary(R.string.es_external_disconnected);
      disconnect.setEnabled(false);
      return;
    }
    long now = SystemClock.elapsedRealtimeNanos();
    reader.tick(now);
    BluetoothGnssReader.State state = reader.state();
    int stateText = switch (state)
    {
      case CONNECTING -> R.string.es_external_connecting;
      case CONNECTED -> R.string.es_external_connected;
      case DISCONNECTED -> R.string.es_external_disconnected;
      case FAILED -> R.string.es_external_failed;
    };
    ExternalGnssSession.Snapshot sample = reader.snapshot();
    StringBuilder text = new StringBuilder(getString(stateText));
    text.append("\n").append(getString(R.string.es_external_counts,
        sample.bytes, sample.sentences, sample.validFixes));
    NmeaEpochAssembler.Fix fix = sample.lastFix;
    if (fix != null && state == BluetoothGnssReader.State.CONNECTED)
    {
      long ageMs = Math.max(0, (now - fix.receivedMonotonicNs) / 1_000_000L);
      text.append("\n").append(getString(R.string.es_external_fix_age, ageMs));
      if (ageMs <= 30_000)
        text.append("\n").append(getString(R.string.es_external_fix_coordinates, fix.latitude, fix.longitude));
      else
        text.append("\n").append(getString(R.string.es_external_no_fix));
    }
    else
      text.append("\n").append(getString(R.string.es_external_no_fix));
    status.setSummary(text.toString());
    disconnect.setEnabled(state == BluetoothGnssReader.State.CONNECTED ||
                          state == BluetoothGnssReader.State.CONNECTING);
  }
}
