package app.organicmaps.settings;

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleEventObserver;
import androidx.lifecycle.LifecycleOwner;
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

  private static Activity host(Context context)
  {
    while(context instanceof ContextWrapper wrapper)
    {
      if(context instanceof Activity activity) return activity;
      Context base=wrapper.getBaseContext();
      if(base==context) break;
      context=base;
    }
    return null;
  }

  private static boolean current(Activity activity,LifecycleOwner owner)
  {
    return !activity.isFinishing() && !activity.isDestroyed() &&
        owner.getLifecycle().getCurrentState().isAtLeast(Lifecycle.State.RESUMED);
  }

  public static void show(Context context,Selected listener)
  {
    Activity activity=host(context);
    if(!(activity instanceof LifecycleOwner owner) || !current(activity,owner)) return;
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
      boolean[] live={true};
      var dialog=new PaletteAlertDialogBuilder(context).setTitle(R.string.es_note_pick_title)
          .setItems(labels,(d,which) -> {
            if(!live[0] || !current(activity,owner)) return;
            live[0]=false;
            try
            {
              String id=ids.get(which);
              String preview=store.attachmentPreviews().get(id);
              if(preview==null || !preview.equals(notes.get(id)) || store.readNote(id)==null)
                throw new IOException("Reviewed note changed");
              listener.onSelected(id);
            }
            catch (IOException ex) { Toast.makeText(context,R.string.es_notes_error,Toast.LENGTH_LONG).show(); }
          }).setNegativeButton(android.R.string.cancel,null).create();
      LifecycleEventObserver observer=(source,event)->{
        if(event==Lifecycle.Event.ON_PAUSE || event==Lifecycle.Event.ON_DESTROY)
        {
          live[0]=false;
          dialog.dismiss();
        }
      };
      dialog.setOnDismissListener(d->{ live[0]=false; owner.getLifecycle().removeObserver(observer); });
      owner.getLifecycle().addObserver(observer);
      if(current(activity,owner)) dialog.show();
      else owner.getLifecycle().removeObserver(observer);
    }
    catch (IOException ex) { Toast.makeText(context,R.string.es_notes_error,Toast.LENGTH_LONG).show(); }
  }

  public static android.content.Intent editIntent(Context context,String id)
  {
    return new android.content.Intent(context,NotesActivity.class).putExtra(NotesActivity.EXTRA_OPEN_ID,id);
  }
}
