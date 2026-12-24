package app.organicmaps.sdk.util;

import java.net.URL;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Bounded, process-local diagnostics. No URLs, queries, paths, credentials,
 * device identifiers or body content are retained. Nothing is persisted or sent. */
public final class NetworkActivityMonitor
{
  public enum Kind { MAP_FILE, MAP_METADATA, BLOCKED }
  private static final int MAX_ROWS = 64;
  private static final Map<String, Record> RECORDS = new LinkedHashMap<>();

  private NetworkActivityMonitor() {}

  public static final class Record
  {
    public final String host;
    public final Kind kind;
    private long attempts;
    private long blocked;
    private long receivedBytes;
    private int lastStatus = -1;

    private Record(String host, Kind kind)
    {
      this.host = host;
      this.kind = kind;
    }

    private Record(Record source)
    {
      this(source.host, source.kind);
      attempts = source.attempts;
      blocked = source.blocked;
      receivedBytes = source.receivedBytes;
      lastStatus = source.lastStatus;
    }

    public long attempts() { synchronized (NetworkActivityMonitor.class) { return attempts; } }
    public long blocked() { synchronized (NetworkActivityMonitor.class) { return blocked; } }
    public long receivedBytes() { synchronized (NetworkActivityMonitor.class) { return receivedBytes; } }
    public int lastStatus() { synchronized (NetworkActivityMonitor.class) { return lastStatus; } }

    public void received(long bytes)
    {
      if (bytes > 0)
        synchronized (NetworkActivityMonitor.class) { receivedBytes += bytes; }
    }

    public void response(int status)
    {
      synchronized (NetworkActivityMonitor.class) { lastStatus = status; }
    }
  }

  public static synchronized Record attempt(URL url, Kind kind, boolean allowed)
  {
    String host = url.getHost();
    if (host == null || host.isEmpty()) host = "—";
    if (!allowed) kind = Kind.BLOCKED;
    String key = host + "|" + kind;
    Record record = RECORDS.get(key);
    if (record == null)
    {
      if (RECORDS.size() >= MAX_ROWS - 1)
      {
        key = "*";
        record = RECORDS.get(key);
        if (record == null)
        {
          record = new Record("…", Kind.BLOCKED);
          RECORDS.put(key, record);
        }
      }
      else
      {
        record = new Record(host, kind);
        RECORDS.put(key, record);
      }
    }
    ++record.attempts;
    if (!allowed) ++record.blocked;
    return record;
  }

  public static synchronized List<Record> snapshot()
  {
    ArrayList<Record> result = new ArrayList<>();
    for (Record record : RECORDS.values())
      result.add(new Record(record));
    return result;
  }

  /** In-flight requests from before reset are intentionally not counted again. */
  public static synchronized void reset() { RECORDS.clear(); }
}
