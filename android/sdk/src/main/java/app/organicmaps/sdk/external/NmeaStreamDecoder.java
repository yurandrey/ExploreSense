package app.organicmaps.sdk.external;

/** Incremental framing for serial/Bluetooth/USB or replay streams.
 * A malformed or oversized line is discarded, with resync at the next '$'.
 * Call from one transport worker thread.
 */
public final class NmeaStreamDecoder
{
  public interface Listener
  {
    void onSentence(Nmea0183.Sentence sentence, long receivedMonotonicNs);
  }

  private final Listener listener;
  private final StringBuilder buffer = new StringBuilder(Nmea0183.MAX_SENTENCE_LENGTH);
  private boolean collecting;

  public NmeaStreamDecoder(Listener listener)
  {
    if (listener == null) throw new IllegalArgumentException("Listener required");
    this.listener = listener;
  }

  public void reset()
  {
    collecting = false;
    buffer.setLength(0);
  }

  public void accept(byte[] data, int offset, int length, long receivedMonotonicNs)
  {
    if (offset < 0 || length < 0 || offset > data.length - length || receivedMonotonicNs < 0)
      throw new IllegalArgumentException("Invalid input range or timestamp");
    for (int i = offset; i < offset + length; i++)
    {
      int c = data[i] & 0xFF;
      if (c == '$')
      {
        reset();
        collecting = true;
        buffer.append('$');
      }
      else if (!collecting)
        continue;
      else if (c == '\r' || c == '\n')
      {
        Nmea0183.Sentence parsed = Nmea0183.parse(buffer.toString());
        reset();
        if (parsed != null)
          listener.onSentence(parsed, receivedMonotonicNs);
      }
      else if (c < 32 || c > 126 || buffer.length() >= Nmea0183.MAX_SENTENCE_LENGTH)
        reset();
      else
        buffer.append((char) c);
    }
  }
}
