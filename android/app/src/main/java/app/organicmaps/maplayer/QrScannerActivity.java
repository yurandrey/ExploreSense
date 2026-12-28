package app.organicmaps.maplayer;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.camera.core.CameraSelector;
import androidx.camera.core.ImageAnalysis;
import androidx.camera.core.ImageProxy;
import androidx.camera.core.Preview;
import androidx.camera.lifecycle.ProcessCameraProvider;
import androidx.camera.view.PreviewView;
import androidx.core.content.ContextCompat;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import app.organicmaps.R;
import com.google.android.material.button.MaterialButton;
import com.google.common.util.concurrent.ListenableFuture;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.PlanarYUVLuminanceSource;
import com.google.zxing.ReaderException;
import com.google.zxing.RGBLuminanceSource;
import java.io.InputStream;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;
import java.nio.ByteBuffer;
import java.util.Collections;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/** In-app camera preview and QR decoding. Frames never leave memory. */
public final class QrScannerActivity extends AppCompatActivity
{
  public static final String EXTRA_POINT = "exploresense_qr_point";
  private final ExecutorService mDecoder = Executors.newSingleThreadExecutor();
  private final AtomicBoolean mFound = new AtomicBoolean(false);
  private PreviewView mPreview;
  private TextView mStatus;
  private MaterialButton mPermissionButton;
  private ProcessCameraProvider mProvider;
  private ImageAnalysis mAnalysis;
  private Preview mCameraPreview;
  private boolean mResumed;
  private boolean mStarting;
  private boolean mDecodingImage;
  private boolean mImageResultReady;
  private String mPendingImagePoint;
  private volatile int mGeneration;
  private volatile boolean mAcceptFrames;

  private final ActivityResultLauncher<String> mPermission =
      registerForActivityResult(new ActivityResultContracts.RequestPermission(), allowed -> {
        mPermissionButton.setVisibility(allowed ? android.view.View.GONE : android.view.View.VISIBLE);
        if (allowed)
          startCamera();
        else
          mStatus.setText(R.string.es_qr_permission_denied);
      });

  private final ActivityResultLauncher<String[]> mImagePicker =
      registerForActivityResult(new ActivityResultContracts.OpenDocument(), uri -> {
        if (uri != null)
          decodeImage(uri);
      });

  @Override
  protected void onCreate(Bundle state)
  {
    super.onCreate(state);
    LinearLayout root = new LinearLayout(this);
    root.setOrientation(LinearLayout.VERTICAL);
    int padding = dp(12);
    root.setPadding(padding, padding, padding, padding);
    ViewCompat.setOnApplyWindowInsetsListener(root, (view, insets) -> {
      androidx.core.graphics.Insets bars = insets.getInsets(
          WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
      view.setPadding(padding + bars.left, padding + bars.top, padding + bars.right, padding + bars.bottom);
      return insets;
    });
    LinearLayout header=new LinearLayout(this);
    header.setGravity(Gravity.CENTER_VERTICAL);
    TextView title = new TextView(this);
    title.setText(R.string.es_qr_scan);
    title.setTextSize(20);
    title.setTypeface(title.getTypeface(),android.graphics.Typeface.BOLD);
    androidx.core.view.ViewCompat.setAccessibilityHeading(title,true);
    header.addView(title,new LinearLayout.LayoutParams(0,
        LinearLayout.LayoutParams.WRAP_CONTENT,1));
    MaterialButton close=action(header,android.R.string.cancel,false);
    close.setOnClickListener(v->finish());
    header.addView(close,new LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.WRAP_CONTENT,LinearLayout.LayoutParams.WRAP_CONTENT));
    root.addView(header);

    // Guide only: the existing decoder still reads the entire camera frame.
    android.widget.FrameLayout finder=new android.widget.FrameLayout(this);
    finder.setBackgroundColor(android.graphics.Color.BLACK);
    mPreview = new PreviewView(this);
    mPreview.setImplementationMode(PreviewView.ImplementationMode.COMPATIBLE);
    mPreview.setScaleType(PreviewView.ScaleType.FIT_CENTER);
    finder.addView(mPreview,new android.widget.FrameLayout.LayoutParams(
        android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
        android.widget.FrameLayout.LayoutParams.MATCH_PARENT));
    android.view.View guide=new android.view.View(this)
    {
      private final android.graphics.Paint ink=new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
      @Override protected void onDraw(android.graphics.Canvas canvas)
      {
        super.onDraw(canvas);
        float side=Math.min(getWidth(),getHeight())*.65f;
        if(side<dp(48)) return;
        float l=(getWidth()-side)/2,t=(getHeight()-side)/2,r=l+side,b=t+side;
        float corner=side*.16f;
        ink.setColor(android.graphics.Color.WHITE);
        ink.setStrokeWidth(dp(3));
        ink.setStyle(android.graphics.Paint.Style.STROKE);
        android.graphics.Path path=new android.graphics.Path();
        path.moveTo(l,t+corner);path.lineTo(l,t);path.lineTo(l+corner,t);
        path.moveTo(r-corner,t);path.lineTo(r,t);path.lineTo(r,t+corner);
        path.moveTo(r,b-corner);path.lineTo(r,b);path.lineTo(r-corner,b);
        path.moveTo(l+corner,b);path.lineTo(l,b);path.lineTo(l,b-corner);
        canvas.drawPath(path,ink);
      }
    };
    guide.setImportantForAccessibility(android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    finder.addView(guide,new android.widget.FrameLayout.LayoutParams(
        android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
        android.widget.FrameLayout.LayoutParams.MATCH_PARENT));
    root.addView(finder,new LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,0,1));
    mStatus = new TextView(this);
    mStatus.setGravity(Gravity.CENTER);
    mStatus.setPadding(0, dp(12), 0, dp(12));
    mStatus.setText(R.string.es_qr_aim);
    androidx.core.view.ViewCompat.setAccessibilityLiveRegion(mStatus,
        android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE);
    root.addView(mStatus);
    mPermissionButton=action(root,R.string.es_qr_allow_camera,true);
    mPermissionButton.setOnClickListener(v -> mPermission.launch(Manifest.permission.CAMERA));
    mPermissionButton.setVisibility(hasPermission() ? android.view.View.GONE : android.view.View.VISIBLE);
    root.addView(mPermissionButton,new LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,LinearLayout.LayoutParams.WRAP_CONTENT));
    MaterialButton image=action(root,R.string.es_qr_scan_image,false);
    image.setOnClickListener(v -> {
      if (!mDecodingImage)
        mImagePicker.launch(new String[] {"image/*"});
    });
    root.addView(image,new LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,LinearLayout.LayoutParams.WRAP_CONTENT));
    setContentView(root);
    ViewCompat.requestApplyInsets(root);
    if (!hasPermission())
      mStatus.setText(R.string.es_qr_permission_denied);
  }

  private MaterialButton action(LinearLayout parent,int label,boolean primary)
  {
    MaterialButton button=(MaterialButton)getLayoutInflater().inflate(
        primary?R.layout.es_instrument_button_primary:R.layout.es_instrument_button_secondary,parent,false);
    button.setText(label);
    return button;
  }

  private int dp(int value)
  {
    return Math.round(value * getResources().getDisplayMetrics().density);
  }

  private boolean hasPermission()
  {
    return ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED;
  }

  @Override
  protected void onResume()
  {
    super.onResume();
    mResumed = true;
    mFound.set(false);
    mPermissionButton.setVisibility(hasPermission() ? android.view.View.GONE : android.view.View.VISIBLE);
    if (mImageResultReady) deliverImageResult();
    else if (hasPermission()) startCamera();
  }

  @Override
  protected void onPause()
  {
    mResumed = false;
    stopCamera();
    super.onPause();
  }

  @Override
  protected void onDestroy()
  {
    stopCamera();
    mImageResultReady=false;
    mPendingImagePoint=null;
    mDecoder.shutdownNow();
    super.onDestroy();
  }

  private void startCamera()
  {
    if (!mResumed || !hasPermission() || mStarting || mDecodingImage || mCameraPreview != null || mFound.get())
      return;
    mStarting = true;
    int generation = ++mGeneration;
    ListenableFuture<ProcessCameraProvider> future = ProcessCameraProvider.getInstance(this);
    future.addListener(() -> {
      if (!mResumed || generation != mGeneration || isFinishing() || isDestroyed())
        return;
      mStarting = false;
      try
      {
        mProvider = future.get();
        CameraSelector selector = mProvider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA) ?
            CameraSelector.DEFAULT_BACK_CAMERA : CameraSelector.DEFAULT_FRONT_CAMERA;
        mCameraPreview = new Preview.Builder().build();
        mCameraPreview.setSurfaceProvider(mPreview.getSurfaceProvider());
        mAnalysis = new ImageAnalysis.Builder()
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .build();
        mAcceptFrames = true;
        mAnalysis.setAnalyzer(mDecoder, image -> analyze(image, generation));
        mProvider.bindToLifecycle(this, selector, mCameraPreview, mAnalysis);
        mStatus.setText(R.string.es_qr_aim);
      }
      catch (Exception e)
      {
        stopCamera();
        mStatus.setText(R.string.es_qr_camera_error);
      }
    }, ContextCompat.getMainExecutor(this));
  }

  private void stopCamera()
  {
    ++mGeneration;
    mAcceptFrames = false;
    mStarting = false;
    if (mAnalysis != null)
      mAnalysis.clearAnalyzer();
    if (mProvider != null)
    {
      if (mAnalysis != null)
        mProvider.unbind(mAnalysis);
      if (mCameraPreview != null)
        mProvider.unbind(mCameraPreview);
    }
    mAnalysis = null;
    mCameraPreview = null;
    mProvider = null;
  }

  /** Decode only the image explicitly selected by the user. No persistent URI grant or file copy. */
  private void decodeImage(@NonNull Uri uri)
  {
    if (mDecodingImage || mImageResultReady || isFinishing() || isDestroyed())
      return;
    if (!"content".equals(uri.getScheme()))
    {
      mStatus.setText(R.string.es_qr_image_error);
      return;
    }
    mDecodingImage = true;
    stopCamera();
    mStatus.setText(R.string.es_qr_reading_image);
    mDecoder.execute(() -> {
      String point = null;
      Bitmap bitmap = null;
      try
      {
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        try (InputStream input = getContentResolver().openInputStream(uri))
        {
          if (input != null)
            BitmapFactory.decodeStream(input, null, options);
        }
        if (options.outWidth <= 0 || options.outHeight <= 0)
          throw new IllegalArgumentException("Invalid image dimensions");
        options.inSampleSize = 1;
        while (Math.max(options.outWidth, options.outHeight) / options.inSampleSize > 2048)
          options.inSampleSize *= 2;
        options.inJustDecodeBounds = false;
        options.inPreferredConfig = Bitmap.Config.ARGB_8888;
        try (InputStream input = getContentResolver().openInputStream(uri))
        {
          if (input != null)
            bitmap = BitmapFactory.decodeStream(input, null, options);
        }
        if (bitmap != null)
        {
          int width = bitmap.getWidth(), height = bitmap.getHeight();
          if ((long) width * height <= 4_300_000L)
          {
            int[] pixels = new int[width * height];
            bitmap.getPixels(pixels, 0, width, 0, 0, width, height);
            RGBLuminanceSource source = new RGBLuminanceSource(width, height, pixels);
            String raw = new QRCodeReader().decode(new BinaryBitmap(new HybridBinarizer(source)),
                Collections.singletonMap(DecodeHintType.TRY_HARDER, Boolean.TRUE)).getText();
            point = QrPointPayload.normalize(raw);
          }
        }
      }
      catch (java.io.IOException | ReaderException | RuntimeException ignored)
      {
        // Unreadable image, provider error or unsupported QR payload.
      }
      finally
      {
        if (bitmap != null)
          bitmap.recycle();
      }
      final String result = point;
      runOnUiThread(() -> {
        if (isFinishing() || isDestroyed())
          return;
        mDecodingImage = false;
        mPendingImagePoint=result;
        mImageResultReady=true;
        // A selected image may complete before the ActivityResult resumes us.
        // Never finish the scanner or deliver a point while it is in background.
        if(mResumed) deliverImageResult();
      });
    });
  }

  private void deliverImageResult()
  {
    if(!mResumed || !mImageResultReady || isFinishing() || isDestroyed()) return;
    String point=mPendingImagePoint;
    mPendingImagePoint=null;
    mImageResultReady=false;
    if(point!=null)
    {
      if(!mFound.compareAndSet(false,true)) return;
      stopCamera();
      setResult(RESULT_OK,new Intent().putExtra(EXTRA_POINT,point));
      finish();
    }
    else
    {
      mStatus.setText(R.string.es_qr_image_error);
      startCamera();
    }
  }

  private void analyze(@NonNull ImageProxy image, int generation)
  {
    try
    {
      if (!mAcceptFrames || generation != mGeneration || mFound.get())
        return;
      int width = image.getWidth(), height = image.getHeight();
      if (width <= 0 || height <= 0 || (long) width * height > 4_000_000L)
        return;
      ImageProxy.PlaneProxy plane = image.getPlanes()[0];
      ByteBuffer buffer = plane.getBuffer().duplicate();
      int base = buffer.position(), row = plane.getRowStride(), pixel = plane.getPixelStride();
      long last = (long) base + (long) (height - 1) * row + (long) (width - 1) * pixel;
      if (row <= 0 || pixel <= 0 || last >= buffer.limit())
        return;
      byte[] luminance = new byte[width * height];
      for (int y = 0; y < height; y++)
      {
        int start = base + y * row;
        if (pixel == 1)
        {
          buffer.position(start);
          buffer.get(luminance, y * width, width);
        }
        else
          for (int x = 0; x < width; x++)
            luminance[y * width + x] = buffer.get(start + x * pixel);
      }
      PlanarYUVLuminanceSource source = new PlanarYUVLuminanceSource(
          luminance, width, height, 0, 0, width, height, false);
      String raw = new QRCodeReader().decode(new BinaryBitmap(new HybridBinarizer(source)),
          Collections.singletonMap(DecodeHintType.TRY_HARDER, Boolean.TRUE)).getText();
      String point = QrPointPayload.normalize(raw);
      if (point == null)
      {
        runOnUiThread(() -> {
          if (mResumed && generation == mGeneration && !mFound.get())
            mStatus.setText(R.string.es_qr_unsupported);
        });
        return;
      }
      runOnUiThread(() -> {
        if (!mResumed || generation != mGeneration || isFinishing() ||
            !mFound.compareAndSet(false, true))
          return;
        stopCamera();
        setResult(RESULT_OK, new Intent().putExtra(EXTRA_POINT, point));
        finish();
      });
    }
    catch (ReaderException | RuntimeException ignored)
    {
      // No readable QR in this frame.
    }
    finally
    {
      image.close();
    }
  }
}
