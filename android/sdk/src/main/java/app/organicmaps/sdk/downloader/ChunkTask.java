package app.organicmaps.sdk.downloader;

import android.os.AsyncTask;
import androidx.annotation.Keep;
import app.organicmaps.sdk.util.Constants;
import app.organicmaps.sdk.util.ExploreNetworkPolicy;
import app.organicmaps.sdk.util.NetworkActivityMonitor;
import app.organicmaps.sdk.util.StringUtils;
import app.organicmaps.sdk.util.Utils;
import app.organicmaps.sdk.util.log.Logger;
import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.MalformedURLException;
import java.net.URL;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

// Used from JNI.
@Keep
@SuppressWarnings({"unused", "deprecation"}) // https://github.com/organicmaps/organicmaps/issues/3632
class ChunkTask extends AsyncTask<Void, byte[], Integer>
{
  private static final String TAG = ChunkTask.class.getSimpleName();

  private static final int TIMEOUT_IN_SECONDS = 10;

  private final long mHttpCallbackID;
  private final String mUrl;
  private final long mBeg;
  private final long mEnd;
  private final long mExpectedFileSize;
  private byte[] mPostBody;
  private ExploreNetworkPolicy.Purpose mPurpose;
  private NetworkActivityMonitor.Record mNetworkRecord;

  private static final int IO_EXCEPTION = -1;
  private static final int WRITE_EXCEPTION = -2;
  private static final int INCONSISTENT_FILE_SIZE = -3;
  private static final int NON_HTTP_RESPONSE = -4;
  private static final int INVALID_URL = -5;
  private static final int CANCELLED = -6;

  private long mDownloadedBytes;

  private static final Executor sExecutors = Executors.newFixedThreadPool(4);

  public ChunkTask(long httpCallbackID, String url, long beg, long end, long expectedFileSize, byte[] postBody)
  {
    mHttpCallbackID = httpCallbackID;
    mUrl = url;
    mBeg = beg;
    mEnd = end;
    mExpectedFileSize = expectedFileSize;
    mPostBody = postBody;
  }

  @Override
  protected void onPreExecute()
  {}

  @Override
  protected void onPostExecute(Integer httpOrErrorCode)
  {
    // It seems like onPostExecute can be called (from GUI thread queue)
    // after the task was cancelled in destructor of HttpThread.
    // Reproduced by Samsung testers: touch Try Again for many times from
    // start activity when no connection is present.

    if (!isCancelled())
      nativeOnFinish(mHttpCallbackID, httpOrErrorCode, mBeg, mEnd);
  }

  @Override
  protected void onProgressUpdate(byte[]... data)
  {
    if (!isCancelled())
    {
      // Use progress event to save downloaded bytes.
      if (nativeOnWrite(mHttpCallbackID, mBeg + mDownloadedBytes, data[0], data[0].length))
        mDownloadedBytes += data[0].length;
      else
      {
        // Cancel downloading and notify about error.
        cancel(false);
        nativeOnFinish(mHttpCallbackID, WRITE_EXCEPTION, mBeg, mEnd);
      }
    }
  }

  void start()
  {
    executeOnExecutor(sExecutors, (Void[]) null);
  }

  private static long parseContentRange(String contentRangeValue)
  {
    if (contentRangeValue != null)
    {
      final int slashIndex = contentRangeValue.lastIndexOf('/');
      if (slashIndex >= 0)
      {
        try
        {
          return Long.parseLong(contentRangeValue.substring(slashIndex + 1));
        }
        catch (final NumberFormatException ex)
        {
          // Return -1 at the end of function
        }
      }
    }
    return -1;
  }

  @Override
  protected Integer doInBackground(Void... p)
  {
    HttpURLConnection urlConnection = null;
    /*
     * TODO improve reliability of connections & handle EOF errors.
     * <a href="http://stackoverflow.com/questions/19258518/android-httpurlconnection-eofexception">asd</a>
     */

    try
    {
      URL url = new URL(mUrl);
      mPurpose = ExploreNetworkPolicy.classifyChunk(url, mPostBody != null);
      if (!ExploreNetworkPolicy.allows(mPurpose))
        NetworkActivityMonitor.attempt(url, NetworkActivityMonitor.Kind.MAP_FILE, false);
      ExploreNetworkPolicy.requireAllowed(mPurpose);
      int err;
      int redirects = 0;
      while (true)
      {
        if (isCancelled())
          return CANCELLED;
        mNetworkRecord = NetworkActivityMonitor.attempt(url, NetworkActivityMonitor.Kind.MAP_FILE, true);
        urlConnection = (HttpURLConnection) url.openConnection();
        ExploreNetworkPolicy.register(urlConnection, mPurpose);
        Android7RootCertificateWorkaround.applyFixIfNeeded(urlConnection);
        urlConnection.setInstanceFollowRedirects(false);
        urlConnection.setUseCaches(false);
        urlConnection.setConnectTimeout(TIMEOUT_IN_SECONDS * 1000);
        urlConnection.setReadTimeout(TIMEOUT_IN_SECONDS * 1000);
        urlConnection.setRequestProperty("User-Agent", "ExploreSense");

        // Preserve the requested byte range on each authorized CDN redirect.
        if (!(mBeg == 0 && mEnd < 0))
        {
          if (mEnd > 0)
            urlConnection.setRequestProperty("Range", StringUtils.formatUsingUsLocale("bytes=%d-%d", mBeg, mEnd));
          else
            urlConnection.setRequestProperty("Range", StringUtils.formatUsingUsLocale("bytes=%d-", mBeg));
        }
        err = urlConnection.getResponseCode();
        mNetworkRecord.response(err);
        if (err != 301 && err != 302 && err != 303 && err != 307 && err != 308)
          break;

        String location = urlConnection.getHeaderField("Location");
        if (location == null || ++redirects > 5)
          return IO_EXCEPTION;
        URL target = new URL(url, location);
        if (!ExploreNetworkPolicy.allowsMapRedirect(url, target))
        {
          NetworkActivityMonitor.attempt(target, NetworkActivityMonitor.Kind.MAP_FILE, false);
          return IO_EXCEPTION;
        }
        ExploreNetworkPolicy.unregister(urlConnection);
        urlConnection.disconnect();
        urlConnection = null;
        url = target;
      }
      if (err == HttpURLConnection.HTTP_NOT_FOUND)
        return err;

      // When we didn't ask for chunks, code should be 200
      // When we asked for a chunk, code should be 206
      final boolean isChunk = !(mBeg == 0 && mEnd < 0);
      if ((isChunk && err != HttpURLConnection.HTTP_PARTIAL) || (!isChunk && err != HttpURLConnection.HTTP_OK))
      {
        // we've set error code so client should be notified about the error
        Logger.w(TAG, "Map download: server replied with code " + err + ", aborting download.");
        return INCONSISTENT_FILE_SIZE;
      }

      // Check for content size - are we downloading requested file or some router's garbage?
      if (mExpectedFileSize > 0)
      {
        long contentLength = parseContentRange(urlConnection.getHeaderField("Content-Range"));
        if (contentLength < 0)
          contentLength = urlConnection.getContentLength();

        // Check even if contentLength is invalid (-1), in this case it's not our server!
        if (contentLength != mExpectedFileSize)
        {
          // we've set error code so client should be notified about the error
          Logger.w(TAG, "Map download: invalid file size received (" + contentLength
                            + ") while expecting " + mExpectedFileSize + ". Aborting download.");
          return INCONSISTENT_FILE_SIZE;
        }
        // @TODO Else display received web page to user - router is redirecting us to some page
      }

      return downloadFromStream(new BufferedInputStream(urlConnection.getInputStream(), 128 * Constants.KB));
    }
    catch (final MalformedURLException ex)
    {
      Logger.e(TAG, "Invalid map download URL");
      return INVALID_URL;
    }
    catch (final IOException ex)
    {
      Logger.d(TAG, "Map download failed: " + ex.getClass().getSimpleName());
      return IO_EXCEPTION;
    }
    finally
    {
      if (urlConnection != null)
      {
        ExploreNetworkPolicy.unregister(urlConnection);
        urlConnection.disconnect();
      }
    }
  }

  private Integer downloadFromStream(InputStream stream)
  {
    // Because of timeouts in InputStream.read (for bad connection),
    // try to introduce dynamic buffer size to read in one query.
    final int[] arrSize = {128, 32, 1};
    int ret = IO_EXCEPTION;

    for (int size : arrSize)
    {
      try
      {
        ret = downloadFromStreamImpl(stream, size * Constants.KB);
        break;
      }
      catch (final IOException ex)
      {
        Logger.e(TAG, "Map download stream error at buffer size " + size + ": " + ex.getClass().getSimpleName());
      }
    }

    Utils.closeSafely(stream);
    return ret;
  }

  /**
   * @throws IOException
   */
  private int downloadFromStreamImpl(InputStream stream, int bufferSize) throws IOException
  {
    final byte[] tempBuf = new byte[bufferSize];

    int readBytes;
    while ((readBytes = stream.read(tempBuf)) > 0)
    {
      if (mNetworkRecord != null)
        mNetworkRecord.received(readBytes);
      if (!ExploreNetworkPolicy.allows(mPurpose))
        return IO_EXCEPTION;
      if (isCancelled())
        return CANCELLED;

      final byte[] chunk = new byte[readBytes];
      System.arraycopy(tempBuf, 0, chunk, 0, readBytes);

      publishProgress(chunk);
    }

    // -1 - means the end of the stream (success), else - some error occurred
    return (readBytes == -1 && ExploreNetworkPolicy.allows(mPurpose) ? HttpURLConnection.HTTP_OK : IO_EXCEPTION);
  }

  private static native boolean nativeOnWrite(long httpCallbackID, long beg, byte[] data, long size);
  private static native void nativeOnFinish(long httpCallbackID, long httpCode, long beg, long end);
}
