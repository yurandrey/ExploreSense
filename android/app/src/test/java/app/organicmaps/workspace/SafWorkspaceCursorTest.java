package app.organicmaps.workspace;

import android.database.MatrixCursor;
import android.os.Bundle;
import android.provider.DocumentsContract;
import java.io.IOException;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.fail;

@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE, application = android.app.Application.class, sdk = 28)
public final class SafWorkspaceCursorTest
{
  private static void rejected(MatrixCursor cursor) throws Exception
  {
    try
    {
      SafWorkspace.requireCompleteCursor(cursor);
      fail("Incomplete cursor accepted");
    }
    catch(IOException expected) {}
  }

  @Test public void acceptsCompleteEmptyAndPopulatedListings() throws Exception
  {
    try(MatrixCursor cursor=new MatrixCursor(new String[]{"id"}))
    {
      SafWorkspace.requireCompleteCursor(cursor);
      cursor.addRow(new Object[]{"file"});
      Bundle extras=new Bundle();
      extras.putBoolean(DocumentsContract.EXTRA_LOADING,false);
      cursor.setExtras(extras);
      SafWorkspace.requireCompleteCursor(cursor);
    }
  }

  @Test public void rejectsLoadingEvenWhenRowsAreAvailable() throws Exception
  {
    try(MatrixCursor cursor=new MatrixCursor(new String[]{"id"}))
    {
      cursor.addRow(new Object[]{"file"});
      Bundle extras=new Bundle();
      extras.putBoolean(DocumentsContract.EXTRA_LOADING,true);
      cursor.setExtras(extras);
      rejected(cursor);
    }
  }

  @Test public void rejectsProviderErrorsAndMissingCursor() throws Exception
  {
    rejected(null);
    try(MatrixCursor cursor=new MatrixCursor(new String[]{"id"}))
    {
      Bundle extras=new Bundle();
      extras.putString(DocumentsContract.EXTRA_ERROR,"provider unavailable");
      cursor.setExtras(extras);
      rejected(cursor);
    }
  }

  @Test public void rejectsLateLoadingStateAfterReadingRows() throws Exception
  {
    try(MatrixCursor cursor=new MatrixCursor(new String[]{"id"}))
    {
      cursor.addRow(new Object[]{"file"});
      SafWorkspace.requireCompleteCursor(cursor);
      cursor.moveToNext();
      Bundle extras=new Bundle();
      extras.putBoolean(DocumentsContract.EXTRA_LOADING,true);
      cursor.setExtras(extras);
      rejected(cursor);
    }
  }
}
