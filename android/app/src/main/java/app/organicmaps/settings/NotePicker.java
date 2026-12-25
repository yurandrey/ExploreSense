package app.organicmaps.settings;

import android.content.Context;
import android.text.TextUtils;
import android.widget.Toast;
import app.organicmaps.R;
import app.organicmaps.sdk.util.StringUtils;
import app.organicmaps.util.PaletteAlertDialogBuilder;
import java.io.IOException;
import java.util.ArrayList;

/** Explicitly attach a snapshot of a note, portable independently of local object IDs. */
public final class NotePicker
{
  private NotePicker() {}
  public interface Selected { void onSelected(String text); }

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
      new PaletteAlertDialogBuilder(context).setTitle(R.string.es_note_pick_title)
          .setItems(labels,(d,which) -> {
            try
            {
              String text = store.read(ids.get(which));
              if (text == null) throw new IOException("Note removed");
              listener.onSelected(text);
            }
            catch (IOException ex) { Toast.makeText(context,R.string.es_notes_error,Toast.LENGTH_LONG).show(); }
          }).setNegativeButton(android.R.string.cancel,null).show();
    }
    catch (IOException ex) { Toast.makeText(context,R.string.es_notes_error,Toast.LENGTH_LONG).show(); }
  }

  /** Preserve existing description, and never interpret inserted plain note text as HTML. */
  public static String appendDescription(String old,String note)
  {
    if (old == null) old = "";
    boolean oldHtml = StringUtils.nativeIsHtml(old);
    if (oldHtml || StringUtils.nativeIsHtml(note))
    {
      String plain = TextUtils.htmlEncode(note).replace("\n","<br/>");
      return (oldHtml ? old : TextUtils.htmlEncode(old).replace("\n","<br/>")) + "<br/><br/>" + plain;
    }
    return old.isEmpty() ? note : old+"\n\n"+note;
  }
}
