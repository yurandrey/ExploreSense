package app.organicmaps.widget;

import android.content.Context;
import android.util.AttributeSet;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;

/** A row of wrap-content actions/readouts that stacks rather than clipping.
 * Only for short groups of controls; not for arbitrary content containers.
 * Children remain the same views (including focus, listeners and IDs). */
public final class AdaptiveActionRow extends LinearLayout
{
  public AdaptiveActionRow(Context context) { super(context); }
  public AdaptiveActionRow(Context context,AttributeSet attrs) { super(context,attrs); }

  @Override protected void onMeasure(int widthSpec,int heightSpec)
  {
    int available=MeasureSpec.getMode(widthSpec)==MeasureSpec.UNSPECIFIED?
        Integer.MAX_VALUE:Math.max(0,MeasureSpec.getSize(widthSpec)-getPaddingLeft()-getPaddingRight());
    long required=0;
    int count=0;
    for(int i=0;i<getChildCount();i++)
    {
      View child=getChildAt(i);
      if(child.getVisibility()==GONE) continue;
      LayoutParams p=(LayoutParams)child.getLayoutParams();
      // Measure natural width without the previous pass's weights or width.
      child.measure(MeasureSpec.makeMeasureSpec(0,MeasureSpec.UNSPECIFIED),
          MeasureSpec.makeMeasureSpec(0,MeasureSpec.UNSPECIFIED));
      required+=(long)child.getMeasuredWidth()+p.leftMargin+p.rightMargin;
      count++;
    }
    boolean stacked=count>1 && required>available;
    setOrientation(stacked?VERTICAL:HORIZONTAL);
    setGravity(Gravity.CENTER);
    for(int i=0;i<getChildCount();i++)
    {
      View child=getChildAt(i);
      LayoutParams p=(LayoutParams)child.getLayoutParams();
      // Controls with fixed height (e.g. spinner) still keep that height.
      boolean stretch=child instanceof android.widget.Button || child instanceof LinearLayout;
      p.width=stacked && stretch?ViewGroup.LayoutParams.MATCH_PARENT:ViewGroup.LayoutParams.WRAP_CONTENT;
      p.weight=!stacked && stretch?1:0;
    }
    super.onMeasure(widthSpec,heightSpec);
  }
}
