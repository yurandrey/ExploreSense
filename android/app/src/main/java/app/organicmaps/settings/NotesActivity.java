package app.organicmaps.settings;

import androidx.fragment.app.Fragment;
import app.organicmaps.R;
import app.organicmaps.base.BaseToolbarActivity;

public final class NotesActivity extends BaseToolbarActivity
{
  public static final String EXTRA_OPEN_ID = "es_note_open_id";
  @Override protected int getToolbarTitle() { return R.string.es_notes_title; }
  @Override protected int getContentLayoutResId() { return R.layout.activity_settings; }
  @Override protected Class<? extends Fragment> getFragmentClass() { return NotesFragment.class; }
}
