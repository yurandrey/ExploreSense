package app.organicmaps.sdk.util;

import org.junit.Test;
import java.net.URL;
import static org.junit.Assert.*;
import static app.organicmaps.sdk.util.ExploreNetworkPolicy.Mode.*;
import static app.organicmaps.sdk.util.ExploreNetworkPolicy.Purpose.*;

public class ExploreNetworkPolicyTest
{
  @Test public void legacyModesCannotChangeFixedCapabilities()
  {
    for (ExploreNetworkPolicy.Mode mode : ExploreNetworkPolicy.Mode.values())
    {
      assertTrue(ExploreNetworkPolicy.allows(mode, DOWNLOAD));
      assertFalse(ExploreNetworkPolicy.allows(mode, ONLINE_FEATURE));
      assertTrue(ExploreNetworkPolicy.allowsCombinedLocation(mode, false));
    }
    assertTrue(ExploreNetworkPolicy.allowsDownloads());
    assertFalse(ExploreNetworkPolicy.allowsOnlineFeatures());
    assertTrue(ExploreNetworkPolicy.allowsCombinedLocation());
  }

  @Test public void mapPathsAndBody() throws Exception
  {
    assertEquals(DOWNLOAD, ExploreNetworkPolicy.classifyChunk(new URL("https://example.test/maps/1/Latvia.mwm"), false));
    assertEquals(DOWNLOAD, ExploreNetworkPolicy.classifyChunk(new URL("https://example.test/meta/maps.json"), false));
    assertEquals(DOWNLOAD, ExploreNetworkPolicy.classifyChunk(new URL("https://example.test/maps/1/countries.txt.sig"), false));
    assertEquals(ONLINE_FEATURE, ExploreNetworkPolicy.classifyChunk(new URL("https://example.test/maps/1/Latvia.mwm"), true));
    assertEquals(ONLINE_FEATURE, ExploreNetworkPolicy.classifyChunk(new URL("https://example.test/analytics"), false));
    assertEquals(ONLINE_FEATURE, ExploreNetworkPolicy.classifyChunk(new URL("https://user:secret@example.test/Latvia.mwm"), false));
    assertEquals(ONLINE_FEATURE, ExploreNetworkPolicy.classifyChunk(new URL("https://example.test/other?file=Latvia.mwm"), false));
    assertEquals(ONLINE_FEATURE, ExploreNetworkPolicy.classifyChunk(new URL("https://example.test/Latvia.mwm?token=private"), false));
    assertEquals(ONLINE_FEATURE, ExploreNetworkPolicy.classifyChunk(new URL("https://example.test/Latvia.mwm#private"), false));
  }

  @Test public void validateMapRedirects() throws Exception
  {
    URL original = new URL("https://cdn.example/maps/1/Latvia.mwm");
    assertTrue(ExploreNetworkPolicy.allowsMapRedirect(original, new URL("https://mirror.example/Latvia.mwm")));
    assertFalse(ExploreNetworkPolicy.allowsMapRedirect(original, new URL("http://mirror.example/Latvia.mwm")));
    assertFalse(ExploreNetworkPolicy.allowsMapRedirect(original, new URL("https://example.test/analytics")));
    assertFalse(ExploreNetworkPolicy.allowsMapRedirect(original, new URL("https://user:token@mirror.example/Latvia.mwm")));
    assertFalse(ExploreNetworkPolicy.allowsMapRedirect(original, new URL("https://mirror.example/Latvia.mwm?id=private")));
  }

  @Test public void metadataEndpoint() throws Exception
  {
    assertTrue(ExploreNetworkPolicy.isMapMetadata(new URL("https://cdn-us-1.comaps.app/servers")));
    assertFalse(ExploreNetworkPolicy.isMapMetadata(new URL("https://example.test/servers")));
    assertFalse(ExploreNetworkPolicy.isMapMetadata(new URL("https://cdn-us-1.comaps.app/servers?id=private")));
    assertFalse(ExploreNetworkPolicy.isMapMetadata(new URL("http://cdn-us-1.comaps.app/servers")));
  }

  @Test public void metadataOnly()
  {
    assertEquals(DOWNLOAD, ExploreNetworkPolicy.classifyHttp(true, "GET", false, false));
    assertEquals(ONLINE_FEATURE, ExploreNetworkPolicy.classifyHttp(false, "GET", false, false));
    assertEquals(ONLINE_FEATURE, ExploreNetworkPolicy.classifyHttp(true, "POST", true, false));
    assertEquals(ONLINE_FEATURE, ExploreNetworkPolicy.classifyHttp(true, "GET", false, true));
  }
}
