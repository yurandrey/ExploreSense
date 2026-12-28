package app.organicmaps.util;

import android.content.Context;
import android.view.View;
import android.view.Window;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import app.organicmaps.MwmApplication;
import app.organicmaps.sdk.util.Config;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

/** Material dialog with the selected display palette, without replacing caller listeners. */
public final class PaletteAlertDialogBuilder extends MaterialAlertDialogBuilder
{
  public PaletteAlertDialogBuilder(@NonNull Context context)
  {
    super(context);
  }

  public PaletteAlertDialogBuilder(@NonNull Context context, int overrideThemeResId)
  {
    super(context, overrideThemeResId);
  }

  @NonNull
  @Override
  public AlertDialog create()
  {
    AlertDialog dialog = super.create();
    Window window = dialog.getWindow();
    if (window == null)
      return dialog;
    View decor = window.getDecorView();
    // Preserve each caller's actions while allowing the system to resize
    // ordinary input dialogs when the keyboard appears.
    int adjust=window.getAttributes().softInputMode & android.view.WindowManager.LayoutParams.SOFT_INPUT_MASK_ADJUST;
    if(adjust==android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_UNSPECIFIED)
    {
      int mode=window.getAttributes().softInputMode;
      window.setSoftInputMode((mode & ~android.view.WindowManager.LayoutParams.SOFT_INPUT_MASK_ADJUST) |
          android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
    }
    Runnable apply = () -> {
      if (MwmApplication.from(getContext()).getOrganicMaps().arePlatformAndCoreInitialized())
        DisplayPalette.applyDialog(window, Config.UiTheme.getCurrent());
    };
    decor.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
      @Override public void onViewAttachedToWindow(@NonNull View view) { apply.run(); }
      @Override public void onViewDetachedFromWindow(@NonNull View view)
      {
        DisplayPalette.applyDialog(window, Config.UiTheme.DEFAULT);
      }
    });
    if (decor.isAttachedToWindow())
      apply.run();
    return dialog;
  }
}
