package app.organicmaps.maplayer;

import app.organicmaps.sdk.widget.placepage.ExploreCoordinates;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Only plain geographic point URIs are accepted; never interpret arbitrary links as commands. */
public final class QrPointPayload
{
  private static final String NUMBER = "[+-]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)";
  private static final Pattern POINT = Pattern.compile("geo:(" + NUMBER + "),(" + NUMBER + ")",
      Pattern.CASE_INSENSITIVE);

  private QrPointPayload() {}

  public static String normalize(String text)
  {
    if (text == null || text.length() > 128)
      return null;
    Matcher match = POINT.matcher(text.trim());
    if (!match.matches())
      return null;
    try
    {
      return ExploreCoordinates.geoUri(Double.parseDouble(match.group(1)), Double.parseDouble(match.group(2)));
    }
    catch (NumberFormatException e)
    {
      return null;
    }
  }
}
