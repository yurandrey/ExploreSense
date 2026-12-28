package app.organicmaps.settings;

import android.content.Context;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import androidx.core.view.ViewCompat;
import app.organicmaps.R;
import app.organicmaps.util.ThemeUtils;
import app.organicmaps.util.WindowInsetUtils.ScrollableContentInsetsListener;
import com.google.android.material.card.MaterialCardView;

/** Shared theme-aware instrument layout: readable cards, predictable spacing and actions. */
final class InstrumentPage
{
  final ScrollView root;
  final LinearLayout body;
  private final Context context;

  InstrumentPage(Context context)
  {
    this.context = context;
    root = new ScrollView(context)
    {
      @Override protected void onMeasure(int widthSpec,int heightSpec)
      {
        if(getChildCount()==1 && MeasureSpec.getMode(widthSpec)!=MeasureSpec.UNSPECIFIED)
        {
          int available=Math.max(0,MeasureSpec.getSize(widthSpec)-getPaddingLeft()-getPaddingRight());
          ScrollView.LayoutParams params=(ScrollView.LayoutParams)getChildAt(0).getLayoutParams();
          params.width=Math.min(available,dp(680));
          params.gravity=Gravity.CENTER_HORIZONTAL;
        }
        super.onMeasure(widthSpec,heightSpec);
      }
    };
    root.setFillViewport(true);
    root.setClipToPadding(false);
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
    view.setLineSpacing(dp(2),1f);
    view.setPadding(0, dp(8), 0, dp(8));
    parent.addView(view, new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    return view;
  }

  LinearLayout row(LinearLayout parent)
  {
    LinearLayout row = new LinearLayout(context);
    row.setOrientation(LinearLayout.HORIZONTAL);
    row.setGravity(Gravity.CENTER_VERTICAL);
    parent.addView(row, new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    return row;
  }

  /** Short action groups stack when actual text no longer fits side by side. */
  LinearLayout buttonRow(LinearLayout parent)
  {
    LinearLayout row=new app.organicmaps.widget.AdaptiveActionRow(context);
    row.setOrientation(LinearLayout.HORIZONTAL);
    row.setBaselineAligned(false);
    parent.addView(row,new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.WRAP_CONTENT));
    return row;
  }

  /** A flat tonal card using the active light/dark palette. */
  LinearLayout card(LinearLayout parent)
  {
    MaterialCardView card=new MaterialCardView(context);
    card.setRadius(dp(16));
    card.setCardElevation(0);
    card.setStrokeWidth(0);
    card.setCardBackgroundColor(ThemeUtils.getColor(context,
        com.google.android.material.R.attr.colorSurfaceContainerLow));
    LinearLayout.LayoutParams outer=new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.WRAP_CONTENT);
    outer.setMargins(0,dp(6),0,dp(6));
    parent.addView(card,outer);
    LinearLayout content=new LinearLayout(context);
    content.setOrientation(LinearLayout.VERTICAL);
    content.setPadding(dp(16),dp(10),dp(16),dp(10));
    card.addView(content,new android.widget.FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.WRAP_CONTENT));
    return content;
  }

  TextView heading(LinearLayout parent,int label)
  {
    TextView title=text(parent,18,false);
    title.setTypeface(title.getTypeface(),Typeface.BOLD);
    title.setText(label);
    ViewCompat.setAccessibilityHeading(title,true);
    return title;
  }

  TextView readout(LinearLayout parent,int size,boolean monospace)
  {
    TextView value=text(parent,size,true);
    value.setTypeface(monospace?Typeface.MONOSPACE:Typeface.DEFAULT,Typeface.BOLD);
    return value;
  }

  TextView description(LinearLayout parent,int label)
  {
    TextView info=text(parent,14,false);
    info.setTextColor(ThemeUtils.getColor(context,com.google.android.material.R.attr.colorOnSurfaceVariant));
    info.setText(label);
    return info;
  }

  Button primaryButton(LinearLayout parent,int label)
  {
    return button(parent,label,true);
  }

  Button button(LinearLayout parent,int label)
  {
    return button(parent,label,false);
  }

  private Button button(LinearLayout parent,int label,boolean primary)
  {
    Button button=(Button)LayoutInflater.from(context).inflate(
        primary?R.layout.es_instrument_button_primary:R.layout.es_instrument_button_secondary,
        parent,false);
    button.setText(label);
    button.setAllCaps(false);
    button.setMinHeight(dp(48));
    button.setMinimumHeight(dp(48));
    LinearLayout.LayoutParams params=parent.getOrientation()==LinearLayout.HORIZONTAL?
        new LinearLayout.LayoutParams(0,ViewGroup.LayoutParams.WRAP_CONTENT,1):
        new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.WRAP_CONTENT);
    params.setMargins(dp(3),dp(2),dp(3),dp(2));
    parent.addView(button,params);
    return button;
  }
}
