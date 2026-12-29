// SPDX-License-Identifier: GPL-3.0-or-later
package app.organicmaps.terrain;

import java.net.URL;
import java.io.IOException;

/** Only the pinned GeographicLib archive, including SourceForge mirrors.
 * Redirects may not change the resource, downgrade TLS or add credentials. */
public final class GeoidDownloadPolicy
{
  private static final String PATH="/project/geographiclib/geoids-distrib/egm2008-5.zip";
  public static final int MAX_REDIRECTS=5;
  private GeoidDownloadPolicy() {}

  public static void requireAllowed(URL url) throws IOException
  {
    if(url==null || !"https".equals(url.getProtocol()) ||
        url.getPort()!=-1 && url.getPort()!=443 ||
        url.getUserInfo()!=null || url.getRef()!=null || !PATH.equals(url.getPath()))
      throw new IOException("Unapproved geoid resource URL");
    String host=url.getHost();
    if(!"downloads.sourceforge.net".equals(host) &&
        !host.matches("[a-z0-9-]+\\.dl\\.sourceforge\\.net"))
      throw new IOException("Unapproved geoid mirror");
    String query=url.getQuery();
    if(query!=null && !"viasf=1".equals(query))
      throw new IOException("Unapproved geoid resource query");
  }

  public static URL redirect(URL previous,String location,int followed) throws IOException
  {
    requireAllowed(previous);
    if(location==null || location.isEmpty() || followed<0 || followed>=MAX_REDIRECTS)
      throw new IOException("Invalid geoid redirect");
    try
    {
      URL next=previous.toURI().resolve(location).toURL();
      requireAllowed(next);
      return next;
    }
    catch(java.net.URISyntaxException | IllegalArgumentException e)
    { throw new IOException("Invalid geoid redirect URL",e); }
  }
}
