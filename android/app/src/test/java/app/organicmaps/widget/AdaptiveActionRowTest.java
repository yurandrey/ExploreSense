package app.organicmaps.widget;

import android.app.Application;
import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE, application = Application.class, sdk = 28)
public final class AdaptiveActionRowTest
{
  private static final class TestButton extends Button
  {
    private final int naturalWidth;

    TestButton(Context context,int naturalWidth)
    {
      super(context);
      this.naturalWidth=naturalWidth;
    }

    @Override protected void onMeasure(int widthSpec,int heightSpec)
    {
      setMeasuredDimension(resolveSize(naturalWidth,widthSpec),resolveSize(48,heightSpec));
    }
  }

  private static void measure(AdaptiveActionRow row,int width)
  {
    row.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),
        View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED));
    row.layout(0,0,row.getMeasuredWidth(),row.getMeasuredHeight());
  }

  @Test public void stacksAndRestoresWithoutReplacingActions()
  {
    Context context=RuntimeEnvironment.getApplication();
    AdaptiveActionRow row=new AdaptiveActionRow(context);
    row.setBaselineAligned(false);
    Button first=new TestButton(context,130), second=new TestButton(context,150);
    first.setId(101);
    second.setId(102);
    int[] clicks={0};
    second.setOnClickListener(v->clicks[0]++);
    for(Button button:new Button[]{first,second})
      row.addView(button,new LinearLayout.LayoutParams(0,ViewGroup.LayoutParams.WRAP_CONTENT,1));

    measure(row,320);
    assertEquals(LinearLayout.HORIZONTAL,row.getOrientation());
    assertTrue(first.getRight()<=second.getLeft());

    measure(row,240);
    assertEquals(LinearLayout.VERTICAL,row.getOrientation());
    assertEquals(240,first.getMeasuredWidth());
    assertEquals(240,second.getMeasuredWidth());
    assertTrue(first.getBottom()<=second.getTop());
    assertSame(second,row.findViewById(102));
    second.performClick();
    assertEquals(1,clicks[0]);

    measure(row,320);
    assertEquals(LinearLayout.HORIZONTAL,row.getOrientation());
    assertSame(first,row.findViewById(101));
    assertTrue(first.getRight()<=second.getLeft());
  }

  @Test public void hiddenActionsDoNotForceStackingAndMarginsAreCounted()
  {
    Context context=RuntimeEnvironment.getApplication();
    AdaptiveActionRow row=new AdaptiveActionRow(context);
    Button first=new TestButton(context,100), second=new TestButton(context,100);
    for(Button button:new Button[]{first,second})
    {
      LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(0,ViewGroup.LayoutParams.WRAP_CONTENT,1);
      p.setMargins(5,0,5,0);
      row.addView(button,p);
    }
    measure(row,210);
    assertEquals(LinearLayout.VERTICAL,row.getOrientation());
    second.setVisibility(View.GONE);
    measure(row,210);
    assertEquals(LinearLayout.HORIZONTAL,row.getOrientation());
    second.setVisibility(View.VISIBLE);
    measure(row,230);
    assertEquals(LinearLayout.HORIZONTAL,row.getOrientation());
  }
}
