package app.organicmaps.help;

import android.os.Bundle;
import android.text.util.Linkify;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.view.ViewCompat;
import app.organicmaps.BuildConfig;
import app.organicmaps.R;
import app.organicmaps.base.BaseMwmFragment;
import app.organicmaps.sdk.Framework;
import app.organicmaps.sdk.util.DateUtils;
import app.organicmaps.util.Utils;
import app.organicmaps.util.WindowInsetUtils.ScrollableContentInsetsListener;

public class HelpFragment extends BaseMwmFragment
{
  @Override
  public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                           @Nullable Bundle savedInstanceState)
  {
    View root = inflater.inflate(R.layout.about, container, false);
    String version = BuildConfig.VERSION_NAME;
    if (!BuildConfig.GIT_HASH.isEmpty())
      version += " " + BuildConfig.GIT_HASH;
    ((TextView) root.findViewById(R.id.version)).setText(version);

    TextView osm = root.findViewById(R.id.osm_presentation);
    osm.setText(getString(R.string.osm_presentation,
        DateUtils.getShortDateFormatter().format(Framework.getDataVersion())) + "\n" +
        getString(R.string.es_osm_credit) + "\nhttps://www.openstreetmap.org/copyright");
    Linkify.addLinks(osm, Linkify.WEB_URLS);

    root.findViewById(R.id.code_repo).setOnClickListener(v ->
        Utils.openUrl(requireActivity(), "https://github.com/yurandrey/ExploreSense"));
    root.findViewById(R.id.report).setOnClickListener(v ->
        Utils.openUrl(requireActivity(), "https://github.com/yurandrey/ExploreSense/issues"));
    root.findViewById(R.id.privacy_policy).setOnClickListener(v ->
        new app.organicmaps.util.PaletteAlertDialogBuilder(requireContext())
            .setTitle(R.string.es_about_privacy)
            .setMessage(R.string.es_about_privacy_summary)
            .setPositiveButton(android.R.string.ok, null).show());
    root.findViewById(R.id.copyright).setOnClickListener(v ->
        ((HelpActivity) requireActivity()).stackFragment(CopyrightFragment.class,
            getString(R.string.copyright), null));
    ViewCompat.setOnApplyWindowInsetsListener(root, new ScrollableContentInsetsListener(root));
    return root;
  }
}
