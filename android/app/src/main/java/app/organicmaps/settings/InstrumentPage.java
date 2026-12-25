package app.organicmaps.settings;

import android.content.Context;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import androidx.core.view.ViewCompat;
import app.organicmaps.util.WindowInsetUtils.ScrollableContentInsetsListener;

/** Shared simple scrollable instrument-page layout. */
final class InstrumentPage
{
  final ScrollView root;
  final LinearLayout body;
  private final Context context;

  InstrumentPage(Context context)
  {
    this.context = context;
    root = new ScrollView(context);
    root.setFillViewport(true);
    ViewCompat.setOnApplyWindowInsetsListener(root, new ScrollableContentInsetsListener(root));
    body = new LinearLayout(context);
    body.setOrientation(LinearLayout.VERTICAL);
    int pad = dp(16);
    body.setPadding(pad, pad, pad, pad);
    root.addView(body, new ScrollView.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
  }

  int dp(float value)
  {
    return Math.round(context.getResources().getDisplayMetrics().density * value);
  }

  TextView text(LinearLayout parent, int sizeSp, boolean centered)
  {
    TextView view = new TextView(context);
    view.setTextSize(sizeSp);
    if (centered) view.setGravity(Gravity.CENTER_HORIZONTAL);
    view.setPadding(0, dp(8), 0, dp(8));
    parent.addView(view, new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    return view;
  }

  LinearLayout row(LinearLayout parent)
  {
    LinearLayout row = new LinearLayout(context);
    row.setOrientation(LinearLayout.HORIZONTAL);
    parent.addView(row, new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    return row;
  }

  Button button(LinearLayout parent, int label)
  {
    Button button = new Button(context);
    button.setText(label);
    LinearLayout.LayoutParams params = parent.getOrientation() == LinearLayout.HORIZONTAL ?
        new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1) :
        new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    parent.addView(button, params);
    return button;
  }
}
