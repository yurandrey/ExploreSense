package app.organicmaps.sdk.util;

import org.junit.Test;
import java.net.URL;
import static org.junit.Assert.*;
import static app.organicmaps.sdk.util.ExploreNetworkPolicy.Mode.*;
import static app.organicmaps.sdk.util.ExploreNetworkPolicy.Purpose.*;

public class ExploreNetworkPolicyTest
{
  @Test public void modeMatrix()
  {
    assertFalse(ExploreNetworkPolicy.allows(OFFLINE, DOWNLOAD));
    assertFalse(ExploreNetworkPolicy.allows(OFFLINE, ONLINE_FEATURE));
    assertTrue(ExploreNetworkPolicy.allows(DOWNLOADS, DOWNLOAD));
    assertFalse(ExploreNetworkPolicy.allows(DOWNLOADS, ONLINE_FEATURE));
    assertTrue(ExploreNetworkPolicy.allows(FULL, DOWNLOAD));
    assertTrue(ExploreNetworkPolicy.allows(FULL, ONLINE_FEATURE));
    assertEquals(DOWNLOADS, ExploreNetworkPolicy.Mode.fromValue("bad"));
  }

  @Test public void combinedPositioningConsentDoesNotChangeHttpPolicy()
  {
    assertFalse(ExploreNetworkPolicy.allowsCombinedLocation(OFFLINE, false));
    assertFalse(ExploreNetworkPolicy.allowsCombinedLocation(OFFLINE, true));
    assertFalse(ExploreNetworkPolicy.allowsCombinedLocation(DOWNLOADS, false));
    assertTrue(ExploreNetworkPolicy.allowsCombinedLocation(DOWNLOADS, true));
    assertTrue(ExploreNetworkPolicy.allowsCombinedLocation(FULL, false));
    assertFalse(ExploreNetworkPolicy.allows(DOWNLOADS, ONLINE_FEATURE));
  }

  @Test public void mapPathsAndBody() throws Exception
  {
    assertEquals(DOWNLOAD, ExploreNetworkPolicy.classifyChunk(new URL("https://example.test/maps/1/Latvia.mwm"), false));
    assertEquals(DOWNLOAD, ExploreNetworkPolicy.classifyChunk(new URL("https://example.test/meta/maps.json"), false));
    assertEquals(DOWNLOAD, ExploreNetworkPolicy.classifyChunk(new URL("https://example.test/maps/1/countries.txt.sig"), false));
    assertEquals(ONLINE_FEATURE, ExploreNetworkPolicy.classifyChunk(new URL("https://example.test/maps/1/Latvia.mwm"), true));
    assertEquals(ONLINE_FEATURE, ExploreNetworkPolicy.classifyChunk(new URL("https://example.test/analytics"), false));
    assertEquals(ONLINE_FEATURE, ExploreNetworkPolicy.classifyChunk(new URL("https://example.test/other?file=Latvia.mwm"), false));
  }

  @Test public void metadataOnly()
  {
    assertEquals(DOWNLOAD, ExploreNetworkPolicy.classifyHttp(true, "GET", false, false));
    assertEquals(ONLINE_FEATURE, ExploreNetworkPolicy.classifyHttp(false, "GET", false, false));
    assertEquals(ONLINE_FEATURE, ExploreNetworkPolicy.classifyHttp(true, "POST", true, false));
    assertEquals(ONLINE_FEATURE, ExploreNetworkPolicy.classifyHttp(true, "GET", false, true));
  }
}
