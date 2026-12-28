package app.organicmaps.maplayer;

import android.app.Dialog;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.DialogFragment;
import androidx.fragment.app.FragmentManager;
import app.organicmaps.R;
import app.organicmaps.sdk.widget.placepage.ExploreCoordinates;
import app.organicmaps.util.Utils;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.WriterException;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;
import java.util.EnumMap;

/** A QR code containing only a selected WGS84 point. No remote services. */
public final class PointQrDialog extends DialogFragment
{
  private static final String TAG = "ExploreSensePointQr";
  private static final String ARG_URI = "geo_uri";

  public static void show(FragmentManager manager, double latitude, double longitude)
  {
    String uri = ExploreCoordinates.geoUri(latitude, longitude);
    if (uri == null || manager.isStateSaved() || manager.findFragmentByTag(TAG) != null)
      return;
    PointQrDialog dialog = new PointQrDialog();
    Bundle args = new Bundle();
    args.putString(ARG_URI, uri);
    dialog.setArguments(args);
    dialog.show(manager, TAG);
  }

  static BitMatrix encode(String uri) throws WriterException
  {
    EnumMap<EncodeHintType, Object> hints = new EnumMap<>(EncodeHintType.class);
    hints.put(EncodeHintType.MARGIN, 4);
    hints.put(EncodeHintType.ERROR_CORRECTION, ErrorCorrectionLevel.M);
    return new QRCodeWriter().encode(uri, BarcodeFormat.QR_CODE, 0, 0, hints);
  }

  @NonNull
  @Override
  public Dialog onCreateDialog(@Nullable Bundle state)
  {
    String uri = requireArguments().getString(ARG_URI, "");
    MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(requireContext())
        .setTitle(R.string.es_qr_point_title)
        .setPositiveButton(android.R.string.ok, null);
    try
    {
      BitMatrix matrix = encode(uri);
      LinearLayout content = new LinearLayout(requireContext());
      content.setOrientation(LinearLayout.VERTICAL);
      content.setGravity(Gravity.CENTER_HORIZONTAL);
      int margin = Math.round(16 * getResources().getDisplayMetrics().density);
      content.setPadding(margin, 0, margin, margin);
      View qr = new QrView(requireContext(), matrix);
      qr.setContentDescription(getString(R.string.es_qr_point_title) + ": " + uri);
      int size = Math.round(Math.min(280, Math.max(100,
          Math.min(getResources().getConfiguration().screenWidthDp - 96,
                   getResources().getConfiguration().screenHeightDp - 220))) *
          getResources().getDisplayMetrics().density);
      content.addView(qr, new LinearLayout.LayoutParams(
          LinearLayout.LayoutParams.MATCH_PARENT, size));
      TextView text = new TextView(requireContext());
      text.setText(uri);
      text.setGravity(Gravity.CENTER);
      text.setTextIsSelectable(true);
      content.addView(text);
      text.setTextSize(15);
      text.setTypeface(android.graphics.Typeface.MONOSPACE);
      text.setPadding(0,margin/2,0,margin/2);
      com.google.android.material.button.MaterialButton copy=
          (com.google.android.material.button.MaterialButton)android.view.LayoutInflater
              .from(requireContext()).inflate(R.layout.es_instrument_button_secondary,content,false);
      copy.setText(R.string.es_qr_copy);
      copy.setOnClickListener(v -> Utils.copyTextToClipboard(requireContext(),uri));
      content.addView(copy,new LinearLayout.LayoutParams(
          LinearLayout.LayoutParams.MATCH_PARENT,LinearLayout.LayoutParams.WRAP_CONTENT));
      TextView info = new TextView(requireContext());
      info.setText(R.string.es_qr_point_summary);
      info.setGravity(Gravity.CENTER);
      info.setTextSize(14);
      info.setPadding(0, margin, 0, 0);
      content.addView(info);
      android.widget.ScrollView scroll = new android.widget.ScrollView(requireContext());
      scroll.addView(content);
      builder.setView(scroll);
    }
    catch (WriterException | IllegalArgumentException e)
    {
      builder.setMessage(R.string.es_qr_error);
    }
    return builder.create();
  }

  private static final class QrView extends View
  {
    private final BitMatrix mMatrix;
    private final Paint mPaint = new Paint();

    QrView(Context context, BitMatrix matrix)
    {
      super(context);
      mMatrix = matrix;
      mPaint.setColor(Color.BLACK);
      mPaint.setAntiAlias(false);
    }

    @Override
    protected void onDraw(Canvas canvas)
    {
      super.onDraw(canvas);
      // Integer-sized modules and a white quiet zone in every application theme.
      canvas.drawColor(Color.WHITE);
      int module = Math.min(getWidth() / mMatrix.getWidth(), getHeight() / mMatrix.getHeight());
      if (module < 1)
        return;
      int left = (getWidth() - module * mMatrix.getWidth()) / 2;
      int top = (getHeight() - module * mMatrix.getHeight()) / 2;
      for (int y = 0; y < mMatrix.getHeight(); y++)
        for (int x = 0; x < mMatrix.getWidth(); x++)
          if (mMatrix.get(x, y))
            canvas.drawRect(left + x * module, top + y * module,
                left + (x + 1) * module, top + (y + 1) * module, mPaint);
    }
  }
}
