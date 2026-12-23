package app.organicmaps.sdk.util;

import org.junit.Test;
import static org.junit.Assert.*;

public class ExploreThemeTest
{
  @Test public void legacyAutomaticThemeMigratesToFixedAppearance()
  {
    assertEquals(Config.UiTheme.NIGHT, Config.UiTheme.resolveManualTheme(Config.UiTheme.AUTO, Config.UiTheme.NIGHT));
    assertEquals(Config.UiTheme.DEFAULT, Config.UiTheme.resolveManualTheme(Config.UiTheme.NAV_AUTO, Config.UiTheme.DEFAULT));
    assertEquals(Config.UiTheme.RED_NIGHT, Config.UiTheme.resolveManualTheme(Config.UiTheme.RED_NIGHT, Config.UiTheme.NIGHT));
    assertEquals(Config.UiTheme.DEFAULT, Config.UiTheme.resolveManualTheme("invalid", Config.UiTheme.NIGHT));
  }

  @Test public void baseStyleAndContrastAreIndependent()
  {
    assertTrue(Config.UiTheme.isNight(Config.UiTheme.HIGH_CONTRAST_DARK));
    assertFalse(Config.UiTheme.isDefault(Config.UiTheme.HIGH_CONTRAST_DARK));
    assertTrue(Config.UiTheme.isHighContrast(Config.UiTheme.HIGH_CONTRAST_DARK));
    assertTrue(Config.UiTheme.isDefault(Config.UiTheme.HIGH_CONTRAST));
    assertFalse(Config.UiTheme.isNight(Config.UiTheme.HIGH_CONTRAST));
    assertTrue(Config.UiTheme.isHighContrast(Config.UiTheme.HIGH_CONTRAST));
    assertTrue(Config.UiTheme.isNight(Config.UiTheme.NIGHT));
    assertFalse(Config.UiTheme.isHighContrast(Config.UiTheme.NIGHT));
    assertTrue(Config.UiTheme.isNight(Config.UiTheme.RED_NIGHT));
    assertFalse(Config.UiTheme.isHighContrast(Config.UiTheme.RED_NIGHT));
    assertFalse(Config.UiTheme.isHighContrast(Config.UiTheme.DEFAULT));
  }
}
