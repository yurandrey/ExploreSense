package app.organicmaps.widget.placepage;

import android.view.View;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.FragmentManager;
import app.organicmaps.sdk.bookmarks.data.FeatureId;

/** Read-only map reviews; no external review submission or URL resolution. */
public final class AddReviewController
{
  private final View mView;

  public AddReviewController(@NonNull View view, @NonNull FragmentManager ignored)
  {
    mView = view;
  }

  public void updateView(@Nullable String ignored, @NonNull FeatureId featureId)
  {
    mView.setVisibility(View.GONE);
    mView.setOnClickListener(null);
  }
}
