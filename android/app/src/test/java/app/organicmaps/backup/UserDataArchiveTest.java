package app.organicmaps.backup;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public class UserDataArchiveTest
{
  @Rule public TemporaryFolder folder = new TemporaryFolder();
  private static final byte[] KML = "<kml><Document><name>Test</name></Document></kml>"
      .getBytes(StandardCharsets.UTF_8);

  private File makeKmz(String... names) throws IOException
  {
    File file = folder.newFile();
    try (ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(file)))
    {
      for (String name : names)
      {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(KML);
        zip.closeEntry();
      }
    }
    return file;
  }

  @Test public void localAuthoritiesAreExplicit()
  {
    assertTrue(LocalBackupDocuments.isLocalAuthority("com.android.externalstorage.documents"));
    assertTrue(LocalBackupDocuments.isLocalAuthority("com.android.providers.downloads.documents"));
    assertFalse(LocalBackupDocuments.isLocalAuthority("com.google.android.apps.docs.storage"));
    assertFalse(LocalBackupDocuments.isLocalAuthority("com.android.externalstorage.documents.example"));
    assertFalse(LocalBackupDocuments.isLocalAuthority(null));
  }

  @Test public void verifiesCompleteNonemptyFile() throws Exception
  {
    byte[] hash = java.security.MessageDigest.getInstance("SHA-256").digest(KML);
    LocalBackupDocuments.verifyContents(new java.io.ByteArrayInputStream(KML), KML.length, hash);
  }

  @Test(expected = IOException.class)
  public void rejectsZeroLengthOutput() throws Exception
  {
    byte[] hash = java.security.MessageDigest.getInstance("SHA-256").digest(KML);
    LocalBackupDocuments.verifyContents(new java.io.ByteArrayInputStream(new byte[0]), KML.length, hash);
  }

  @Test(expected = IOException.class)
  public void rejectsModifiedOutputWithSameSize() throws Exception
  {
    byte[] hash = java.security.MessageDigest.getInstance("SHA-256").digest(KML);
    byte[] changed = KML.clone();
    changed[0] ^= 1;
    LocalBackupDocuments.verifyContents(new java.io.ByteArrayInputStream(changed), KML.length, hash);
  }

  @Test(expected = IOException.class)
  public void rejectsUnexpectedExtraBytes() throws Exception
  {
    byte[] hash = java.security.MessageDigest.getInstance("SHA-256").digest(KML);
    byte[] longer = java.util.Arrays.copyOf(KML, KML.length + 1);
    LocalBackupDocuments.verifyContents(new java.io.ByteArrayInputStream(longer), KML.length, hash);
  }

  @Test public void fixedNamesAndPreservedContent() throws IOException
  {
    File source = makeKmz("files/one.kml", "files/two.kml");
    File target = folder.newFile();
    UserDataArchive.normalizeKmz(source, target);
    try (ZipFile zip = new ZipFile(target))
    {
      assertEquals(2, zip.size());
      assertNull(zip.getEntry("files/one.kml"));
      for (int i = 1; i <= 2; ++i)
        try (java.io.InputStream in = zip.getInputStream(zip.getEntry("category_" + i + ".kml")))
        {
          byte[] actual = new byte[KML.length];
          new java.io.DataInputStream(in).readFully(actual);
          assertArrayEquals(KML, actual);
          assertEquals(-1, in.read());
        }
    }
  }

  @Test(expected = IOException.class)
  public void rejectsTraversal() throws IOException
  {
    UserDataArchive.normalizeKmz(makeKmz("../escape.kml"), folder.newFile());
  }

  @Test(expected = IOException.class)
  public void rejectsNonKmlPayload() throws IOException
  {
    UserDataArchive.normalizeKmz(makeKmz("files/one.kml", "secret.txt"), folder.newFile());
  }

  @Test(expected = IOException.class)
  public void rejectsEmptyPathComponent() throws IOException
  {
    UserDataArchive.normalizeKmz(makeKmz("files//one.kml"), folder.newFile());
  }

  @Test(expected = IOException.class)
  public void rejectsInvalidCentralDirectoryCrc() throws IOException
  {
    File source = makeKmz("one.kml");
    try (RandomAccessFile file = new RandomAccessFile(source, "rw"))
    {
      // Central file header signature 50 4b 01 02; CRC32 is at offset 16.
      long central = -1;
      for (long pos = 0; pos <= file.length() - 46; ++pos)
      {
        file.seek(pos);
        if (file.readInt() == 0x504b0102) { central = pos; break; }
      }
      assertTrue(central >= 0);
      file.seek(central + 16);
      int original = file.readUnsignedByte();
      file.seek(central + 16);
      file.writeByte(original ^ 1);
    }
    UserDataArchive.normalizeKmz(source, folder.newFile());
  }
}
