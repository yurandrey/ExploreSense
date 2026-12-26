package app.organicmaps.widget.placepage.sections;

import android.app.KeyguardManager;
import android.content.Context;
import android.os.Build;
import android.os.Bundle;
import android.text.TextUtils;
import android.text.util.Linkify;
import android.util.Base64;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.widget.LinearLayout;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentActivity;
import androidx.lifecycle.Observer;
import androidx.lifecycle.ViewModelProvider;
import app.organicmaps.R;
import app.organicmaps.sdk.bookmarks.data.Bookmark;
import app.organicmaps.sdk.bookmarks.data.BookmarkManager;
import app.organicmaps.sdk.bookmarks.data.MapObject;
import app.organicmaps.sdk.bookmarks.data.Track;
import app.organicmaps.sdk.util.StringUtils;
import app.organicmaps.util.UiUtils;
import app.organicmaps.util.Utils;
import app.organicmaps.widget.placepage.EditBookmarkFragment;
import app.organicmaps.widget.placepage.PlacePageViewModel;
import com.google.android.material.textview.MaterialTextView;

public class PlacePageBookmarkFragment extends Fragment implements View.OnClickListener, View.OnLongClickListener,
                                                                   Observer<MapObject>,
                                                                   EditBookmarkFragment.EditBookmarkListener
{
  private View mFrame;
  private MaterialTextView mTvBookmarkNote;
  @Nullable
  private WebView mWvBookmarkNote;

  private PlacePageViewModel mViewModel;

  private Bookmark currentBookmark;
  private Track currentTrack;

  @Nullable
  @Override
  public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                           @Nullable Bundle savedInstanceState)
  {
    mViewModel = new ViewModelProvider(requireActivity()).get(PlacePageViewModel.class);
    return inflater.inflate(R.layout.place_page_bookmark_fragment, container, false);
  }

  @Override
  public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState)
  {
    super.onViewCreated(view, savedInstanceState);

    mFrame = view;
    mTvBookmarkNote = mFrame.findViewById(R.id.tv__bookmark_notes);
    mTvBookmarkNote.setOnLongClickListener(this);
    view.findViewById(R.id.es_attach_note).setOnClickListener(v -> chooseNote());
  }

  private void initWebView()
  {
    mWvBookmarkNote = new WebView(requireContext());
    final WebSettings settings = mWvBookmarkNote.getSettings();
    settings.setJavaScriptEnabled(false);
    settings.setBlockNetworkLoads(true);
    settings.setAllowFileAccess(false);
    settings.setAllowContentAccess(false);
    settings.setDefaultTextEncodingName("UTF-8");
    final LinearLayout linearLayout = mFrame.findViewById(R.id.place_page_bookmark_layout);
    // Add the webview in last position
    linearLayout.addView(mWvBookmarkNote, linearLayout.getChildCount() - 1);
  }

  @Override
  public void onStart()
  {
    super.onStart();
    mViewModel.getMapObject().observe(requireActivity(), this);
  }

  @Override
  public void onStop()
  {
    super.onStop();
    mViewModel.getMapObject().removeObserver(this);
  }

  private String description()
  {
    return currentBookmark != null ? currentBookmark.getBookmarkDescription() :
        currentTrack != null ? currentTrack.getTrackDescription() : "";
  }

  private void updateLink(@Nullable String id)
  {
    String value = app.organicmaps.settings.NoteLinks.withLink(description(),id);
    if (currentBookmark != null)
    {
      Bookmark bookmark = currentBookmark;
      BookmarkManager.INSTANCE.notifyParametersUpdating(bookmark,bookmark.getName(),bookmark.getIcon(),value);
      Bookmark updated = BookmarkManager.INSTANCE.updateBookmarkPlacePage(bookmark.getBookmarkId());
      if (updated != null) mViewModel.setMapObject(updated);
    }
    else if (currentTrack != null)
    {
      Track track = currentTrack;
      BookmarkManager.INSTANCE.notifyParametersUpdating(track,track.getName(),track.getColor(),value);
      BookmarkManager.INSTANCE.updateTrackPlacePage();
    }
    updateBookmarkDetails();
  }

  private void chooseNote()
  {
    final Bookmark bookmark = currentBookmark;
    final Track track = currentTrack;
    if (bookmark == null && track == null) return;
    app.organicmaps.settings.NotePicker.show(requireContext(),id -> {
      if (!isAdded() || getView() == null || currentBookmark != bookmark || currentTrack != track) return;
      updateLink(id);
    });
  }

  private void updateLinkedNote()
  {
    String id = app.organicmaps.settings.NoteLinks.id(description());
    View attach = mFrame.findViewById(R.id.es_attach_note);
    ((android.widget.TextView)attach).setText(id == null ? R.string.es_note_attach : R.string.es_note_replace);
    MaterialTextView text = mFrame.findViewById(R.id.es_linked_note_text);
    View edit = mFrame.findViewById(R.id.es_edit_linked_note);
    View detach = mFrame.findViewById(R.id.es_detach_note);
    UiUtils.showIf(id != null,text);
    UiUtils.showIf(id != null,edit);
    UiUtils.showIf(id != null,detach);
    if (id == null) return;
    String value = null;
    String title = "";
    try
    {
      var store = app.organicmaps.settings.NotesStore.open(requireContext());
      value=store.read(id);
      if (value != null) title=store.titleOf(id);
    }
    catch (java.io.IOException ignored) {}
    text.setText(value == null ? getString(R.string.es_note_missing) :
        title.isEmpty() ? value : title+"\n\n"+value);
    UiUtils.showIf(value != null,edit);
    edit.setOnClickListener(v -> startActivity(app.organicmaps.settings.NotePicker.editIntent(requireContext(),id)));
    detach.setOnClickListener(v -> {
      if (id.equals(app.organicmaps.settings.NoteLinks.id(description()))) updateLink(null);
    });
  }

  @Override public void onResume()
  {
    super.onResume();
    if (mFrame != null) updateBookmarkDetails();
  }

  private void updateBookmarkDetails()
  {
    String notes = app.organicmaps.settings.NoteLinks.description(description());
    updateLinkedNote();
    if (TextUtils.isEmpty(notes))
    {
      UiUtils.hide(mTvBookmarkNote);
      if (mWvBookmarkNote != null)
        UiUtils.hide(mWvBookmarkNote);
    }
    else if (StringUtils.nativeIsHtml(notes))
    {
      if (mWvBookmarkNote == null)
        initWebView();
      // According to loadData documentation, HTML should be either base64 or percent encoded.
      // Default UTF-8 encoding for all content is set above in WebSettings.
      final String b64encoded = Base64.encodeToString(notes.getBytes(), Base64.DEFAULT);
      mWvBookmarkNote.loadData(b64encoded, Utils.TEXT_HTML, "base64");
      UiUtils.show(mWvBookmarkNote);
      UiUtils.hide(mTvBookmarkNote);
    }
    else
    {
      mTvBookmarkNote.setText(notes);
      Linkify.addLinks(mTvBookmarkNote, Linkify.WEB_URLS | Linkify.EMAIL_ADDRESSES | Linkify.PHONE_NUMBERS);
      UiUtils.show(mTvBookmarkNote);
      if (mWvBookmarkNote != null)
        UiUtils.hide(mWvBookmarkNote);
    }
  }

  @Override
  public void onClick(View v)
  {
    final FragmentActivity activity = requireActivity();
    if (currentBookmark != null)
    {
      EditBookmarkFragment.editBookmark(currentBookmark.getCategoryId(), currentBookmark.getBookmarkId(), activity,
                                        getChildFragmentManager(), PlacePageBookmarkFragment.this);
    }
    else if (currentTrack != null)
    {
      EditBookmarkFragment.editTrack(currentTrack.getCategoryId(), currentTrack.getTrackId(), activity,
                                        getChildFragmentManager(), PlacePageBookmarkFragment.this);
    }
  }

  @Override
  public boolean onLongClick(View v)
  {
    final String notes = mTvBookmarkNote.getText().toString();

    final Context ctx = requireContext();
    Utils.copyTextToClipboard(ctx, notes);

    KeyguardManager keyguardManager = (KeyguardManager) ctx.getSystemService(Context.KEYGUARD_SERVICE);
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || keyguardManager.isDeviceLocked())
    {
      Utils.showSnackbarAbove(mFrame.getRootView().findViewById(R.id.pp_buttons_layout), mFrame,
                              ctx.getString(R.string.copied_to_clipboard, notes));
    }
    return true;
  }

  @Override
  public void onChanged(@Nullable MapObject mapObject)
  {
    // MapObject could be something else than a bookmark if the user already has the place page
    // opened and clicks on a non-bookmarked POI.
    // This callback would be called before the fragment had time to be destroyed
    currentBookmark = null;
    currentTrack = null;
    if (mapObject != null && mapObject.isBookmark())
    {
      currentBookmark = (Bookmark) mapObject;
      updateBookmarkDetails();
    }
    if (mapObject != null && mapObject.isTrack())
    {
      currentTrack = (Track) mapObject;
      updateBookmarkDetails();
    }
    if (currentBookmark == null && currentTrack == null) updateBookmarkDetails();
    UiUtils.showIf(currentBookmark != null || currentTrack != null,mFrame.findViewById(R.id.es_attach_note));
  }

  @Override
  public void onBookmarkSaved(long bookmarkId, boolean movedFromCategory)
  {
    if (currentTrack != null && currentTrack.getTrackId() == bookmarkId)
    {
      BookmarkManager.INSTANCE.updateTrackPlacePage();
      updateBookmarkDetails();
      return;
    }
    Bookmark updatedBookmark = BookmarkManager.INSTANCE.updateBookmarkPlacePage(bookmarkId);
    if (updatedBookmark == null)
      return;
    mViewModel.setMapObject(updatedBookmark);
  }
}
