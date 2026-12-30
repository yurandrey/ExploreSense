// SPDX-License-Identifier: GPL-3.0-or-later
package app.organicmaps.terrain;

import java.io.*;
import java.net.URL;
import java.nio.file.Files;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import javax.net.ssl.HttpsURLConnection;

/** Explicit live-provider qualification on isolated CI, not a hermetic
 * unit test or the Android transport. Never uses personal locations. */
public final class RealProviderCheck
{
  private RealProviderCheck() {}

  private static void require(boolean ok,String message) throws IOException
  { if(!ok) throw new IOException(message); }

  private static File directory(File parent,String name) throws IOException
  {
    File result=new File(parent,name);
    require(result.mkdir(),"Cannot create provider test directory");
    return result;
  }

  private static InputStream open(URL url,boolean geoid,long limit) throws IOException
  {
    for(int redirects=0;;redirects++)
    {
      if(geoid) GeoidDownloadPolicy.requireAllowed(url);
      else
        require("https".equals(url.getProtocol()) && url.getPort()==-1 &&
            url.getUserInfo()==null && url.getQuery()==null && url.getRef()==null &&
            (url.getHost().equals(TerrainDownload.Provider.GLO30.host()) ||
             url.getHost().equals(TerrainDownload.Provider.GLO90.host())),"Invalid DEM URL");
      var conn=(HttpsURLConnection)url.openConnection();
      conn.setInstanceFollowRedirects(false);
      conn.setConnectTimeout(15000);conn.setReadTimeout(30000);
      conn.setUseCaches(false);conn.setRequestMethod("GET");
      conn.setRequestProperty("Accept-Encoding","identity");
      conn.setRequestProperty("User-Agent","ExploreSense provider qualification");
      try
      {
        int status=conn.getResponseCode();
        if(geoid && (status==301 || status==302 || status==303 || status==307 || status==308))
        {
          URL next=GeoidDownloadPolicy.redirect(url,conn.getHeaderField("Location"),redirects);
          System.out.println("Geoid redirect "+redirects+" to "+next.getHost()+
              " (sanitized query "+(next.getQuery()==null?"absent":"routing only")+")");
          url=next;
          conn.disconnect();
          continue;
        }
        require(status==200,"Provider HTTP "+status+" at "+url.getHost());
        String encoding=conn.getContentEncoding();
        require(encoding==null || "identity".equalsIgnoreCase(encoding),"Provider content encoding");
        long expected=conn.getContentLengthLong();
        require(expected==-1 || expected>0 && expected<=limit,"Provider content length");
        return new FilterInputStream(conn.getInputStream())
        {
          long count;
          private void received(int n) throws IOException
          {
            if(n>0) count+=n;
            require(count<=limit && (expected<0 || count<=expected),"Provider transfer exceeds bound");
            if(n<0) require(count>0 && (expected<0 || expected==count),"Truncated provider transfer");
          }
          @Override public int read(byte[] b,int off,int len) throws IOException
          { int n=in.read(b,off,len);received(n);return n; }
          @Override public int read() throws IOException
          { int n=in.read();received(n<0?-1:1);return n; }
          @Override public void close() throws IOException
          { try { super.close(); } finally { conn.disconnect(); } }
        };
      }
      catch(IOException | RuntimeException failure)
      { conn.disconnect();throw failure; }
    }
  }

  private static void dem(File work,TerrainDownload.Provider provider,TerrainTileKey key) throws Exception
  {
    File root=directory(work,"native"),scratch=directory(work,"scratch");
    var catalog=TerrainCatalog.production(root);
    var region=new TerrainRegion(key.south()+.2,key.west()+.2,key.south()+.8,key.west()+.8);
    var review=TerrainDownload.prepare(catalog,provider,List.of(region),256L*1024*1024,
        TerrainCoverage.Purpose.INTERIOR);
    require(review.allowed() && review.coverage().missingPrimary().equals(List.of(key)) &&
        review.coverage().missingHalo().isEmpty(),"Exact provider review");
    URL index=provider.index(),tile=provider.tile(key);
    File source=new File(work,"source.tif");
    var hash=MessageDigest.getInstance("SHA-256");
    int[] requests={0};
    var result=TerrainDownload.download(catalog,review,scratch,url->{
      requests[0]++;
      if(url.toString().equals(index.toString())) return open(url,false,4L*1024*1024);
      require(url.toString().equals(tile.toString()),"Unreviewed provider request");
      InputStream input=open(url,false,TerrainDownload.MAX_FILE);
      try
      {
        // Test-only copy to compare two independent decoders; production
        // download has only its original private scratch file.
        var out=Files.newOutputStream(source.toPath());
        return new FilterInputStream(new DigestInputStream(input,hash))
        {
          @Override public int read(byte[] b,int off,int len) throws IOException
          { int n=in.read(b,off,len);if(n>0) out.write(b,off,n);return n; }
          @Override public int read() throws IOException
          { int n=in.read();if(n>=0) out.write(n);return n; }
          @Override public void close() throws IOException
          { try { super.close(); } finally { out.close(); } }
        };
      }
      catch(IOException | RuntimeException failure) { input.close();throw failure; }
    },(done,total,k)->{},()->false);
    require(result.imported()==1 && result.unavailable().isEmpty() && requests[0]==2,
        "Expected one real provider tile");
    require(catalog.selectedId()==null && scratch.list().length==0,"Download cleanup/selection");
    System.out.println("Provider "+provider.id()+" tile "+provider.name(key)+
        " sourceBytes="+source.length()+" sha256="+HexFormat.of().formatHex(hash.digest()));
    File legacyRoot=directory(work,"legacy");
    var store=CopernicusStore.create(legacyRoot,provider.description(review.budget()));
    require(store.importTile(key,source),"Independent Java import");
    var javaSurface=store.source(4*1024*1024);
    catalog.verify(provider.id());
    int available=0;
    double min=Double.POSITIVE_INFINITY,max=Double.NEGATIVE_INFINITY;
    try(var nativeSurface=new NativeCopernicusSurface(new File(root,provider.id()),4*1024*1024))
    {
      nativeSurface.verifyAll();
      for(int y=1;y<=9;y++)
        for(int x=1;x<=9;x++)
        {
          var p=new TerrainGeometry.Point(key.south()+y/10.0,key.west()+x/10.0);
          var a=javaSurface.elevation(p);var b=nativeSurface.elevation(p);
          require(a.status()==b.status(),"Java/native provider status mismatch");
          if(a.available())
          {
            require(Math.abs(a.heightMeters()-b.heightMeters())<=0.200001,
                "Java/native provider sample mismatch");
            available++;
            min=Math.min(min,b.heightMeters());max=Math.max(max,b.heightMeters());
          }
        }
    }
    require(available>=60 && max-min>1,"Insufficient varied real terrain samples");
    var again=TerrainDownload.prepare(catalog,provider,List.of(region),review.budget(),
        TerrainCoverage.Purpose.INTERIOR);
    var reused=TerrainDownload.download(catalog,again,scratch,url->{
      throw new IOException("Unexpected fetch of installed tile");
    },(a,b,c)->{},()->false);
    require(reused.imported()==0 && again.missingCount()==0,"No repeat provider request");
    System.out.printf(java.util.Locale.ROOT,
        "Verified %d real samples; range %.2f..%.2f m; EST4 bytes=%d%n",
        available,min,max,catalog.list().get(0).dataset().recordBytes());
  }

  private static void geoid(File work) throws Exception
  {
    int[] requests={0};
    require(Egm2008Resource.install(work,url->{
      requests[0]++;
      require(url.toString().equals(Egm2008Resource.url().toString()),"Unreviewed geoid URL");
      return open(url,true,32L*1024*1024);
    },()->false),"Pinned archive installation");
    require(requests[0]==1,"Geoid request count");
    var javaGrid=Egm2008Resource.open(work);
    File file=Egm2008Resource.destination(work);
    try(var nativeGrid=new NativeGeoidCache())
    {
      var height=new HeightReference.Height(100,TerrainGrid.Datum.WGS84_ELLIPSOID);
      for(var p:List.of(new TerrainGeometry.Point(0,0),new TerrainGeometry.Point(46.5,7.5),
          new TerrainGeometry.Point(69.5,18.5),new TerrainGeometry.Point(90,0),
          new TerrainGeometry.Point(-90,0),new TerrainGeometry.Point(0,180),
          new TerrainGeometry.Point(0,-180)))
      {
        double expected=javaGrid.orthometricHeight(p,100);
        var actual=nativeGrid.normalize(file,height,p);
        require(actual.datum()==TerrainGrid.Datum.EGM2008 &&
            Math.abs(actual.meters()-expected)<1e-8,"Real geoid parity");
        System.out.printf(java.util.Locale.ROOT,"EGM2008 %.3f %.3f N=%.6f m%n",
            p.latitude(),p.longitude(),100-actual.meters());
      }
    }
    require(!Egm2008Resource.install(work,url->{throw new IOException("Unexpected geoid fetch");},
        ()->false),"Installed pinned geoid reused");
    System.out.println("Pinned EGM2008 archive and native ESG1 verified");
  }

  public static void main(String[] args) throws Exception
  {
    if(args.length!=2) throw new IllegalArgumentException("Expected provider case and fresh directory");
    File work=new File(args[1]);
    require(work.mkdir(),"Fresh provider directory required");
    switch(args[0])
    {
      case "glo30" -> dem(work,TerrainDownload.Provider.GLO30,new TerrainTileKey(46,7));
      case "glo90" -> dem(work,TerrainDownload.Provider.GLO90,new TerrainTileKey(69,18));
      case "egm2008" -> geoid(work);
      default -> throw new IllegalArgumentException("Unknown provider case");
    }
  }
}
