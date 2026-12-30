// SPDX-License-Identifier: GPL-3.0-or-later
package app.organicmaps.terrain;

import java.io.IOException;
import java.net.URI;
import java.net.URL;
import org.junit.Test;
import static org.junit.Assert.*;

public final class GeoidDownloadPolicyTest
{
  private static final String PATH="/project/geographiclib/geoids-distrib/egm2008-5.zip";
  private static URL url(String s) throws IOException { return URI.create(s).toURL(); }

  @Test public void acceptsOnlyPinnedResourceAndKnownMirrorShape() throws IOException
  {
    URL original=Egm2008Resource.url();
    GeoidDownloadPolicy.requireAllowed(original);
    URL mirror=url("https://netix.dl.sourceforge.net"+PATH+"?viasf=1");
    assertEquals(mirror.toExternalForm(),GeoidDownloadPolicy.redirect(original,mirror.toExternalForm(),0).toExternalForm());
    GeoidDownloadPolicy.requireAllowed(url("https://downloads.sourceforge.net:443"+PATH));
  }

  @Test public void rejectsHostSpoofingAndUnrelatedResourceRequests() throws IOException
  {
    for(String candidate:new String[]{
        "https://downloads.sourceforge.net.evil.example"+PATH,
        "https://evil.example"+PATH,
        "https://netix.dl.sourceforge.net.evil.example"+PATH,
        "https://netix.dl.sourceforge.net/project/other/file.zip",
        "https://downloads.sourceforge.net"+PATH+"?token=private",
        "https://downloads.sourceforge.net"+PATH+"#fragment",
        "https://user@downloads.sourceforge.net"+PATH,
        "https://downloads.sourceforge.net:444"+PATH,
        "http://downloads.sourceforge.net"+PATH})
      assertThrows(IOException.class,()->GeoidDownloadPolicy.requireAllowed(url(candidate)));
  }

  @Test public void redirectsDiscardOpaqueParametersAndKeepOnlyRouting() throws IOException
  {
    URL original=Egm2008Resource.url();
    String mirror="https://netix.dl.sourceforge.net"+PATH;
    assertEquals(mirror+"?viasf=1",GeoidDownloadPolicy.redirect(original,
        mirror+"?r=private&ts=123&viasf=1&token=private&use_mirror=other",0).toString());
    assertEquals(mirror,GeoidDownloadPolicy.redirect(original,
        mirror+"?token=private&encoded=%26viasf%3D1",0).toString());
    String router=original.toString();
    assertEquals(router+"?use_mirror=netix",GeoidDownloadPolicy.redirect(original,
        router+"?r=&ts=123&use_mirror=netix&viasf=1",0).toString());
    assertThrows(IOException.class,()->GeoidDownloadPolicy.redirect(original,
        router+"?use_mirror=netix&use_mirror=other",0));
    assertThrows(IOException.class,()->GeoidDownloadPolicy.redirect(original,
        router+"?use_mirror=evil.example",0));
    assertThrows(IOException.class,()->GeoidDownloadPolicy.redirect(original,
        router+"?use_mirror=netix%26token%3Dprivate",0));
    assertThrows(IOException.class,()->GeoidDownloadPolicy.redirect(original,
        "https://evil.example"+PATH+"?viasf=1",0));
    assertThrows(IOException.class,()->GeoidDownloadPolicy.redirect(original,
        "https://netix.dl.sourceforge.net/project/other/file.zip?token=private",0));
    assertThrows(IOException.class,()->GeoidDownloadPolicy.redirect(original,
        mirror+"?x="+"a".repeat(4096),0));
    assertThrows(IOException.class,()->GeoidDownloadPolicy.requireAllowed(
        url(mirror+"?use_mirror=netix")));
  }

  @Test public void redirectsCannotEscapePolicyOrLoopIndefinitely() throws IOException
  {
    URL original=Egm2008Resource.url();
    assertThrows(IOException.class,()->GeoidDownloadPolicy.redirect(original,null,0));
    assertThrows(IOException.class,()->GeoidDownloadPolicy.redirect(original,"https://[",0));
    assertThrows(IOException.class,()->GeoidDownloadPolicy.redirect(original,"/other.zip",0));
    assertThrows(IOException.class,()->GeoidDownloadPolicy.redirect(original,
        "http://netix.dl.sourceforge.net"+PATH,0));
    assertThrows(IOException.class,()->GeoidDownloadPolicy.redirect(original,original.toString(),5));
    assertThrows(IOException.class,()->GeoidDownloadPolicy.redirect(original,original.toString(),-1));
  }
}
