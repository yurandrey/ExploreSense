package app.organicmaps.util.bottomsheet;

import android.content.res.ColorStateList;
import android.graphics.PorterDuff;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.RecyclerView;
import app.organicmaps.R;
import app.organicmaps.sdk.location.TrackRecorder;
import com.google.android.material.imageview.ShapeableImageView;
import com.google.android.material.textview.MaterialTextView;
import java.util.ArrayList;

public class MenuAdapter extends RecyclerView.Adapter<MenuAdapter.ViewHolder>
{
  private final ArrayList<MenuBottomSheetItem> dataSet;
  @Nullable
  private final MenuBottomSheetItem.OnClickListener onClickListener;

  public MenuAdapter(ArrayList<MenuBottomSheetItem> dataSet,
                     @Nullable MenuBottomSheetItem.OnClickListener onClickListener)
  {
    this.dataSet = dataSet;
    this.onClickListener = onClickListener;
  }

  private void onMenuItemClick(MenuBottomSheetItem item)
  {
    if (item.section) return;
    if (onClickListener != null)
      onClickListener.onClick();
    item.onClickListener.onClick();
  }

  @Override
  public int getItemViewType(int position)
  {
    return dataSet.get(position).section ? 1 : 0;
  }

  @NonNull
  @Override
  public ViewHolder onCreateViewHolder(ViewGroup viewGroup, int viewType)
  {
    View view = LayoutInflater.from(viewGroup.getContext()).inflate(
        viewType == 1 ? R.layout.es_bottom_sheet_section : R.layout.bottom_sheet_menu_item, viewGroup, false);
    return new ViewHolder(view);
  }

  @Override
  public void onBindViewHolder(ViewHolder viewHolder, final int position)
  {
    final MenuBottomSheetItem item = dataSet.get(position);
    viewHolder.getTitleTextView().setText(item.titleRes);
    if (item.section)
    {
      androidx.core.view.ViewCompat.setAccessibilityHeading(viewHolder.itemView, true);
      return;
    }
    final ShapeableImageView iv = viewHolder.getIconImageView();
    iv.setImageTintMode(viewHolder.iconTintMode);
    iv.setImageTintList(viewHolder.iconTint);
    iv.setImageResource(item.iconRes);
    viewHolder.getContainer().setOnClickListener((v) -> onMenuItemClick(item));
    viewHolder.getTitleTextView().setText(item.titleRes);
    MaterialTextView badge = viewHolder.getBadgeTextView();
    if (item.badgeCount > 0)
    {
      badge.setText(String.valueOf(item.badgeCount));
      badge.setVisibility(View.VISIBLE);
    }
    else
    {
      badge.setVisibility(View.GONE);
    }

    if (item.iconRes == R.drawable.ic_track_recording_off && TrackRecorder.nativeIsTrackRecordingEnabled())
    {
      iv.setImageResource(R.drawable.ic_track_recording_on);
      iv.setImageTintMode(null);
      viewHolder.getTitleTextView().setText(R.string.track_recording);
    }
  }

  @Override
  public int getItemCount()
  {
    return dataSet.size();
  }

  public static class ViewHolder extends RecyclerView.ViewHolder
  {
    private final LinearLayout container;
    private final ShapeableImageView iconImageView;
    private final MaterialTextView titleTextView;
    private final MaterialTextView badgeTextView;
    private final ColorStateList iconTint;
    private final PorterDuff.Mode iconTintMode;

    public ViewHolder(View view)
    {
      super(view);
      container = view.findViewById(R.id.bottom_sheet_menu_item);
      iconImageView = view.findViewById(R.id.bottom_sheet_menu_item_icon);
      titleTextView = view.findViewById(R.id.bottom_sheet_menu_item_text);
      badgeTextView = view.findViewById(R.id.bottom_sheet_menu_item_badge);
      iconTint = iconImageView == null ? null : iconImageView.getImageTintList();
      iconTintMode = iconImageView == null ? null : iconImageView.getImageTintMode();
    }

    public ShapeableImageView getIconImageView()
    {
      return iconImageView;
    }

    public MaterialTextView getTitleTextView()
    {
      return titleTextView;
    }

    public MaterialTextView getBadgeTextView()
    {
      return badgeTextView;
    }

    public LinearLayout getContainer()
    {
      return container;
    }
  }
}
