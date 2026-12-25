package app.organicmaps.settings;

import android.content.Context;
import android.widget.Toast;
import app.organicmaps.R;
import app.organicmaps.util.PaletteAlertDialogBuilder;
import java.io.IOException;
import java.util.ArrayList;

/** Select an existing note by stable ID, or open its shared editor. */
public final class NotePicker
{
  private NotePicker() {}
  public interface Selected { void onSelected(String id); }

  public static void show(Context context,Selected listener)
  {
    NotesStore store = NotesStore.open(context);
    try
    {
      var notes = store.attachmentPreviews();
      if (notes.isEmpty())
      {
        Toast.makeText(context,R.string.es_note_pick_empty,Toast.LENGTH_LONG).show();
        return;
      }
      ArrayList<String> ids = new ArrayList<>(notes.keySet());
      CharSequence[] labels = notes.values().toArray(new CharSequence[0]);
      for (int i = 0; i < labels.length; ++i)
        if (labels[i].length() == 0) labels[i] = context.getString(R.string.es_notes_untitled);
      new PaletteAlertDialogBuilder(context).setTitle(R.string.es_note_pick_title)
          .setItems(labels,(d,which) -> {
            try
            {
              String text = store.read(ids.get(which));
              if (text == null) throw new IOException("Note removed");
              listener.onSelected(ids.get(which));
            }
            catch (IOException ex) { Toast.makeText(context,R.string.es_notes_error,Toast.LENGTH_LONG).show(); }
          }).setNegativeButton(android.R.string.cancel,null).show();
    }
    catch (IOException ex) { Toast.makeText(context,R.string.es_notes_error,Toast.LENGTH_LONG).show(); }
  }

  public static android.content.Intent editIntent(Context context,String id)
  {
    return new android.content.Intent(context,NotesActivity.class).putExtra(NotesActivity.EXTRA_OPEN_ID,id);
  }
}
