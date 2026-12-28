package app.organicmaps.util.bottomsheet;

public class MenuBottomSheetItem
{
  public final boolean section;
  public final int titleRes;
  public final int iconRes;
  public final int badgeCount;
  public final OnClickListener onClickListener;

  public MenuBottomSheetItem(int titleRes, int iconRes, OnClickListener onClickListener)
  {
    this(titleRes, iconRes, 0, onClickListener, false);
  }

  public MenuBottomSheetItem(int titleRes, int iconRes, int badgeCount, OnClickListener onClickListener)
  {
    this(titleRes, iconRes, badgeCount, onClickListener, false);
  }

  private MenuBottomSheetItem(int titleRes, int iconRes, int badgeCount,
                              OnClickListener onClickListener, boolean section)
  {
    this.titleRes = titleRes;
    this.iconRes = iconRes;
    this.badgeCount = badgeCount;
    this.onClickListener = onClickListener;
    this.section = section;
  }

  public static MenuBottomSheetItem section(int titleRes)
  {
    return new MenuBottomSheetItem(titleRes, 0, 0, () -> {}, true);
  }

  public interface OnClickListener
  {
    void onClick();
  }
}
