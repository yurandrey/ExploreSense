package app.organicmaps.settings;

import androidx.fragment.app.Fragment;
import app.organicmaps.R;
import app.organicmaps.base.BaseToolbarActivity;

/** Direct map entry; uses the same instrument fragment as Settings. */
public final class InstrumentsActivity extends BaseToolbarActivity
{
  @Override protected int getToolbarTitle() { return R.string.es_live_instruments; }
  @Override protected int getContentLayoutResId() { return R.layout.activity_settings; }
  @Override protected Class<? extends Fragment> getFragmentClass() { return LiveInstrumentsFragment.class; }
}
