package app.organicmaps.settings;

import androidx.fragment.app.Fragment;
import app.organicmaps.R;
import app.organicmaps.base.BaseToolbarActivity;

public final class AstronomyActivity extends BaseToolbarActivity
{
  @Override protected int getToolbarTitle() { return R.string.es_astro_title; }
  @Override protected int getContentLayoutResId() { return R.layout.activity_settings; }
  @Override protected Class<? extends Fragment> getFragmentClass() { return AstronomyFragment.class; }
}
