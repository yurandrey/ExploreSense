package app.organicmaps.sdk;

import androidx.annotation.NonNull;

public enum MapAppearance
{
  Light(0),
  Dark(1);

  MapAppearance(int value)
  {
    this.value = value;
  }

  @NonNull
  public static MapAppearance get()
  {
    return valueOf(nativeGet());
  }

  public static void set(@NonNull MapAppearance mapAppearance)
  {
    nativeSet(mapAppearance.value);
  }

  @NonNull
  public static MapAppearance valueOf(int value)
  {
    for (MapAppearance mapAppearance : MapAppearance.values())
    {
      if (mapAppearance.value == value)
        return mapAppearance;
    }
    throw new IllegalArgumentException("Unknown map appearance value: " + value);
  }

  private final int value;

  // Kept separate from MapAppearance to preserve all native map-style identifiers.
  public enum DisplayColorMode
  {
    NORMAL(0), RED_NIGHT(1), HIGH_CONTRAST(2), HIGH_CONTRAST_DARK(3);
    private final int value;
    DisplayColorMode(int value) { this.value = value; }
  }

  public static void setDisplayColorMode(@NonNull DisplayColorMode mode)
  {
    nativeSetDisplayColorMode(mode.value);
  }

  private static native void nativeSetDisplayColorMode(int mode);

  private static native void nativeSet(int mapAppearance);

  private static native int nativeGet();
}
