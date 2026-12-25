package app.organicmaps.settings;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.os.Bundle;
import android.text.InputFilter;
import android.text.InputType;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Toast;
import androidx.annotation.Keep;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import app.organicmaps.R;
import app.organicmaps.util.PaletteAlertDialogBuilder;
import java.io.File;
import java.io.IOException;

/** Explicitly opened local notes. Saves on Done or when leaving the editor. */
@Keep
public final class NotesFragment extends Fragment
{
  private InstrumentPage page;
  private NotesStore store;
  private EditText editor;
  private String editingId, savedText;
  private boolean existing;

  @Nullable @Override public View onCreateView(@NonNull LayoutInflater inflater,
      @Nullable ViewGroup parent, @Nullable Bundle state)
  {
    Context context = requireContext();
    page = new InstrumentPage(context);
    store = new NotesStore(new File(context.getNoBackupFilesDir(),"exploresense-notes"));
    renderList();
    if (state != null && state.getString("note_id") != null)
    {
      String id = state.getString("note_id");
      try
      {
        String stored = store.read(id);
        showEditor(id,stored,state.getString("note_text",stored == null ? "" : stored));
      }
      catch (IOException | IllegalArgumentException ex) { error(); }
    }
    return page.root;
  }

  private void error()
  {
    if (isAdded()) Toast.makeText(requireContext(),R.string.es_notes_error,Toast.LENGTH_LONG).show();
  }

  private void renderList()
  {
    editingId = savedText = null;
    editor = null;
    existing = false;
    page.body.removeAllViews();
    page.text(page.body,14,false).setText(R.string.es_notes_help);
    page.button(page.body,R.string.es_notes_new).setOnClickListener(v -> showEditor(NotesStore.newId(),null,""));
    try
    {
      var ids = store.list();
      if (ids.isEmpty()) page.text(page.body,16,true).setText(R.string.es_notes_empty);
      for (String id : ids)
      {
        Button button = new Button(requireContext());
        button.setAllCaps(false);
        button.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        button.setMaxLines(2);
        button.setEllipsize(android.text.TextUtils.TruncateAt.END);
        try
        {
          String value = store.read(id);
          if (value == null) continue;
          String preview = value.trim();
          if (preview.length() > 160) preview = preview.substring(0,160);
          button.setText(preview.isEmpty() ? getString(R.string.es_notes_untitled) : preview);
        }
        catch (IOException ex) { button.setText(R.string.es_notes_error); }
        page.body.addView(button,new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.WRAP_CONTENT));
        button.setOnClickListener(v -> {
          try
          {
            String value = store.read(id);
            if (value == null) { renderList(); return; }
            showEditor(id,value,value);
          }
          catch (IOException ex) { error(); }
        });
        button.setOnLongClickListener(v -> { confirmDelete(id); return true; });
      }
    }
    catch (IOException ex) { error(); }
  }

  private void showEditor(String id, @Nullable String stored, String draft)
  {
    editingId = id;
    existing = stored != null;
    savedText = stored;
    page.body.removeAllViews();
    editor = new EditText(requireContext());
    editor.setGravity(Gravity.TOP | Gravity.START);
    editor.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE |
        InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
    editor.setFilters(new InputFilter[]{new InputFilter.LengthFilter(NotesStore.MAX_CHARS)});
    editor.setMinLines(8);
    editor.setHint(R.string.es_notes_hint);
    editor.setText(draft);
    page.body.addView(editor,new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.WRAP_CONTENT));
    LinearLayout actions = page.row(page.body);
    page.button(actions,R.string.es_notes_done).setOnClickListener(v -> {
      if (save()) renderList();
    });
    page.button(actions,R.string.es_notes_copy).setOnClickListener(v -> {
      ClipboardManager clipboard = (ClipboardManager) requireContext().getSystemService(Context.CLIPBOARD_SERVICE);
      if (clipboard != null)
      {
        clipboard.setPrimaryClip(ClipData.newPlainText(getString(R.string.es_notes_title),editor.getText().toString()));
        Toast.makeText(requireContext(),R.string.es_notes_copied,Toast.LENGTH_SHORT).show();
      }
    });
    page.button(page.body,R.string.es_notes_delete).setOnClickListener(v -> confirmDelete(id));
  }

  private boolean save()
  {
    if (editor == null || editingId == null) return true;
    String value = editor.getText().toString();
    if (value.equals(savedText) || (!existing && value.trim().isEmpty())) return true;
    try
    {
      store.write(editingId,value);
      savedText = value;
      existing = true;
      return true;
    }
    catch (IOException | IllegalArgumentException ex) { error(); return false; }
  }

  private void confirmDelete(String id)
  {
    new PaletteAlertDialogBuilder(requireContext()).setTitle(R.string.es_notes_delete)
        .setMessage(R.string.es_notes_delete_confirm)
        .setNegativeButton(android.R.string.cancel,null)
        .setPositiveButton(R.string.es_notes_delete,(d,w) -> {
          try
          {
            store.delete(id);
            renderList();
          }
          catch (IOException ex) { error(); }
        }).show();
  }

  @Override public void onPause()
  {
    save();
    super.onPause();
  }

  @Override public void onSaveInstanceState(@NonNull Bundle out)
  {
    super.onSaveInstanceState(out);
    if (editor != null && editingId != null)
    {
      out.putString("note_id",editingId);
      out.putString("note_text",editor.getText().toString());
    }
  }

  @Override public void onDestroyView()
  {
    editor = null;
    page = null;
    super.onDestroyView();
  }
}
