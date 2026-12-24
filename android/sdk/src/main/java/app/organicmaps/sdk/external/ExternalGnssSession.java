package app.organicmaps.sdk.external;

/** Thread-safe per-connection NMEA diagnostics. Retains only the last fix.
 * The transport owns its connection and calls close on disconnect. */
public final class ExternalGnssSession
{
  private final NmeaStreamDecoder decoder;
  private final NmeaEpochAssembler assembler;
  private boolean closed;
  private long bytes;
  private long sentences;
  private long validFixes;
  private long lastSentenceNs = -1;
  private NmeaEpochAssembler.Fix lastFix;

  public static final class Snapshot
  {
    public final long bytes, sentences, validFixes, lastSentenceNs;
    public final NmeaEpochAssembler.Fix lastFix;
    private Snapshot(ExternalGnssSession session)
    {
      bytes = session.bytes;
      sentences = session.sentences;
      validFixes = session.validFixes;
      lastSentenceNs = session.lastSentenceNs;
      lastFix = session.lastFix;
    }
  }

  public ExternalGnssSession(String source)
  {
    assembler = new NmeaEpochAssembler(source, fix -> {
      ++validFixes;
      lastFix = fix;
    });
    decoder = new NmeaStreamDecoder((sentence, receipt) -> {
      ++sentences;
      lastSentenceNs = receipt;
      assembler.accept(sentence, receipt);
    });
  }

  public synchronized void accept(byte[] data, int length, long receiptNs)
  {
    if (closed) return;
    decoder.accept(data, 0, length, receiptNs);
    bytes += length;
  }

  public synchronized void tick(long nowNs)
  {
    if (!closed) assembler.tick(nowNs);
  }

  public synchronized Snapshot snapshot() { return new Snapshot(this); }

  public synchronized void close()
  {
    closed = true;
    decoder.reset();
    assembler.reset();
    lastFix = null;
  }
}
