package app.organicmaps.external;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothSocket;
import android.os.SystemClock;
import app.organicmaps.sdk.external.ExternalGnssSession;
import java.io.IOException;
import java.io.InputStream;
import java.util.UUID;

/** Receive-only SPP diagnostic connection to a user-selected, bonded device.
 * No discovery, pairing, writes, persistent device identifiers or auto reconnect. */
@SuppressLint("MissingPermission")
public final class BluetoothGnssReader
{
  private static final UUID SPP = UUID.fromString("00001101-0000-1000-8000-00805f9b34fb");
  public enum State { CONNECTING, CONNECTED, DISCONNECTED, FAILED }
  private final BluetoothDevice device;
  private final ExternalGnssSession session = new ExternalGnssSession("bluetooth_spp");
  private final long startedNs = SystemClock.elapsedRealtimeNanos();
  private volatile State state = State.CONNECTING;
  private BluetoothSocket socket;
  private boolean closed;

  public BluetoothGnssReader(BluetoothDevice device)
  {
    this.device = device;
    new Thread(this::read, "ExploreSense-SPP").start();
  }

  private void read()
  {
    BluetoothSocket local = null;
    try
    {
      if (device.getBondState() != BluetoothDevice.BOND_BONDED)
        throw new IOException("Device is not bonded");
      local = device.createRfcommSocketToServiceRecord(SPP);
      synchronized (this)
      {
        if (closed) return;
        socket = local;
      }
      local.connect();
      synchronized (this)
      {
        if (closed) return;
        state = State.CONNECTED;
      }
      InputStream input = local.getInputStream();
      byte[] buffer = new byte[2048];
      while (true)
      {
        int count = input.read(buffer);
        if (count < 0) break;
        if (count > 0) session.accept(buffer, count, SystemClock.elapsedRealtimeNanos());
      }
    }
    catch (IOException | SecurityException | IllegalArgumentException ignored)
    {
      synchronized (this)
      {
        if (!closed) state = State.FAILED;
      }
    }
    finally
    {
      closeSocket(local);
      synchronized (this)
      {
        socket = null;
        if (state != State.FAILED) state = State.DISCONNECTED;
        closed = true;
      }
      session.close();
    }
  }

  private static void closeSocket(BluetoothSocket socket)
  {
    if (socket != null)
      try { socket.close(); } catch (IOException | SecurityException ignored) {}
  }

  public void close()
  {
    BluetoothSocket local;
    synchronized (this)
    {
      closed = true;
      state = State.DISCONNECTED;
      local = socket;
      socket = null;
    }
    session.close();
    closeSocket(local);
  }

  public State state() { return state; }

  public void tick(long nowNs)
  {
    if (state == State.CONNECTING && nowNs - startedNs > 30_000_000_000L)
    {
      close();
      return;
    }
    session.tick(nowNs);
  }

  public ExternalGnssSession.Snapshot snapshot() { return session.snapshot(); }
}
