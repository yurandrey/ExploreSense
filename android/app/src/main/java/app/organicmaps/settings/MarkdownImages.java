package app.organicmaps.settings;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.drawable.BitmapDrawable;
import android.net.Uri;
import android.text.style.ImageSpan;
import android.text.style.ReplacementSpan;
import app.organicmaps.R;
import app.organicmaps.backup.LocalBackupDocuments;
import app.organicmaps.workspace.MarkdownImageStore;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;

/** Only explicitly selected local JPEG/PNG files and verified private copies.
 * No general URI resolver, external intent, remote fetch or SVG/HTML decoder. */
final class MarkdownImages
{
  private static final long MAX_SOURCE_PIXELS = 40_000_000L;
  private static final int MAX_RENDER_IMAGES = 8;
  private final Context context;
  private final int width;
  private int rendered;

  MarkdownImages(Context context)
  {
    this.context = context.getApplicationContext();
    width = Math.max(1, Math.min(1200,
        context.getResources().getDisplayMetrics().widthPixels -
        Math.round(32 * context.getResources().getDisplayMetrics().density)));
  }

  private static MarkdownImageStore store(Context context) throws IOException
  {
    return new MarkdownImageStore(new File(context.getNoBackupFilesDir(), "exploresense-notes"));
  }

  static boolean local(Uri uri)
  {
    return LocalBackupDocuments.isLocal(uri) || uri != null &&
        "content".equals(uri.getScheme()) &&
        "com.android.providers.media.documents".equals(uri.getAuthority());
  }

  private static Bitmap decode(byte[] bytes) throws IOException
  {
    BitmapFactory.Options options = new BitmapFactory.Options();
    options.inJustDecodeBounds = true;
    BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
    if (options.outWidth < 1 || options.outHeight < 1 ||
        (long) options.outWidth * options.outHeight > MAX_SOURCE_PIXELS ||
        !("image/png".equals(options.outMimeType) || "image/jpeg".equals(options.outMimeType)))
      throw new IOException("Unsupported or oversized image");
    int sample = 1;
    while ((long) ((options.outWidth + sample - 1) / sample) *
        ((options.outHeight + sample - 1) / sample) > 800_000L) sample *= 2;
    options.inJustDecodeBounds = false;
    options.inSampleSize = sample;
    options.inPreferredConfig = Bitmap.Config.ARGB_8888;
    Bitmap bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
    if (bitmap == null) throw new IOException("Cannot decode image");
    if ((long) bitmap.getWidth() * bitmap.getHeight() > 800_000L)
    {
      bitmap.recycle();
      throw new IOException("Image rendering limit");
    }
    return bitmap;
  }

  static void validate(byte[] bytes) throws IOException
  {
    Bitmap bitmap=decode(bytes);
    bitmap.recycle();
  }

  static String importImage(Context context, Uri uri) throws IOException
  {
    if (!local(uri)) throw new IOException("Not a local image");
    byte[] data;
    try (InputStream in = context.getContentResolver().openInputStream(uri))
    {
      if (in == null) throw new IOException("Cannot open selected image");
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      byte[] buffer = new byte[8192];
      int count;
      while ((count = in.read(buffer)) != -1)
      {
        if (count > MarkdownImageStore.MAX_BYTES - out.size())
          throw new IOException("Image size limit");
        out.write(buffer,0,count);
      }
      data = out.toByteArray();
    }
    catch (RuntimeException ex) { throw new IOException("Image read failed", ex); }
    Bitmap bitmap = decode(data);
    bitmap.recycle();
    return store(context).put(data);
  }

  /** Worker-only bounded decode for inline source preview. Missing or
   * invalid images retain visible source rather than hiding their link. */
  static Bitmap inlineBitmap(Context context,String reference)
  {
    if(!MarkdownImageStore.validReference(reference)) return null;
    try { return decode(store(context).read(reference)); }
    catch(IOException | RuntimeException ignored) { return null; }
  }

  void beginRender() { rendered = 0; }

  Object span(String reference)
  {
    if (MarkdownImageStore.validReference(reference) && rendered < MAX_RENDER_IMAGES)
    {
      rendered++;
      try
      {
        Bitmap bitmap = decode(store(context).read(reference));
        BitmapDrawable drawable = new BitmapDrawable(context.getResources(), bitmap);
        double scale = Math.min(1.0, Math.min((double) width / bitmap.getWidth(),
            1200.0 / bitmap.getHeight()));
        drawable.setBounds(0,0,Math.max(1,(int)(bitmap.getWidth()*scale)),
            Math.max(1,(int)(bitmap.getHeight()*scale)));
        return new ImageSpan(drawable);
      }
      catch (IOException | RuntimeException ignored) {}
    }
    // A missing, unsupported or remote image is inert and visibly marked.
    String label = context.getString(R.string.es_notes_image_unavailable);
    return new ReplacementSpan()
    {
      @Override public int getSize(Paint paint, CharSequence text, int start, int end,
          Paint.FontMetricsInt fm)
      {
        return (int) Math.ceil(paint.measureText(label));
      }

      @Override public void draw(Canvas canvas, CharSequence text, int start, int end,
          float x, int top, int y, int bottom, Paint paint)
      {
        canvas.drawText(label, x, y, paint);
      }
    };
  }
}
