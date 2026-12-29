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
