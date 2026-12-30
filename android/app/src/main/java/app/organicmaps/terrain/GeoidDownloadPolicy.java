// SPDX-License-Identifier: GPL-3.0-or-later
package app.organicmaps.terrain;

import java.net.URI;
import java.net.URL;
import java.io.IOException;

/** Only the pinned GeographicLib archive, including SourceForge mirrors.
 * Redirects may not change the resource, downgrade TLS or add credentials.
 * Never forward opaque tracking tokens or arbitrary query parameters. */
public final class GeoidDownloadPolicy
{
  private static final String PATH="/project/geographiclib/geoids-distrib/egm2008-5.zip";
  private static final String ROUTER="downloads.sourceforge.net";
  public static final int MAX_REDIRECTS=5;
  private static final int MAX_LOCATION=4096;
  private GeoidDownloadPolicy() {}

  private static void requireResource(URL url) throws IOException
  {
    if(url==null || !"https".equals(url.getProtocol()) ||
        url.getPort()!=-1 && url.getPort()!=443 ||
        url.getUserInfo()!=null || url.getRef()!=null || !PATH.equals(url.getPath()))
      throw new IOException("Unapproved geoid resource URL");
    String host=url.getHost();
    if(!ROUTER.equals(host) && !host.matches("[a-z0-9-]+\\.dl\\.sourceforge\\.net"))
      throw new IOException("Unapproved geoid mirror");
  }

  public static void requireAllowed(URL url) throws IOException
  {
    requireResource(url);
    String query=url.getQuery();
    if(query!=null && !"viasf=1".equals(query) &&
        !(ROUTER.equals(url.getHost()) &&
          query.matches("use_mirror=[a-z0-9-]{1,32}")))
      throw new IOException("Unapproved geoid resource query");
  }

  /** Sanitize a server-supplied redirect after validating its destination.
   * For the download router retain at most one bounded mirror shortname;
   * for mirror servers retain only the constant viasf=1 flag if supplied.
   * Everything else is dropped, not decoded or replayed. */
  public static URL redirect(URL previous,String location,int followed) throws IOException
  {
    requireAllowed(previous);
    if(location==null || location.isEmpty() || location.length()>MAX_LOCATION ||
        followed<0 || followed>=MAX_REDIRECTS)
      throw new IOException("Invalid geoid redirect");
    try
    {
      URL next=previous.toURI().resolve(location).toURL();
      requireResource(next);
      String raw=next.getQuery(),mirror=null;
      boolean viasf=false;
      if(raw!=null)
        for(String field:raw.split("&",-1))
        {
          if("viasf=1".equals(field)) viasf=true;
          else if(ROUTER.equals(next.getHost()) && field.startsWith("use_mirror="))
          {
            if(mirror!=null || !field.matches("use_mirror=[a-z0-9-]{1,32}"))
              throw new IOException("Invalid geoid mirror selector");
            mirror=field;
          }
        }
      String query=mirror!=null?mirror:viasf?"viasf=1":null;
      // Construct from validated constant path, scheme and approved host;
      // no untrusted raw authority, path, fragment, or query survives.
      URL sanitized=new URI("https",null,next.getHost(),-1,PATH,query,null).toURL();
      requireAllowed(sanitized);
      return sanitized;
    }
    catch(java.net.URISyntaxException | IllegalArgumentException e)
    { throw new IOException("Invalid geoid redirect URL",e); }
  }
}
