package app.organicmaps.sdk.routing;

import androidx.annotation.Nullable;
import app.organicmaps.sdk.Framework;
import app.organicmaps.sdk.Router;

/** Immutable owner-thread snapshot of native mixed journey. Never stores or casts a token to double. */
public final class MixedJourneyState
{
  public enum Phase { AWAITING_LEG, PREPARING, READY, FOLLOWING, DIRECT, TRANSITION, FAILED, FINISHED, CANCELLED }
  public final long id, attempt, activeRouteId;
  public final int index, count, sourceLeg;
  public final Router mode;
  public final Phase phase;
  public final boolean direct, connection;

  private MixedJourneyState(long[] raw)
  {
    id = raw[0]; attempt = raw[1]; index = (int) raw[2]; count = (int) raw[3];
    sourceLeg = (int) raw[4]; mode = Router.valueOf((int) raw[5]);
    phase = Phase.values()[(int) raw[6]];
    direct = (raw[7] & 1) != 0; connection = (raw[7] & 2) != 0;
    activeRouteId = raw[8];
  }

  @Nullable public static MixedJourneyState decode(@Nullable long[] raw)
  {
    if (raw == null || raw.length != 9 || raw[0] <= 0 || raw[1] < 0 ||
        raw[2] < 0 || raw[3] < 1 || raw[3] > Integer.MAX_VALUE || raw[2] >= raw[3] ||
        raw[4] < 0 || raw[4] >= MixedRoutePlan.MAX_LEGS || raw[4] > raw[2] ||
        !(raw[5] == 0 || raw[5] == 1 || raw[5] == 2 || raw[5] == 4) ||
        raw[6] < 0 || raw[6] >= Phase.values().length || raw[7] < 0 || raw[7] > 3 || raw[8] < 0)
      return null;
    boolean manual = (raw[7] & 1) != 0, connection = (raw[7] & 2) != 0;
    if ((connection && (!manual || raw[5] != 1)) || (manual && !connection && raw[5] != 4) ||
        (!manual && raw[5] == 4) ||
        ((raw[6] == 2 || raw[6] == 3) && (manual || raw[8] == 0)) ||
        (raw[6] == 4 && !manual) ||
        ((raw[6] != 2 && raw[6] != 3) && raw[8] != 0))
      return null;
    return new MixedJourneyState(raw);
  }

  @Nullable public static MixedJourneyState read()
  {
    return decode(Framework.nativeGetMixedJourneyState());
  }

  public boolean sameAttempt(MixedJourneyState other)
  {
    return other != null && id == other.id && attempt == other.attempt && index == other.index;
  }

  @Nullable public double[] step()
  {
    return Framework.nativeGetMixedJourneyStep(id, attempt, index);
  }

  @Nullable public double[] directInfo(double lat, double lon, double accuracyM)
  {
    return Framework.nativeGetMixedDirectInfo(id, attempt, index, lat, lon, accuracyM);
  }

  private boolean action(int code, double lat, double lon, double accuracy)
  {
    return Framework.nativeMixedJourneyAction(id, attempt, index, code, lat, lon, accuracy);
  }
  public boolean prepare() { return action(0,0,0,0); }
  public boolean startRoad(double lat, double lon, double accuracy) { return action(1,lat,lon,accuracy); }
  public boolean confirmDirect(double lat, double lon, double accuracy) { return action(2,lat,lon,accuracy); }
  public boolean advance() { return action(3,0,0,0); }
  public boolean cancel() { return action(4,0,0,0); }
  public boolean retryRoad(double lat, double lon, double accuracy) { return action(5,lat,lon,accuracy); }
  public boolean abortRetry() { return action(6,0,0,0); }
}
