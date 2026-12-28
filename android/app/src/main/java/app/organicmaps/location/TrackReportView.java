package app.organicmaps.location;

import android.content.Context;
import android.graphics.Typeface;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import androidx.core.view.ViewCompat;
import app.organicmaps.R;
import app.organicmaps.util.ThemeUtils;
import com.google.android.material.card.MaterialCardView;

/** Presentation only: all quantities and their validity are supplied by the caller. */
final class TrackReportView
{
  final ScrollView root;
  private final Context context;
  private final LinearLayout body;

  TrackReportView(Context context)
  {
    this.context=context;
    root=new ScrollView(context);
    root.setFillViewport(false);
    body=new LinearLayout(context);
    body.setOrientation(LinearLayout.VERTICAL);
    body.setPadding(dp(16),dp(4),dp(16),dp(12));
    root.addView(body,new ScrollView.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.WRAP_CONTENT));
  }

  private int dp(int value)
  {
    return Math.round(context.getResources().getDisplayMetrics().density*value);
  }

  void section(int heading,String... rows)
  {
    MaterialCardView card=new MaterialCardView(context);
    card.setRadius(dp(16));
    card.setCardElevation(0);
    card.setStrokeWidth(0);
    card.setCardBackgroundColor(ThemeUtils.getColor(context,
        com.google.android.material.R.attr.colorSurfaceContainerLow));
    LinearLayout.LayoutParams outer=new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.WRAP_CONTENT);
    outer.setMargins(0,dp(5),0,dp(5));
    body.addView(card,outer);
    LinearLayout content=new LinearLayout(context);
    content.setOrientation(LinearLayout.VERTICAL);
    content.setPadding(dp(14),dp(12),dp(14),dp(12));
    card.addView(content,new android.widget.FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.WRAP_CONTENT));
    TextView title=text(content,context.getString(heading),17);
    title.setTypeface(title.getTypeface(),Typeface.BOLD);
    ViewCompat.setAccessibilityHeading(title,true);
    for(String row:rows)
      text(content,row,15).setTextIsSelectable(true);
  }

  void help(int label)
  {
    TextView view=text(body,context.getString(label),14);
    view.setTextColor(ThemeUtils.getColor(context,
        com.google.android.material.R.attr.colorOnSurfaceVariant));
  }

  private TextView text(LinearLayout parent,String value,int size)
  {
    TextView text=new TextView(context);
    text.setText(value);
    text.setTextSize(size);
    text.setLineSpacing(dp(2),1f);
    text.setPadding(0,dp(3),0,dp(3));
    parent.addView(text,new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.WRAP_CONTENT));
    return text;
  }
}
