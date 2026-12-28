package app.organicmaps.terrain;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;

/** Standard 1-degree, square 1201/3601-node HGT only. Not a GeoTIFF reader. */
public final class HgtTileReader
{
  private HgtTileReader() {}

  public static int side(long bytes) throws IOException
  {
    if(bytes==2L*1201*1201) return 1201;
    if(bytes==2L*3601*3601) return 3601;
    throw new IOException("Unsupported HGT byte length: "+bytes);
  }

  /** Does not close the supplied stream. Rejects both short and trailing data. */
  public static TerrainGrid read(InputStream input,long bytes,TerrainTileKey key,
      TerrainGrid.Datum datum) throws IOException
  {
    if(input==null || key==null || datum==null) throw new IllegalArgumentException("Missing HGT metadata");
    int n=side(bytes);
    short[] values=new short[n*n];
    byte[] row=new byte[2*n];
    DataInputStream stream=new DataInputStream(input);
    for(int r=0;r<n;r++)
    {
      stream.readFully(row);
      for(int c=0;c<n;c++)
        values[r*n+c]=(short)(((row[2*c]&255)<<8)|(row[2*c+1]&255));
    }
    if(stream.read()!=-1) throw new IOException("Trailing HGT data");
    return new TerrainGrid(key.south(),key.west(),key.south()+1,key.west()+1,n,n,datum,values);
  }
}
