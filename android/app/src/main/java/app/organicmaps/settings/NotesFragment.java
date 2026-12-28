package app.organicmaps.settings;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.DocumentsContract;
import android.text.Editable;
import android.text.InputFilter;
import android.text.TextWatcher;
import android.text.InputType;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.NumberPicker;
import android.widget.TextView;
import android.widget.Toast;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.Keep;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import app.organicmaps.R;
import app.organicmaps.backup.LocalBackupDocuments;
import app.organicmaps.util.PaletteAlertDialogBuilder;
import app.organicmaps.workspace.MarkdownImportPlan;
import app.organicmaps.workspace.MarkdownPortableZip;
import app.organicmaps.workspace.MarkdownSourceEdit;
import app.organicmaps.workspace.MarkdownQuickInsert;
import app.organicmaps.workspace.MarkdownTasks;
import app.organicmaps.workspace.MarkdownEditHistory;
import app.organicmaps.workspace.MarkdownDraftStore;
import app.organicmaps.workspace.MarkdownNoteLinks;
import app.organicmaps.workspace.MarkdownMapLinks;
import app.organicmaps.workspace.MarkdownNoteSearch;
import app.organicmaps.workspace.MarkdownCallouts;
import app.organicmaps.workspace.WorkspaceNote;
import java.io.IOException;
import java.util.ArrayList;
import java.util.ArrayDeque;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Explicitly opened local notes. Saves on Done or when leaving the editor. */
@Keep
public final class NotesFragment extends Fragment implements app.organicmaps.base.OnBackPressListener
{
  private InstrumentPage page;
  private LinearLayout notesRoot, notesHeader;
  private NotesStore store;
  private EditText editor, titleEditor;
  private TextView renderedNote;
  private LinearLayout formatting;
  private MarkdownPreview markdownPreview;
  private MarkdownInlineEditor inlineEditor;
  private Button modeButton, undoButton, redoButton;
  private final MarkdownEditHistory history = new MarkdownEditHistory();
  private boolean replayingEdit;
  private enum NoteMode { READ, SOURCE, INLINE, PREVIEW }
  private NoteMode mode = NoteMode.INLINE;
  private String editingId, savedText, savedTitle;
  private boolean existing;
  private MarkdownDraftStore.Saved emergencyDraft;
  private boolean draftBusy;
  private String folder = "";
  private boolean directEditor;
  private final ArrayDeque<String> noteTrail = new ArrayDeque<>();
  private boolean linkBusy, searchBusy;
  private long searchGeneration, linkGeneration, editorRevision;
  private androidx.appcompat.app.AlertDialog linkDialog;
  private androidx.appcompat.app.AlertDialog searchDialog;
  private boolean workspaceViewRegistered;
  private ActivityResultLauncher<Intent> markdownImportLauncher, imageLauncher, packageImportLauncher, packageExportLauncher;
  private EditText imageEditor;
  private String imageSource;
  private int imageStart, imageEnd;
  private long imageGeneration, imageRevision;
  private boolean imageBusy;
  private Runnable pendingImageResult;
  private ExecutorService importExecutor;
  private final Handler importHandler = new Handler(Looper.getMainLooper());
  private boolean importBusy;
  private String importDestinationFolder = "";

  @Override public void onCreate(@Nullable Bundle state)
  {
    super.onCreate(state);
    importExecutor = Executors.newSingleThreadExecutor();
    markdownImportLauncher = registerForActivityResult(
        new ActivityResultContracts.StartActivityForResult(), result -> {
          if (result.getResultCode() != Activity.RESULT_OK || result.getData() == null) return;
          Uri selected = result.getData().getData();
          if (selected == null) return;
          if (!LocalBackupDocuments.isLocal(selected) || !DocumentsContract.isTreeUri(selected))
          {
            Toast.makeText(requireContext(), R.string.es_notes_import_local_only, Toast.LENGTH_LONG).show();
            return;
          }
          startMarkdownImport(selected, importDestinationFolder);
        });
    packageImportLauncher=registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result->{
      if(result.getResultCode()!=Activity.RESULT_OK || result.getData()==null || page==null) return;
      Uri source=result.getData().getData();
      if(!LocalBackupDocuments.isLocal(source))
      { linkMessage(R.string.es_notes_import_local_only); return; }
      previewPortablePackage(source,importDestinationFolder);
    });
    packageExportLauncher=registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result->{
      if(result.getResultCode()!=Activity.RESULT_OK || result.getData()==null || page==null) return;
      Uri destination=result.getData().getData();
      if(!LocalBackupDocuments.isLocal(destination))
      { linkMessage(R.string.es_notes_import_local_only); return; }
      exportPortablePackage(destination);
    });
    imageLauncher = registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
      if (result.getResultCode() != Activity.RESULT_OK || result.getData() == null)
      {
        clearImageSelection();
        return;
      }
      receiveImage(result.getData().getData());
    });
  }

  @Nullable @Override public View onCreateView(@NonNull LayoutInflater inflater,
      @Nullable ViewGroup parent, @Nullable Bundle state)
  {
    Context context = requireContext();
    NotesStore.openWorkspaceView();
    workspaceViewRegistered = true;
    page = new InstrumentPage(context);
    notesRoot=new LinearLayout(context);
    notesRoot.setOrientation(LinearLayout.VERTICAL);
    notesHeader=new LinearLayout(context);
    notesHeader.setOrientation(LinearLayout.VERTICAL);
    notesHeader.setPadding(page.dp(8),0,page.dp(8),0);
    final int headerPadding=page.dp(8);
    // The pinned header is a sibling of the inset-aware document scroll view.
    // Apply its own horizontal safe area (landscape cutouts/system bars).
    androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(notesHeader,(v,insets)->{
      var safe=insets.getInsets(app.organicmaps.util.WindowInsetUtils.TYPE_SAFE_DRAWING);
      v.setPadding(headerPadding+safe.left,0,headerPadding+safe.right,0);
      return insets;
    });
    notesRoot.addView(notesHeader,new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.WRAP_CONTENT));
    notesRoot.addView(page.root,new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,0,1));
    store = NotesStore.open(context);
    folder = state == null ? "" : state.getString("notes_folder","");
    importDestinationFolder = state == null ? folder :
        state.getString("notes_import_destination", folder);
    renderList();
    String requested = getArguments() == null ? null : getArguments().getString(NotesActivity.EXTRA_OPEN_ID);
    directEditor = state==null ? requested!=null : state.getBoolean("note_direct_editor",requested!=null);
    noteTrail.clear();
    if (state != null)
    {
      var trail=state.getStringArrayList("note_trail");
      if (trail!=null && trail.size()<=32) noteTrail.addAll(trail);
    }
    if(state!=null && state.containsKey("note_emergency_draft"))
    {
      try
      {
        var saved=draftStore().read(UUID.fromString(state.getString("note_emergency_draft")));
        restoreEmergencyDraft(saved);
      }
      catch(IOException | IllegalArgumentException ex) { linkMessage(R.string.es_notes_draft_error); }
      return notesRoot;
    }
    String id = state == null ? requested : state.getString("note_id",requested);
    if (id != null)
    {
      try
      {
        WorkspaceNote current=store.readNote(id);
        boolean hasDraft=state!=null && state.containsKey("note_text");
        // A failed save must not silently adopt a newer catalog version as
        // the base of an older draft after Activity recreation.
        String reviewed=hasDraft?state.getString("note_base"):null;
        String actual=current==null?"new":app.organicmaps.workspace.WorkspaceRevision.sha256(current.encode());
        boolean recoverCopy=hasDraft && !actual.equals(reviewed);
        if(recoverCopy)
        {
          id=NotesStore.newId();
          current=null;
          directEditor=false;
          noteTrail.clear();
          if(!folder.isEmpty() && !store.folders().contains(folder)) folder="";
        }
        else if(current!=null) folder=current.folder;
        else if(!hasDraft && (directEditor || state!=null && state.getBoolean("note_existing")))
          throw new IOException("Missing linked note");
        String stored=current==null?null:current.text;
        showEditor(id,stored,hasDraft?state.getString("note_text",""):(stored==null?"":stored));
        if(current!=null && titleEditor!=null)
        {
          // Keep the exact reviewed title/body as the optimistic save base.
          savedTitle=current.title;
          titleEditor.setText(current.title);
        }
        if(recoverCopy) linkMessage(R.string.es_notes_draft_recovered_copy);
        if (state != null && titleEditor != null)
        {
          if (state.containsKey("note_title"))
            titleEditor.setText(state.getString("note_title",""));
          String savedMode = state.getString("note_mode", mode.name());
          try { setNoteMode(NoteMode.valueOf(savedMode)); }
          catch (IllegalArgumentException ignored) {}
          int start=state.getInt("note_selection_start",-1), end=state.getInt("note_selection_end",-1);
          if(start>=0 && end>=0 && start<=editor.length() && end<=editor.length())
            editor.setSelection(start,end);
        }
      }
      catch (IOException | IllegalArgumentException ex) { error(); }
    }
    return notesRoot;
  }

  private void error()
  {
    if (isAdded()) Toast.makeText(requireContext(),R.string.es_notes_error,Toast.LENGTH_LONG).show();
  }

  private static final class MarkdownImportSummary
  {
    final int newNotes, unchangedNotes, newFolders;
    MarkdownImportSummary(int newNotes, int unchangedNotes, int newFolders)
    {
      this.newNotes = newNotes;
      this.unchangedNotes = unchangedNotes;
      this.newFolders = newFolders;
    }
  }

  private static MarkdownImportSummary reviewMarkdownImport(NotesStore.WorkspaceSnapshot expected,
      MarkdownImportPlan plan) throws IOException
  {
    Map<java.util.UUID, WorkspaceNote> existing = new LinkedHashMap<>();
    for (WorkspaceNote note : expected.notes)
      if (existing.put(note.id, note) != null) throw new IOException("Duplicate local note identity");
    Set<java.util.UUID> deleted = new LinkedHashSet<>();
    for (NotesStore.DeletionEvidence evidence : expected.deletions) deleted.add(evidence.noteId);
    int added = 0, unchanged = 0;
    for (WorkspaceNote note : plan.notes)
    {
      WorkspaceNote old = existing.get(note.id);
      if (old == null)
      {
        if (deleted.contains(note.id)) throw new IOException("Imported note has deletion evidence");
        added++;
      }
      else if (old.folder.equals(note.folder) && old.title.equals(note.title) && old.text.equals(note.text))
        unchanged++;
      else throw new IOException("Imported note identity conflicts with local note");
    }

    Map<String, String> folders = new java.util.TreeMap<>();
    for (String folder : expected.folders)
    {
      String old = folders.putIfAbsent(folder.toLowerCase(Locale.ROOT), folder);
      if (old != null && !old.equals(folder)) throw new IOException("Ambiguous local folder names");
    }
    if (!plan.destinationFolder.isEmpty() && !expected.folders.contains(plan.destinationFolder))
      throw new IOException("Import destination no longer exists");
    int newFolders = 0;
    for (String folder : plan.folders)
    {
      String old = folders.putIfAbsent(folder.toLowerCase(Locale.ROOT), folder);
      if (old != null && !old.equals(folder)) throw new IOException("Imported folder conflicts with local folder");
      if (old == null) newFolders++;
    }
    return new MarkdownImportSummary(added, unchanged, newFolders);
  }

  private void chooseMarkdownImport()
  {
    if (importBusy || markdownImportLauncher == null) return;
    importDestinationFolder = folder;
    Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
    intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
    markdownImportLauncher.launch(intent);
  }

  private void startMarkdownImport(Uri source, String destination)
  {
    if (importBusy || importExecutor == null || page==null || editor!=null || !folder.equals(destination)) return;
    long reviewGeneration=linkGeneration;
    InstrumentPage expectedPage=page;
    importBusy = true;
    Toast.makeText(requireContext(), R.string.es_notes_import_scanning, Toast.LENGTH_SHORT).show();
    Context context = requireContext().getApplicationContext();
    importExecutor.execute(() -> {
      try
      {
        var review = MarkdownFolderImport.scan(context, source, destination);
        MarkdownImportPlan plan = review.notes;
        NotesStore.WorkspaceSnapshot expected = NotesStore.workspaceSnapshot(context);
        MarkdownImportSummary summary = reviewMarkdownImport(expected, plan);
        importHandler.post(() -> {
          importBusy = false;
          if (!isAdded() || !isResumed() || page!=expectedPage || reviewGeneration!=linkGeneration || editor != null || !folder.equals(destination)) return;
          if (plan.paths.isEmpty() && summary.newFolders == 0)
          {
            Toast.makeText(requireContext(), R.string.es_notes_import_empty, Toast.LENGTH_LONG).show();
            return;
          }
          if (summary.newNotes == 0 && summary.newFolders == 0 && review.imageCount()==0)
          {
            Toast.makeText(requireContext(), R.string.es_notes_import_already, Toast.LENGTH_LONG).show();
            return;
          }
          showMarkdownImportReview(source, destination, expected, review, summary);
        });
      }
      catch (Exception ex)
      {
        importHandler.post(() -> {
          importBusy = false;
          if (isAdded()) Toast.makeText(requireContext(), R.string.es_notes_import_failed, Toast.LENGTH_LONG).show();
        });
      }
    });
  }

  private void showMarkdownImportReview(Uri source, String destination,
      NotesStore.WorkspaceSnapshot expected, MarkdownFolderImport.Review review, MarkdownImportSummary summary)
  {
    MarkdownImportPlan plan=review.notes;
    String message = getString(R.string.es_notes_import_message, plan.notes.size(),
        summary.newNotes, summary.unchangedNotes, summary.newFolders, (plan.totalBytes + 1023) / 1024);
    StringBuilder details = new StringBuilder(message);
    details.append("\n\n").append(getString(R.string.es_notes_folder_image_review,
        review.imageCount(),review.converted,review.unresolved));
    int shown = Math.min(8, plan.paths.size());
    for (int i = 0; i < shown; i++) details.append("\n\n").append(plan.paths.get(i));
    if (plan.paths.size() > shown)
      details.append("\n\n").append(getString(R.string.es_notes_import_more, plan.paths.size() - shown));
    long token=beginLinkReview();
    InstrumentPage expectedPage=page;
    linkDialog=new PaletteAlertDialogBuilder(requireContext())
        .setTitle(R.string.es_notes_import_title)
        .setMessage(details.toString())
        .setNegativeButton(android.R.string.cancel, null)
        .setPositiveButton(R.string.es_notes_import_confirm,
            (dialog, which) -> {
              if(token==linkGeneration && isResumed() && page==expectedPage && editor==null && folder.equals(destination))
                commitMarkdownImport(source, destination, expected, review);
            })
        .show();
  }

  private void commitMarkdownImport(Uri source, String destination,
      NotesStore.WorkspaceSnapshot expected, MarkdownFolderImport.Review reviewed)
  {
    if (importBusy || importExecutor == null) return;
    importBusy = true;
    Context context = requireContext().getApplicationContext();
    importExecutor.execute(() -> {
      try
      {
        int added = MarkdownFolderImport.commit(context,source,reviewed,expected);
        importHandler.post(() -> {
          importBusy = false;
          if (!isAdded() || page == null) return;
          Toast.makeText(requireContext(), getString(R.string.es_notes_import_success, added),
              Toast.LENGTH_LONG).show();
          if (editor == null) renderList();
        });
      }
      catch (Exception ex)
      {
        importHandler.post(() -> {
          importBusy = false;
          if (isAdded()) Toast.makeText(requireContext(), R.string.es_notes_import_failed, Toast.LENGTH_LONG).show();
        });
      }
    });
  }

  private void choosePortablePackage(boolean export)
  {
    if(importBusy || importExecutor==null || editor!=null) return;
    if(export)
    {
      long token=beginLinkReview();
      linkDialog=new PaletteAlertDialogBuilder(requireContext()).setTitle(R.string.es_notes_export_package)
          .setMessage(R.string.es_notes_export_package_notice)
          .setNegativeButton(android.R.string.cancel,null)
          .setPositiveButton(android.R.string.ok,(d,w)->{
            if(token!=linkGeneration || !isResumed() || importBusy || editor!=null || page==null) return;
            Intent intent=new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/zip")
                .addCategory(Intent.CATEGORY_OPENABLE)
                .putExtra(Intent.EXTRA_TITLE,"ExploreSense-Markdown.zip")
                .putExtra(Intent.EXTRA_LOCAL_ONLY,true)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            packageExportLauncher.launch(intent);
          }).show();
    }
    else
    {
      importDestinationFolder=folder;
      Intent intent=new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("application/zip")
          .addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_LOCAL_ONLY,true)
          .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
      packageImportLauncher.launch(intent);
    }
  }

  private void exportPortablePackage(Uri destination)
  {
    if(importBusy || importExecutor==null || editor!=null) return;
    importBusy=true;
    Context context=requireContext().getApplicationContext();
    importExecutor.execute(()->{
      boolean success=false;
      try { MarkdownPortableDocuments.exportAll(context,destination); success=true; }
      catch(Exception ignored) {}
      final boolean done=success;
      importHandler.post(()->{
        importBusy=false;
        if(page!=null && isAdded())
          linkMessage(done?R.string.es_notes_export_package_success:R.string.es_notes_export_package_failed);
      });
    });
  }

  private void previewPortablePackage(Uri source,String destination)
  {
    if(importBusy || importExecutor==null || page==null || editor!=null || !folder.equals(destination)) return;
    long review=linkGeneration;
    InstrumentPage expectedPage=page;
    importBusy=true;
    Context context=requireContext().getApplicationContext();
    importExecutor.execute(()->{
      try
      {
        var plan=MarkdownPortableDocuments.preview(context,source,destination);
        var expected=NotesStore.workspaceSnapshot(context);
        var summary=reviewMarkdownImport(expected,plan.notes());
        importHandler.post(()->{
          importBusy=false;
          if(page!=expectedPage || review!=linkGeneration || !isAdded() || !isResumed() || editor!=null || !folder.equals(destination)) return;
          String details=getString(R.string.es_notes_import_message,plan.notes().notes.size(),
              summary.newNotes,summary.unchangedNotes,summary.newFolders,(plan.notes().totalBytes+1023)/1024);
          details+="\n\n"+getString(R.string.es_notes_package_images,
              new java.util.HashSet<>(plan.images().values()).size());
          long token=beginLinkReview();
          linkDialog=new PaletteAlertDialogBuilder(requireContext()).setTitle(R.string.es_notes_import_package)
              .setMessage(details).setNegativeButton(android.R.string.cancel,null)
              .setPositiveButton(R.string.es_notes_import_confirm,(d,w)->{
                if(token==linkGeneration && isResumed() && page==expectedPage && editor==null && folder.equals(destination))
                  commitPortablePackage(source,expected,plan);
              }).show();
        });
      }
      catch(Exception ex)
      {
        importHandler.post(()->{
          importBusy=false;
          if(page!=null) linkMessage(R.string.es_notes_import_failed);
        });
      }
    });
  }

  private void commitPortablePackage(Uri source,NotesStore.WorkspaceSnapshot expected,
      MarkdownPortableZip.Plan plan)
  {
    if(importBusy || importExecutor==null || editor!=null) return;
    importBusy=true;
    Context context=requireContext().getApplicationContext();
    importExecutor.execute(()->{
      try
      {
        int added=MarkdownPortableDocuments.commit(context,source,plan,expected);
        importHandler.post(()->{
          importBusy=false;
          if(page==null || !isAdded()) return;
          Toast.makeText(requireContext(),getString(R.string.es_notes_import_success,added),Toast.LENGTH_LONG).show();
          if(editor==null) renderList();
        });
      }
      catch(Exception ex)
      {
        importHandler.post(()->{
          importBusy=false;
          if(page!=null) linkMessage(R.string.es_notes_import_failed);
        });
      }
    });
  }

  private void renderList()
  {
    invalidateSearch();
    closeMarkdownPreview();
    editingId = savedText = savedTitle = null;
    editor = titleEditor = null;
    existing = false;
    page.body.removeAllViews();
    notesHeader.removeAllViews();
    page.root.scrollTo(0,0);
    emergencyDraft=null;
    try
    {
      var folders = store.folders();
      if (!folder.isEmpty() && !folders.contains(folder)) folder = "";
      LinearLayout actions=page.buttonRow(notesHeader);
      if(!folder.isEmpty())
        compactButton(actions,R.string.es_notes_parent,"↑",()->{
          folder=NotesStore.parent(folder); renderList();
        });
      compactButton(actions,R.string.es_notes_new,null,()->showEditor(NotesStore.newId(),null,""));
      toolButton(actions,R.string.es_notes_search,"⌕",()->chooseSearch(""));
      toolButton(actions,R.string.es_notes_list_actions,"⋮",this::chooseListActions);
      page.text(page.body,18,false).setText(folder.isEmpty()?getString(R.string.es_notes_root):
          getString(R.string.es_notes_folder_path,folder));
      boolean any = false;
      for (String path : folders)
      {
        if (!NotesStore.parent(path).equals(folder)) continue;
        any = true;
        Button button = listButton(getString(R.string.es_notes_folder_item,NotesStore.name(path)));
        button.setOnClickListener(v -> { folder = path; renderList(); });
      }
      var notes = store.previews(folder);
      if (!any && notes.isEmpty()) page.text(page.body,16,true).setText(R.string.es_notes_empty);
      for (var entry : notes.entrySet())
      {
        String id = entry.getKey(), preview = entry.getValue();
        Button button = listButton(preview.isEmpty() ? getString(R.string.es_notes_untitled) : preview);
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

  private void invalidateSearch()
  {
    searchGeneration++;
    searchBusy=false;
    if(searchDialog!=null)
    {
      searchDialog.dismiss();
      searchDialog=null;
    }
  }

  private void chooseSearch(String query)
  {
    if(page==null || editor!=null || searchBusy || importExecutor==null || !isResumed()) return;
    if(searchDialog!=null) searchDialog.dismiss();
    EditText input=new EditText(requireContext());
    input.setSingleLine(true);
    input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(MarkdownNoteSearch.MAX_QUERY)});
    input.setHint(R.string.es_notes_search_hint);
    input.setText(query);
    input.setSelection(input.length());
    searchDialog=new PaletteAlertDialogBuilder(requireContext())
        .setTitle(R.string.es_notes_search).setView(input)
        .setNegativeButton(android.R.string.cancel,null)
        .setPositiveButton(R.string.es_notes_search,(d,w)->runNoteSearch(input.getText().toString(),false))
        .create();
    searchDialog.show();
  }

  private void runNoteSearch(String query,boolean browseTags)
  {
    if(page==null || editor!=null || searchBusy || importExecutor==null || !isResumed()) return;
    InstrumentPage expectedPage=page;
    long token=++searchGeneration;
    searchBusy=true;
    Context context=requireContext().getApplicationContext();
    importExecutor.execute(()->{
      try
      {
        var index=new MarkdownNoteSearch.Index(NotesStore.workspaceSnapshot(context).notes);
        var result=index.search(query);
        importHandler.post(()->{
          if(token!=searchGeneration) return;
          searchBusy=false;
          if(page!=expectedPage || editor!=null || !isAdded() || !isResumed()) return;
          if(browseTags) showSearchTags(result.tags());
          else showSearchResults(query,result);
        });
      }
      catch(Exception ex)
      {
        importHandler.post(()->{
          if(token!=searchGeneration) return;
          searchBusy=false;
          if(page==expectedPage && editor==null && isAdded() && isResumed())
            linkMessage(R.string.es_notes_search_failed);
        });
      }
    });
  }

  private void showSearchTags(List<String> tags)
  {
    if(tags.isEmpty())
    {
      linkMessage(R.string.es_notes_tags_empty);
      return;
    }
    CharSequence[] labels=new CharSequence[tags.size()];
    for(int i=0;i<tags.size();i++) labels[i]="#"+tags.get(i);
    searchDialog=new PaletteAlertDialogBuilder(requireContext())
        .setTitle(R.string.es_notes_tags).setItems(labels,(d,w)->{
          if(page!=null && editor==null && isResumed()) runNoteSearch("#"+tags.get(w),false);
        }).setNegativeButton(android.R.string.cancel,null).create();
    searchDialog.show();
  }

  private void showSearchResults(String query,MarkdownNoteSearch.Result result)
  {
    CharSequence[] labels=new CharSequence[result.hits().size()];
    Map<String,Integer> counts=new LinkedHashMap<>();
    for(var hit:result.hits()) counts.merge(noteLinkLabel(hit.note()),1,Integer::sum);
    for(int i=0;i<labels.length;i++)
    {
      var hit=result.hits().get(i);
      String label=noteLinkLabel(hit.note());
      if(counts.get(label)>1) label+=" ("+(i+1)+")";
      labels[i]=label+(hit.preview().isEmpty()?"":"\n"+hit.preview());
    }
    String title=getString(R.string.es_notes_search_results,result.hits().size(),result.total());
    var builder=new PaletteAlertDialogBuilder(requireContext()).setTitle(title)
        .setNegativeButton(android.R.string.cancel,null)
        .setNeutralButton(R.string.es_notes_search_refine,(d,w)->chooseSearch(query));
    if(labels.length==0) builder.setMessage(R.string.es_notes_search_empty);
    else builder.setItems(labels,(d,w)->openSearchHit(result.hits().get(w).note()));
    searchDialog=builder.create();
    searchDialog.show();
  }

  private void openSearchHit(WorkspaceNote note)
  {
    if(page==null || editor!=null || !isResumed()) return;
    try
    {
      String id=note.id.toString(), current=store.read(id);
      if(current==null || !current.equals(note.text) ||
          !store.titleOf(id).equals(note.title) || !store.folderOf(id).equals(note.folder))
      { linkMessage(R.string.es_notes_link_changed); return; }
      folder=note.folder;
      showEditor(id,current,current);
      setNoteMode(NoteMode.INLINE);
    }
    catch(IOException ex) { error(); }
  }

  private void chooseListActions()
  {
    if(editor!=null || page==null) return;
    InstrumentPage expectedPage=page;
    String reviewedFolder=folder;
    long token=beginLinkReview();
    int[] labels=folder.isEmpty()?new int[]{R.string.es_notes_new_folder,R.string.es_notes_tags,
        R.string.es_notes_import_markdown,R.string.es_notes_import_package,
        R.string.es_notes_export_package,R.string.es_notes_drafts}:
        new int[]{R.string.es_notes_new_folder,R.string.es_notes_tags,
        R.string.es_notes_import_markdown,R.string.es_notes_import_package,
        R.string.es_notes_export_package,R.string.es_notes_drafts,
        R.string.es_notes_rename_folder,R.string.es_notes_delete_folder};
    CharSequence[] choices=new CharSequence[labels.length];
    for(int i=0;i<labels.length;i++) choices[i]=getText(labels[i]);
    linkDialog=new PaletteAlertDialogBuilder(requireContext()).setTitle(R.string.es_notes_list_actions)
        .setItems(choices,(d,w)->{
          if(token!=linkGeneration || !isResumed() || page!=expectedPage ||
              editor!=null || !folder.equals(reviewedFolder)) return;
          switch(w)
          {
            case 0 -> editFolder(false);
            case 1 -> runNoteSearch("",true);
            case 2 -> chooseMarkdownImport();
            case 3 -> choosePortablePackage(false);
            case 4 -> choosePortablePackage(true);
            case 5 -> chooseEmergencyDraft();
            case 6 -> editFolder(true);
            case 7 -> confirmDeleteFolder();
          }
        }).setNegativeButton(android.R.string.cancel,null).show();
  }

  private Button listButton(String label)
  {
    Button button = new Button(requireContext(),null,android.R.attr.borderlessButtonStyle);
    button.setAllCaps(false);
    button.setTextSize(16);
    button.setMinHeight(page.dp(48));
    button.setMinimumHeight(page.dp(48));
    button.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
    button.setMaxLines(2);
    button.setEllipsize(android.text.TextUtils.TruncateAt.END);
    button.setText(label);
    page.body.addView(button,new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.WRAP_CONTENT));
    return button;
  }

  private void editFolder(boolean rename)
  {
    EditText input = new EditText(requireContext());
    input.setSingleLine(true);
    input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(120)});
    input.setHint(R.string.es_notes_folder_name);
    if (rename) input.setText(NotesStore.name(folder));
    String expected=folder;
    long token=beginLinkReview();
    var dialog = new PaletteAlertDialogBuilder(requireContext())
        .setTitle(rename ? R.string.es_notes_rename_folder : R.string.es_notes_new_folder)
        .setView(input).setNegativeButton(android.R.string.cancel,null)
        .setPositiveButton(android.R.string.ok,null).create();
    linkDialog=dialog;
    dialog.show();
    dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
      if(token!=linkGeneration || !isResumed() || editor!=null || !expected.equals(folder)) return;
      try
      {
        folder = rename ? store.renameFolder(folder,input.getText().toString()) :
            store.createFolder(folder,input.getText().toString());
        dialog.dismiss();
        renderList();
      }
      catch (IllegalArgumentException | IOException ex) { input.setError(getString(R.string.es_notes_folder_error)); }
    });
  }

  private void confirmDeleteFolder()
  {
    String expected = folder;
    long token=beginLinkReview();
    linkDialog=new PaletteAlertDialogBuilder(requireContext()).setTitle(R.string.es_notes_delete_folder)
        .setMessage(R.string.es_notes_delete_folder_confirm)
        .setNegativeButton(android.R.string.cancel,null)
        .setPositiveButton(R.string.es_notes_delete,(d,w) -> {
          try
          {
            if(token!=linkGeneration || !isResumed() || editor!=null || !expected.equals(folder)) return;
            if (!store.deleteEmptyFolder(expected))
            {
              Toast.makeText(requireContext(),R.string.es_notes_folder_not_empty,Toast.LENGTH_LONG).show();
              return;
            }
            folder = NotesStore.parent(expected);
            renderList();
          }
          catch (IOException ex) { error(); }
        }).show();
  }

  private void chooseMove()
  {
    if (!save() || !existing) return;
    try
    {
      var choices = store.folders();
      choices.add(0,"");
      CharSequence[] labels = new CharSequence[choices.size()];
      for (int i = 0; i < labels.length; i++)
        labels[i] = choices.get(i).isEmpty() ? getString(R.string.es_notes_root) : choices.get(i);
      String id = editingId;
      EditText expected=editor;
      String source=editor.getText().toString();
      String reviewedFolder=folder;
      long token=beginLinkReview();
      linkDialog=new PaletteAlertDialogBuilder(requireContext()).setTitle(R.string.es_notes_move)
          .setItems(labels,(d,which) -> {
            if(!currentLink(token,expected,source) || !id.equals(editingId) || !folder.equals(reviewedFolder)) return;
            try
            {
              if(!save() || !reviewedFolder.equals(store.folderOf(id))) return;
              store.move(id,choices.get(which));
              folder = choices.get(which);
              leaveEditor();
            }
            catch (IOException ex) { error(); }
          }).setNegativeButton(android.R.string.cancel,null).show();
    }
    catch (IOException ex) { error(); }
  }

  private void showEditor(String id, @Nullable String stored, String draft)
  {
    invalidateSearch();
    closeMarkdownPreview();
    emergencyDraft=null;
    editingId = id;
    existing = stored != null;
    savedText = stored;
    savedTitle = "";
    if (existing)
      try { savedTitle=store.titleOf(id); }
      catch (IOException ex) { error(); renderList(); return; }
    page.body.removeAllViews();
    notesHeader.removeAllViews();
    page.root.scrollTo(0,0);
    // Keep navigation and actions above the document, not below a long note.
    page.body.setFocusableInTouchMode(true);
    page.body.requestFocus();
    LinearLayout actions=page.buttonRow(notesHeader);
    compactButton(actions,R.string.es_notes_done,null,()->{ if(save()) leaveEditor(); });
    modeButton=compactButton(actions,R.string.es_notes_inline_mode,null,this::chooseNoteMode);
    compactButton(actions,R.string.es_notes_actions,"⋮",()->chooseEditorActions(id));

    titleEditor = new EditText(requireContext());
    titleEditor.setSingleLine(true);
    titleEditor.setTextSize(22);
    titleEditor.setBackground(null);
    titleEditor.setSaveEnabled(false);
    titleEditor.setFilters(new InputFilter[]{new InputFilter.LengthFilter(NotesStore.MAX_TITLE)});
    titleEditor.setHint(R.string.es_note_title_hint);
    titleEditor.setText(savedTitle);
    page.body.addView(titleEditor,new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.WRAP_CONTENT));

    formatting = new LinearLayout(requireContext());
    formatting.setOrientation(LinearLayout.VERTICAL);
    notesHeader.addView(formatting,new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.WRAP_CONTENT));
    android.widget.HorizontalScrollView strip=new android.widget.HorizontalScrollView(requireContext());
    strip.setHorizontalScrollBarEnabled(true);
    strip.setFillViewport(false);
    formatting.addView(strip,new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.WRAP_CONTENT));
    LinearLayout tools=new LinearLayout(requireContext());
    tools.setOrientation(LinearLayout.HORIZONTAL);
    strip.addView(tools,new android.widget.HorizontalScrollView.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT,ViewGroup.LayoutParams.WRAP_CONTENT));
    // The checkbox is a first-class command, not hidden under table insertion.
    Button taskButton=toolButton(tools,R.string.es_notes_format_task,"☐",()->format(MarkdownSourceEdit.Command.TASK));
    taskButton.setText("☐ "+getString(R.string.es_notes_format_task));
    taskButton.setTextSize(14);
    taskButton.setPadding(page.dp(8),0,page.dp(8),0);
    taskButton.setLayoutParams(new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT,ViewGroup.LayoutParams.WRAP_CONTENT));
    toolButton(tools,R.string.es_notes_insert_table,"▦",this::chooseTable);
    toolButton(tools,R.string.es_notes_insert_image,"▧",this::chooseImage);
    toolButton(tools,R.string.es_notes_insert_more,"+",this::chooseQuickInsert);
    undoButton=toolButton(tools,R.string.es_notes_undo,"↶",()->moveHistory(true));
    toolButton(tools,R.string.es_notes_format_bold,"B",()->format(MarkdownSourceEdit.Command.BOLD));
    toolButton(tools,R.string.es_notes_format_italic,"I",()->format(MarkdownSourceEdit.Command.ITALIC));
    toolButton(tools,R.string.es_notes_format_strike,"S̶",()->format(MarkdownSourceEdit.Command.STRIKE));
    toolButton(tools,R.string.es_notes_format_heading,"H",()->format(MarkdownSourceEdit.Command.HEADING));
    toolButton(tools,R.string.es_notes_format_list,"•",()->format(MarkdownSourceEdit.Command.BULLET));
    toolButton(tools,R.string.es_notes_format_quote,"❯",()->format(MarkdownSourceEdit.Command.QUOTE));
    toolButton(tools,R.string.es_notes_format_code,"<>",()->format(MarkdownSourceEdit.Command.CODE));
    redoButton=toolButton(tools,R.string.es_notes_redo,"↷",()->moveHistory(false));

    MarkdownInlineEditor.SourceView sourceEditor = new MarkdownInlineEditor.SourceView(requireContext());
    editor = sourceEditor;
    editor.setGravity(Gravity.TOP | Gravity.START);
    editor.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE |
        InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
    editor.setFilters(new InputFilter[]{new InputFilter.LengthFilter(NotesStore.MAX_CHARS)});
    editor.setSaveEnabled(false);
    editor.setMinLines(12);
    editor.setTextSize(16);
    editor.setBackground(null);
    editor.setPadding(page.dp(4),page.dp(12),page.dp(4),page.dp(16));
    editor.setHint(R.string.es_notes_hint);
    editor.setText(draft);
    editor.setSelection(0);
    inlineEditor = new MarkdownInlineEditor(sourceEditor,this::toggleTask,this::chooseLiveLink);
    page.body.addView(editor,new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.WRAP_CONTENT));
    renderedNote = page.text(page.body, 16, false);
    // Preview switches to precise checkbox movement only when needed.
    renderedNote.setTextIsSelectable(true);
    markdownPreview = new MarkdownPreview(requireContext(), renderedNote, this::toggleTask, this::openNoteLink);
    watchHistory(editor, MarkdownEditHistory.Field.BODY);
    watchHistory(titleEditor, MarkdownEditHistory.Field.TITLE);
    updateHistoryButtons();
    setNoteMode(NoteMode.INLINE);
  }

  private Button compactButton(LinearLayout row,int label,@Nullable String symbol,Runnable action)
  {
    Button button=new Button(requireContext(),null,android.R.attr.borderlessButtonStyle);
    button.setAllCaps(false);
    button.setText(symbol==null?getString(label):symbol);
    button.setContentDescription(getString(label));
    androidx.appcompat.widget.TooltipCompat.setTooltipText(button,getString(label));
    button.setMinHeight(page.dp(48));
    button.setMinimumHeight(page.dp(48));
    button.setMinWidth(page.dp(48));
    button.setMinimumWidth(page.dp(48));
    if(symbol!=null) button.setPadding(0,0,0,0);
    row.addView(button,new LinearLayout.LayoutParams(symbol==null?0:page.dp(48),
        ViewGroup.LayoutParams.WRAP_CONTENT,symbol==null?1:0));
    button.setOnClickListener(v->action.run());
    return button;
  }

  private Button toolButton(LinearLayout row,int label,String symbol,Runnable action)
  {
    Button button=compactButton(row,label,symbol,action);
    button.setTextSize(19);
    button.setPadding(0,0,0,0);
    return button;
  }

  private void chooseNoteMode()
  {
    if(editor==null) return;
    EditText expected=editor;
    String source=editor.getText().toString();
    long token=beginLinkReview();
    NoteMode[] modes={NoteMode.INLINE,NoteMode.SOURCE,NoteMode.READ,NoteMode.PREVIEW};
    int[] labels={R.string.es_notes_inline_mode,R.string.es_notes_source_mode,
        R.string.es_notes_read_mode,R.string.es_notes_preview_mode};
    CharSequence[] choices=new CharSequence[labels.length];
    int selected=0;
    for(int i=0;i<labels.length;i++)
    {
      choices[i]=getText(labels[i]);
      if(modes[i]==mode) selected=i;
    }
    linkDialog=new PaletteAlertDialogBuilder(requireContext()).setTitle(R.string.es_notes_editor_mode)
        .setSingleChoiceItems(choices,selected,(d,w)->{
          if(!currentLink(token,expected,source)) return;
          d.dismiss();
          setNoteMode(modes[w]);
        }).setNegativeButton(android.R.string.cancel,null).show();
  }

  private void chooseEditorActions(String id)
  {
    if(editor==null || !id.equals(editingId)) return;
    EditText expected=editor;
    String source=editor.getText().toString();
    long token=beginLinkReview();
    int[] labels={R.string.es_notes_copy,R.string.es_notes_backlinks,R.string.es_notes_assignments_action,
        R.string.es_notes_move,R.string.es_notes_delete,R.string.es_notes_undo,R.string.es_notes_redo};
    CharSequence[] choices=new CharSequence[labels.length];
    for(int i=0;i<labels.length;i++) choices[i]=getText(labels[i]);
    linkDialog=new PaletteAlertDialogBuilder(requireContext()).setTitle(R.string.es_notes_actions)
        .setItems(choices,(d,w)->{
          if(!currentLink(token,expected,source) || !id.equals(editingId)) return;
          switch(w)
          {
            case 0 -> {
              ClipboardManager clipboard=(ClipboardManager)requireContext().getSystemService(Context.CLIPBOARD_SERVICE);
              if(clipboard!=null)
              {
                clipboard.setPrimaryClip(ClipData.newPlainText(getString(R.string.es_notes_title),source));
                linkMessage(R.string.es_notes_copied);
              }
            }
            case 1 -> showBacklinks();
            case 2 -> showAssignments(id);
            case 3 -> chooseMove();
            case 4 -> confirmDelete(id);
            case 5 -> moveHistory(true);
            case 6 -> moveHistory(false);
          }
        }).setNegativeButton(android.R.string.cancel,null).show();
  }

  private void showAssignments(String id)
  {
    if(editor==null || !id.equals(editingId)) return;
    String message;
    try
    {
      var links=NoteLinks.assignedObjects(requireContext(),id);
      message=links.isEmpty()?getString(R.string.es_note_unassigned):
          getString(R.string.es_note_assignments,android.text.TextUtils.join("\n",links));
    }
    catch(Exception ex) { message=getString(R.string.es_note_assignments_unavailable); }
    beginLinkReview();
    linkDialog=new PaletteAlertDialogBuilder(requireContext()).setTitle(R.string.es_notes_assignments_action)
        .setMessage(message).setPositiveButton(android.R.string.ok,null).show();
  }

  private void format(MarkdownSourceEdit.Command command)
  {
    if(editor==null || mode==NoteMode.READ) return;
    Editable value=editor.getText();
    var edit=MarkdownSourceEdit.prepare(value.toString(),editor.getSelectionStart(),editor.getSelectionEnd(),command);
    if(edit==null)
    {
      linkMessage(R.string.es_notes_format_unavailable);
      return;
    }
    applyBodyEdit(edit.start,edit.end,edit.replacement,edit.selectionStart,edit.selectionEnd,false);
  }

  private MarkdownEditHistory.State editState(MarkdownEditHistory.Field field, int start, int end)
  {
    return new MarkdownEditHistory.State(titleEditor.getText().toString(),
        editor.getText().toString(),field,start,end);
  }

  private MarkdownEditHistory.State editState(MarkdownEditHistory.Field field)
  {
    EditText target = field == MarkdownEditHistory.Field.TITLE ? titleEditor : editor;
    return editState(field,target.getSelectionStart(),target.getSelectionEnd());
  }

  private MarkdownEditHistory.State currentEditState()
  {
    return editState(titleEditor.hasFocus() ? MarkdownEditHistory.Field.TITLE :
        MarkdownEditHistory.Field.BODY);
  }

  private void updateHistoryButtons()
  {
    if (undoButton == null || redoButton == null || editor == null || titleEditor == null) return;
    updateHistoryButtons(currentEditState());
  }

  private void updateHistoryButtons(MarkdownEditHistory.State state)
  {
    if(undoButton==null || redoButton==null) return;
    undoButton.setEnabled(history.canUndo(state));
    redoButton.setEnabled(history.canRedo(state));
  }

  private void refreshEditedSource() { refreshEditedSource(null); }

  private void refreshEditedSource(MarkdownEditHistory.State snapshot)
  {
    if(snapshot==null) updateHistoryButtons();
    else updateHistoryButtons(snapshot);
    if (markdownPreview != null && (mode == NoteMode.READ || mode == NoteMode.PREVIEW))
      markdownPreview.request(snapshot==null?editor.getText().toString():snapshot.body);
    if (inlineEditor != null && mode == NoteMode.INLINE) inlineEditor.request();
  }

  private void watchHistory(EditText target, MarkdownEditHistory.Field field)
  {
    target.addTextChangedListener(new TextWatcher()
    {
      private MarkdownEditHistory.State before;
      private int changedEnd;
      private MarkdownEditHistory.Kind kind;
      @Override public void beforeTextChanged(CharSequence s, int start, int count, int after)
      {
        if(target!=(field==MarkdownEditHistory.Field.BODY?editor:titleEditor)) { before=null; return; }
        before = replayingEdit ? null : editState(field);
        changedEnd = start+after;
        kind = count == 0 && after == 1 ? MarkdownEditHistory.Kind.INSERT :
            count == 1 && after == 0 ? MarkdownEditHistory.Kind.DELETE :
            MarkdownEditHistory.Kind.SEPARATE;
      }
      @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
      @Override public void afterTextChanged(Editable value)
      {
        if(target!=(field==MarkdownEditHistory.Field.BODY?editor:titleEditor)) return;
        editorRevision++;
        invalidateLinks();
        if (replayingEdit) return;
        var after=editState(field,changedEnd,changedEnd);
        if (before != null)
        {
          history.record(before,after,kind,SystemClock.uptimeMillis());
          before = null;
        }
        if (field == MarkdownEditHistory.Field.BODY) refreshEditedSource(after);
        else updateHistoryButtons(after);
      }
    });
  }

  private void restoreEditState(MarkdownEditHistory.State state)
  {
    if (!titleEditor.getText().toString().equals(state.title)) titleEditor.setText(state.title);
    if (!editor.getText().toString().equals(state.body)) editor.setText(state.body);
    EditText target = state.field == MarkdownEditHistory.Field.TITLE ? titleEditor : editor;
    if (mode != NoteMode.READ) target.requestFocus();
    target.setSelection(state.start,state.end);
  }

  /** Toolbar commands and task taps are one history step, not IME edits.
   * If saving a task fails, neither the draft nor the history is changed. */
  private void applyBodyEdit(int start, int end, String replacement,
      int selectionStart, int selectionEnd, boolean persist)
  {
    var before = editState(MarkdownEditHistory.Field.BODY);
    replayingEdit = true;
    try
    {
      editor.getText().replace(start,end,replacement);
      if (selectionStart >= 0 && selectionEnd >= 0 &&
          selectionStart <= editor.length() && selectionEnd <= editor.length())
        editor.setSelection(selectionStart,selectionEnd);
      if (!persist && mode != NoteMode.READ) editor.requestFocus();
      if (persist && !save()) restoreEditState(before);
      else history.record(before,editState(MarkdownEditHistory.Field.BODY),
          MarkdownEditHistory.Kind.SEPARATE,SystemClock.uptimeMillis());
    }
    finally
    {
      replayingEdit = false;
      refreshEditedSource();
    }
  }

  private void moveHistory(boolean backwards)
  {
    if (editor == null || titleEditor == null || replayingEdit) return;
    var before = currentEditState();
    var move = history.preview(before,backwards);
    if (move == null) return;
    // Reading-mode changes are saved immediately. Also persist undo of a
    // previously saved checkbox change in Preview; unsaved drafts stay drafts.
    boolean persist = mode == NoteMode.READ ||
        before.body.equals(savedText) && before.title.trim().equals(savedTitle);
    replayingEdit = true;
    try
    {
      restoreEditState(move.target);
      if (!move.target.sameContent(currentEditState()) || persist && !save())
        restoreEditState(before);
      else if (!history.accept(move,currentEditState()))
        throw new IllegalStateException("Note history changed during replay");
    }
    finally
    {
      replayingEdit = false;
      refreshEditedSource();
    }
  }

  private void toggleTask(String reviewedSource, int offset)
  {
    if (!isAdded() || !isResumed() || editor == null || markdownPreview == null ||
        (mode != NoteMode.READ && mode != NoteMode.PREVIEW && mode != NoteMode.INLINE) || editingId == null) return;
    String current = editor.getText().toString();
    String changed = MarkdownTasks.toggle(current,reviewedSource,offset);
    if (changed == null)
    {
      markdownPreview.request(current);
      return;
    }
    // Same one-character edit in both reading and preview modes. Save
    // through the existing exact-version note update, not a second store.
    applyBodyEdit(offset,offset+1,changed.substring(offset,offset+1),
        editor.getSelectionStart(),editor.getSelectionEnd(),true);
  }

  private void applyQuickInsert(MarkdownQuickInsert.Kind kind, int columns, int rows)
  {
    if (editor == null || mode == NoteMode.READ) return;
    var edit = MarkdownQuickInsert.prepare(editor.getText().toString(),
        editor.getSelectionStart(), editor.getSelectionEnd(), kind, columns, rows, null);
    applyQuickEdit(edit);
  }

  private void applyQuickEdit(MarkdownQuickInsert.Edit edit)
  {
    if (edit == null)
    {
      Toast.makeText(requireContext(), R.string.es_notes_format_unavailable, Toast.LENGTH_SHORT).show();
      return;
    }
    applyBodyEdit(edit.start,edit.end,edit.replacement,edit.selectionStart,edit.selectionEnd,false);
  }

  private void chooseTable()
  {
    if (editor == null || mode == NoteMode.READ) return;
    EditText expected = editor;
    String source=editor.getText().toString();
    long token=beginLinkReview();
    LinearLayout panel = new LinearLayout(requireContext());
    panel.setOrientation(LinearLayout.VERTICAL);
    int pad = page.dp(16);
    panel.setPadding(pad, pad, pad, pad);
    TextView columnsLabel = new TextView(requireContext());
    columnsLabel.setText(R.string.es_notes_table_columns);
    panel.addView(columnsLabel);
    NumberPicker columns = new NumberPicker(requireContext());
    columns.setMinValue(1); columns.setMaxValue(12); columns.setValue(3);
    panel.addView(columns);
    TextView rowsLabel = new TextView(requireContext());
    rowsLabel.setText(R.string.es_notes_table_rows);
    panel.addView(rowsLabel);
    NumberPicker rows = new NumberPicker(requireContext());
    rows.setMinValue(1); rows.setMaxValue(30); rows.setValue(3);
    panel.addView(rows);
    CheckBox taskColumn = new CheckBox(requireContext());
    taskColumn.setText(R.string.es_notes_table_task_column);
    panel.addView(taskColumn);
    linkDialog=new PaletteAlertDialogBuilder(requireContext()).setTitle(R.string.es_notes_insert_table)
        .setView(panel).setNegativeButton(android.R.string.cancel,null)
        .setPositiveButton(android.R.string.ok,(d,w) -> {
          if (!validMapInsertion(token,expected,source)) return;
          columns.clearFocus(); rows.clearFocus();
          applyQuickInsert(taskColumn.isChecked() ? MarkdownQuickInsert.Kind.TASK_TABLE :
              MarkdownQuickInsert.Kind.TABLE, columns.getValue(), rows.getValue());
        }).show();
  }

  private void chooseQuickInsert()
  {
    if (editor == null || mode == NoteMode.READ) return;
    EditText expected = editor;
    String source=editor.getText().toString();
    long token=beginLinkReview();
    int[] labels = {R.string.es_notes_insert_codeblock, R.string.es_notes_insert_link,
        R.string.es_notes_insert_wikilink, R.string.es_notes_insert_numbered,
        R.string.es_notes_insert_rule, R.string.es_notes_insert_callout,
        R.string.es_notes_insert_checkbox, R.string.es_notes_insert_note_link,
        R.string.es_notes_insert_map_link,R.string.es_notes_format_task};
    MarkdownQuickInsert.Kind[] kinds = {MarkdownQuickInsert.Kind.CODE_BLOCK,
        MarkdownQuickInsert.Kind.LINK, MarkdownQuickInsert.Kind.WIKI_LINK,
        MarkdownQuickInsert.Kind.NUMBERED_LIST, MarkdownQuickInsert.Kind.RULE,
        MarkdownQuickInsert.Kind.CALLOUT, MarkdownQuickInsert.Kind.CHECKBOX};
    CharSequence[] choices = new CharSequence[labels.length];
    for (int i = 0; i < labels.length; i++) choices[i] = getString(labels[i]);
    linkDialog=new PaletteAlertDialogBuilder(requireContext()).setTitle(R.string.es_notes_insert_more)
        .setItems(choices,(d,w) -> {
          if (!validMapInsertion(token,expected,source)) return;
          if (w==kinds.length) chooseNoteLink();
          else if(w==kinds.length+1) chooseMapLink();
          else if(w==kinds.length+2) format(MarkdownSourceEdit.Command.TASK);
          else if(kinds[w]==MarkdownQuickInsert.Kind.CALLOUT) chooseCallout();
          else applyQuickInsert(kinds[w],0,0);
        }).setNegativeButton(android.R.string.cancel,null).show();
  }

  private void chooseCallout()
  {
    if(editor==null || mode==NoteMode.READ) return;
    EditText expected=editor;
    String source=editor.getText().toString();
    int a=editor.getSelectionStart(),b=editor.getSelectionEnd();
    long token=beginLinkReview();
    var kinds=MarkdownCallouts.Kind.values();
    CharSequence[] labels=new CharSequence[kinds.length];
    for(int i=0;i<kinds.length;i++) labels[i]=MarkdownPreview.calloutLabel(requireContext(),kinds[i]);
    linkDialog=new PaletteAlertDialogBuilder(requireContext()).setTitle(R.string.es_notes_insert_callout)
        .setItems(labels,(d,w)->{
          if(validMapInsertion(token,expected,source))
          {
            CharSequence[] modes={getText(R.string.es_notes_callout_fixed),
                getText(R.string.es_notes_callout_initial_expanded),getText(R.string.es_notes_callout_initial_collapsed)};
            linkDialog=new PaletteAlertDialogBuilder(requireContext()).setTitle(R.string.es_notes_insert_callout)
                .setItems(modes,(choice,which)->{
                  if(validMapInsertion(token,expected,source))
                    applyQuickEdit(MarkdownQuickInsert.prepareCallout(source,a,b,kinds[w],
                        MarkdownCallouts.Fold.values()[which]));
                }).setNegativeButton(android.R.string.cancel,null).show();
          }
        }).setNegativeButton(android.R.string.cancel,null).show();
  }

  private String noteLinkLabel(WorkspaceNote note)
  {
    String title=note.title.isEmpty()?getString(R.string.es_notes_untitled):note.title;
    return note.folder.isEmpty()?title:note.folder+" / "+title;
  }

  private void linkMessage(int label)
  {
    if (isAdded()) Toast.makeText(requireContext(),label,Toast.LENGTH_LONG).show();
  }

  private void invalidateLinks()
  {
    linkGeneration++;
    linkBusy=false;
    if(linkDialog!=null)
    {
      linkDialog.dismiss();
      linkDialog=null;
    }
  }

  private long beginLinkReview()
  {
    invalidateLinks();
    return linkGeneration;
  }

  private boolean currentLink(long token,EditText expected,String source)
  {
    return token==linkGeneration && isAdded() && isResumed() && page!=null &&
        editor==expected && editor!=null && source.contentEquals(editor.getText());
  }

  private void chooseNoteLink()
  {
    if (editor==null || mode==NoteMode.READ || linkBusy || importExecutor==null) return;
    EditText expected=editor;
    String source=editor.getText().toString();
    int start=editor.getSelectionStart(),end=editor.getSelectionEnd();
    if (start<0 || end<0) return;
    Context context=requireContext().getApplicationContext();
    long token=beginLinkReview();
    linkBusy=true;
    importExecutor.execute(() -> {
      try
      {
        var snapshot=NotesStore.workspaceSnapshot(context);
        var notes=new ArrayList<>(snapshot.notes);
        notes.sort(Comparator.comparing((WorkspaceNote n)->n.folder)
            .thenComparing(n->n.title).thenComparing(n->n.id.toString()));
        importHandler.post(() -> {
          if(token!=linkGeneration) return;
          linkBusy=false;
          if (!currentLink(token,expected,source) || mode==NoteMode.READ) return;
          if (notes.isEmpty()) { linkMessage(R.string.es_notes_links_empty); return; }
          chooseLinkedNote(notes,R.string.es_notes_insert_note_link,note -> {
            if (!currentLink(token,expected,source) || mode==NoteMode.READ) return;
            try
            {
              var current=NotesStore.workspaceSnapshot(requireContext());
              WorkspaceNote found=null;
              for (WorkspaceNote item:current.notes)
                if (item.id.equals(note.id)) { found=item; break; }
              if (found==null || !found.title.equals(note.title) || !found.folder.equals(note.folder))
              { linkMessage(R.string.es_notes_link_changed); return; }
              String label=found.title.isEmpty()?getString(R.string.es_notes_untitled):found.title;
              String link=MarkdownNoteLinks.stableLink(found.id,label);
              int at=Math.max(start,end);
              if (at>source.length() || source.length()+link.length()>NotesStore.MAX_CHARS ||
                  (at>0 && at<source.length() &&
                   (Character.isHighSurrogate(source.charAt(at-1)) && Character.isLowSurrogate(source.charAt(at)) ||
                    source.charAt(at-1)=='\r' && source.charAt(at)=='\n')))
              { linkMessage(R.string.es_notes_format_unavailable); return; }
              applyBodyEdit(at,at,link,at+link.length(),at+link.length(),false);
            }
            catch (IOException | IllegalArgumentException ex) { error(); }
          });
        });
      }
      catch (Exception ex) { importHandler.post(() -> {
        if(token!=linkGeneration) return;
        linkBusy=false;
        if(currentLink(token,expected,source)) error();
      }); }
    });
  }

  private void chooseLinkedNote(List<WorkspaceNote> notes,int title,
      java.util.function.Consumer<WorkspaceNote> selected)
  {
    CharSequence[] labels=new CharSequence[notes.size()];
    Map<String,Integer> counts=new LinkedHashMap<>();
    for (WorkspaceNote note:notes) counts.merge(noteLinkLabel(note),1,Integer::sum);
    for (int i=0;i<notes.size();i++)
    {
      WorkspaceNote note=notes.get(i);
      String label=noteLinkLabel(note);
      if (counts.get(label)>1)
      {
        String body=note.text.replace('\r',' ').replace('\n',' ').trim();
        if (body.length()>80) body=body.substring(0,80)+"…";
        label=label+" ("+(i+1)+")"+(body.isEmpty()?"":"\n"+body);
      }
      labels[i]=label;
    }
    linkDialog=new PaletteAlertDialogBuilder(requireContext()).setTitle(title).setItems(labels,(d,w)->{
      if (isAdded() && isResumed()) selected.accept(notes.get(w));
    }).setNegativeButton(android.R.string.cancel,null).show();
  }

  private void chooseMapLink()
  {
    if(editor==null || mode==NoteMode.READ || linkBusy || importExecutor==null) return;
    EditText expected=editor;
    String source=editor.getText().toString();
    int a=editor.getSelectionStart(),b=editor.getSelectionEnd();
    if(a<0 || b<0) return;
    CharSequence[] choices={getText(R.string.es_notes_map_bookmark),
        getText(R.string.es_notes_map_track),getText(R.string.es_notes_map_route)};
    long token=beginLinkReview();
    linkDialog=new PaletteAlertDialogBuilder(requireContext()).setTitle(R.string.es_notes_insert_map_link)
        .setItems(choices,(d,w)->{
          if(!validMapInsertion(token,expected,source)) return;
          if(w==2) chooseRouteMapLink(token,expected,source,Math.max(a,b));
          else chooseNativeMapLink(token,expected,source,Math.max(a,b),
              w==0?MarkdownMapLinks.Kind.BOOKMARK:MarkdownMapLinks.Kind.TRACK);
        }).setNegativeButton(android.R.string.cancel,null).show();
  }

  private boolean validMapInsertion(long token,EditText expected,String source)
  {
    return currentLink(token,expected,source) && mode!=NoteMode.READ;
  }

  private boolean canInsertMapLink(String source,int at,String link)
  {
    return at>=0 && at<=source.length() && source.length()+link.length()<=NotesStore.MAX_CHARS &&
        !(at>0 && at<source.length() &&
          (Character.isHighSurrogate(source.charAt(at-1)) && Character.isLowSurrogate(source.charAt(at)) ||
           source.charAt(at-1)=='\r' && source.charAt(at)=='\n'));
  }

  private void chooseNativeMapLink(long token,EditText expected,String source,int at,MarkdownMapLinks.Kind kind)
  {
    try
    {
      var items=new ArrayList<>(MapNoteTargets.list().stream().filter(n->n.kind()==kind).toList());
      items.sort(Comparator.comparing(MapNoteTargets.Item::category)
          .thenComparing(MapNoteTargets.Item::name).thenComparingLong(MapNoteTargets.Item::nativeId));
      if(items.isEmpty()) { linkMessage(R.string.es_notes_map_empty); return; }
      CharSequence[] labels=new CharSequence[items.size()];
      Map<String,Integer> counts=new LinkedHashMap<>();
      for(var item:items) counts.merge(item.category()+" / "+item.name(),1,Integer::sum);
      for(int i=0;i<items.size();i++)
      {
        var item=items.get(i);
        String label=item.category()+" / "+item.name();
        labels[i]=(counts.get(label)>1?label+" ("+(i+1)+")":label)+
            (item.detail().isEmpty()?"":"\n"+item.detail());
      }
      linkDialog=new PaletteAlertDialogBuilder(requireContext()).setTitle(R.string.es_notes_insert_map_link)
          .setItems(labels,(d,w)->{
            if(!validMapInsertion(token,expected,source)) return;
            var selected=items.get(w);
            String label=selected.name().isEmpty()?getString(R.string.es_notes_untitled):selected.name();
            try
            {
              // Check source size and caret before assigning any object UUID.
              String sample=MarkdownMapLinks.link(new MarkdownMapLinks.Ref(kind,new UUID(0,0)),label);
              if(!canInsertMapLink(source,at,sample))
              { linkMessage(R.string.es_notes_format_unavailable); return; }
              linkDialog=new PaletteAlertDialogBuilder(requireContext())
                  .setTitle(R.string.es_notes_insert_map_link)
                  .setMessage(R.string.es_notes_map_identity_notice)
                  .setNegativeButton(android.R.string.cancel,null)
                  .setPositiveButton(android.R.string.ok,(confirm,which)->{
                    if(!validMapInsertion(token,expected,source)) return;
                    try
                    {
                      var ref=MapNoteTargets.identify(selected);
                      String link=MarkdownMapLinks.link(ref,label);
                      applyBodyEdit(at,at,link,at+link.length(),at+link.length(),false);
                    }
                    catch(IOException | RuntimeException ex) { linkMessage(R.string.es_notes_map_unavailable); }
                  }).show();
            }
            catch(IllegalArgumentException ex) { linkMessage(R.string.es_notes_format_unavailable); }
          }).setNegativeButton(android.R.string.cancel,null).show();
    }
    catch(IOException | RuntimeException ex) { linkMessage(R.string.es_notes_map_unavailable); }
  }

  private void chooseRouteMapLink(long token,EditText expected,String source,int at)
  {
    Context context=requireContext().getApplicationContext();
    linkBusy=true;
    importExecutor.execute(()->{
      try
      {
        var routes=app.organicmaps.routing.MixedRouteLibrary.list(context);
        importHandler.post(()->{
          if(token!=linkGeneration) return;
          linkBusy=false;
          if(!validMapInsertion(token,expected,source)) return;
          if(routes.isEmpty()) { linkMessage(R.string.es_notes_map_empty); return; }
          CharSequence[] labels=new CharSequence[routes.size()];
          for(int i=0;i<routes.size();i++)
            labels[i]=getString(R.string.es_mixed_saved_item,routes.get(i).name,routes.get(i).legCount());
          linkDialog=new PaletteAlertDialogBuilder(requireContext()).setTitle(R.string.es_notes_insert_map_link)
              .setItems(labels,(d,w)->{
                if(!validMapInsertion(token,expected,source) || linkBusy || importExecutor==null) return;
                var selected=routes.get(w);
                linkBusy=true;
                importExecutor.execute(()->{
                  boolean found=false;
                  try
                  {
                    for(var current:app.organicmaps.routing.MixedRouteLibrary.list(context))
                      if(current.id.equals(selected.id) && current.name.equals(selected.name) &&
                          current.linkFingerprint().equals(selected.linkFingerprint()))
                      { found=true; break; }
                  }
                  catch(Exception ignored) {}
                  boolean valid=found;
                  importHandler.post(()->{
                    if(token!=linkGeneration) return;
                    linkBusy=false;
                    if(!validMapInsertion(token,expected,source)) return;
                    if(!valid) { linkMessage(R.string.es_notes_map_unavailable); return; }
                    String link=MarkdownMapLinks.link(new MarkdownMapLinks.Ref(
                        MarkdownMapLinks.Kind.ROUTE,UUID.fromString(selected.id),selected.linkFingerprint()),selected.name);
                    if(!canInsertMapLink(source,at,link))
                    { linkMessage(R.string.es_notes_format_unavailable); return; }
                    applyBodyEdit(at,at,link,at+link.length(),at+link.length(),false);
                  });
                });
              }).setNegativeButton(android.R.string.cancel,null).show();
        });
      }
      catch(Exception ex)
      { importHandler.post(()->{ if(token!=linkGeneration) return; linkBusy=false; if(validMapInsertion(token,expected,source))
          linkMessage(R.string.es_notes_map_unavailable); }); }
    });
  }

  private void chooseLiveLink(String reviewed,MarkdownNoteLinks.Inline link)
  {
    if(!isResumed() || editor==null || mode!=NoteMode.INLINE ||
        !reviewed.contentEquals(editor.getText())) return;
    EditText expected=editor;
    long token=beginLinkReview();
    linkDialog=new PaletteAlertDialogBuilder(requireContext()).setTitle(link.label())
        .setItems(new CharSequence[]{getText(R.string.es_ui_notes_open_link),
            getText(R.string.es_ui_notes_edit_link)},(d,w)->{
          if(!currentLink(token,expected,reviewed) || mode!=NoteMode.INLINE) return;
          if(w==0) openNoteLink(reviewed,link.ref());
          else
          {
            editor.requestFocus();
            editor.setSelection(link.start(),link.end());
            InputMethodManager keyboard=(InputMethodManager)requireContext()
                .getSystemService(Context.INPUT_METHOD_SERVICE);
            if(keyboard!=null) keyboard.showSoftInput(editor,InputMethodManager.SHOW_IMPLICIT);
          }
        }).setNegativeButton(android.R.string.cancel,null).show();
  }

  private void openNoteLink(String reviewed, MarkdownNoteLinks.Ref ref)
  {
    if (!isAdded() || !isResumed() || editor==null || editingId==null ||
        (mode!=NoteMode.READ && mode!=NoteMode.PREVIEW && mode!=NoteMode.INLINE) ||
        !reviewed.contentEquals(editor.getText())) return;
    var map=ref.wiki?null:MarkdownMapLinks.parse(ref.target);
    if(map!=null)
    {
      if(!save()) return;
      Intent intent=new Intent(requireContext(),app.organicmaps.MwmActivity.class)
          .putExtra(app.organicmaps.MwmActivity.EXTRA_NOTE_MAP_LINK,MarkdownMapLinks.destination(map))
          .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
      startActivity(intent);
      return;
    }
    try
    {
      var index=new MarkdownNoteLinks.Index(NotesStore.workspaceSnapshot(requireContext()).notes);
      var resolution=index.resolve(folder,ref);
      if (resolution.status!=MarkdownNoteLinks.Status.FOUND)
      {
        linkMessage(resolution.status==MarkdownNoteLinks.Status.AMBIGUOUS?
            R.string.es_notes_link_ambiguous:R.string.es_notes_link_missing);
        return;
      }
      if (resolution.note.id.toString().equals(editingId)) return;
      if (!save()) return;
      var fresh=new MarkdownNoteLinks.Index(NotesStore.workspaceSnapshot(requireContext()).notes)
          .resolve(folder,ref);
      if (fresh.status!=MarkdownNoteLinks.Status.FOUND || !fresh.note.id.equals(resolution.note.id))
      { linkMessage(R.string.es_notes_link_changed); return; }
      navigateToNote(fresh.note);
    }
    catch (IOException | IllegalArgumentException ex) { error(); }
  }

  private void navigateToNote(WorkspaceNote note) throws IOException
  {
    if (editingId==null || note.id.toString().equals(editingId)) return;
    if (noteTrail.size()>=32) { linkMessage(R.string.es_notes_link_depth); return; }
    String id=note.id.toString(), current=store.read(id);
    if (current==null || !current.equals(note.text) || !store.titleOf(id).equals(note.title) ||
        !store.folderOf(id).equals(note.folder))
    { linkMessage(R.string.es_notes_link_changed); return; }
    noteTrail.addLast(editingId);
    folder=note.folder;
    showEditor(id,current,current);
    setNoteMode(NoteMode.INLINE);
  }

  private void showBacklinks()
  {
    if (editor==null || editingId==null || linkBusy || importExecutor==null || !save() || !existing) return;
    EditText expected=editor;
    String reviewed=editingId, source=editor.getText().toString();
    Context context=requireContext().getApplicationContext();
    long token=beginLinkReview();
    linkBusy=true;
    importExecutor.execute(() -> {
      try
      {
        var snapshot=NotesStore.workspaceSnapshot(context);
        var parser=org.commonmark.parser.Parser.builder().extensions(List.of(
            org.commonmark.ext.gfm.tables.TablesExtension.create(),
            org.commonmark.ext.gfm.strikethrough.StrikethroughExtension.create())).build();
        var index=new MarkdownNoteLinks.Index(snapshot.notes);
        var notes=new ArrayList<>(index.backlinks(UUID.fromString(reviewed),parser::parse));
        notes.sort(Comparator.comparing((WorkspaceNote n)->n.folder)
            .thenComparing(n->n.title).thenComparing(n->n.id.toString()));
        importHandler.post(() -> {
          if(token!=linkGeneration) return;
          linkBusy=false;
          if (!currentLink(token,expected,source) || !reviewed.equals(editingId)) return;
          if (notes.isEmpty()) { linkMessage(R.string.es_notes_backlinks_empty); return; }
          chooseLinkedNote(notes,R.string.es_notes_backlinks,note -> {
            if (!currentLink(token,expected,source) || !reviewed.equals(editingId) || !save()) return;
            try { navigateToNote(note); }
            catch (IOException ex) { error(); }
          });
        });
      }
      catch (Exception | StackOverflowError ex)
      { importHandler.post(() -> { if(token!=linkGeneration) return; linkBusy=false;
          if(currentLink(token,expected,source)) linkMessage(R.string.es_notes_backlinks_failed); }); }
    });
  }

  private void chooseImage()
  {
    if (editor == null || mode == NoteMode.READ || imageBusy || imageEditor != null) return;
    EditText expected = editor;
    long revision=editorRevision;
    long token=beginLinkReview();
    linkDialog=new PaletteAlertDialogBuilder(requireContext()).setTitle(R.string.es_notes_insert_image)
        .setMessage(R.string.es_notes_image_local_notice)
        .setNegativeButton(android.R.string.cancel,null)
        .setPositiveButton(android.R.string.ok,(d,w) -> {
          if (token!=linkGeneration || !isResumed() || editor!=expected || editorRevision!=revision ||
              mode == NoteMode.READ || imageBusy || imageEditor != null) return;
          imageEditor = editor;
          imageRevision=editorRevision;
          imageSource = editor.getText().toString();
          imageStart = editor.getSelectionStart();
          imageEnd = editor.getSelectionEnd();
          Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
          intent.addCategory(Intent.CATEGORY_OPENABLE);
          intent.setType("image/*");
          intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"image/jpeg","image/png"});
          intent.putExtra(Intent.EXTRA_LOCAL_ONLY,true);
          intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
          try { imageLauncher.launch(intent); }
          catch (RuntimeException ex) { clearImageSelection(); error(); }
        }).show();
  }

  private void clearImageSelection()
  {
    imageEditor = null;
    imageSource = null;
  }

  private void receiveImage(Uri uri)
  {
    if (imageEditor == null) return; // A recreated or replaced editor never gets a stale insertion.
    EditText expected = imageEditor;
    String source = imageSource;
    int start = imageStart, end = imageEnd;
    long revision=imageRevision;
    clearImageSelection();
    if (editor != expected || editorRevision!=revision || mode == NoteMode.READ || imageBusy || importExecutor == null ||
        !editor.getText().toString().equals(source) || !MarkdownImages.local(uri))
    {
      if (isAdded()) Toast.makeText(requireContext(), R.string.es_notes_image_failed, Toast.LENGTH_LONG).show();
      return;
    }
    Context context = requireContext().getApplicationContext();
    long token=++imageGeneration;
    imageBusy = true;
    importExecutor.execute(() -> {
      MarkdownQuickInsert.Edit result = null;
      try
      {
        String reference = MarkdownImages.importImage(context, uri);
        result = MarkdownQuickInsert.prepare(source,start,end,MarkdownQuickInsert.Kind.IMAGE,0,0,reference);
      }
      catch (IOException | RuntimeException ignored) {}
      final MarkdownQuickInsert.Edit prepared = result;
      importHandler.post(() -> {
        if(token!=imageGeneration) return;
        if(!isAdded() || page==null || editor!=expected || editorRevision!=revision)
        {
          imageBusy=false;
          return;
        }
        Runnable apply=()->{
          if(token!=imageGeneration) return;
          imageBusy=false;
          if(!isAdded() || !isResumed() || page==null || editor!=expected || editorRevision!=revision) return;
          if(prepared==null || mode==NoteMode.READ || !editor.getText().toString().equals(source))
          {
            linkMessage(R.string.es_notes_image_failed);
            return;
          }
          applyQuickEdit(prepared);
          if(mode==NoteMode.SOURCE) setNoteMode(NoteMode.INLINE);
        };
        // ActivityResult may be delivered while STARTED, before RESUMED.
        // Keep only this verified insertion, never a reference to a replacement editor.
        if(isResumed()) apply.run();
        else pendingImageResult=apply;
      });
    });
  }

  private void setNoteMode(NoteMode next)
  {
    if (editor == null || markdownPreview == null) return;
    if(mode!=next) { editorRevision++; invalidateLinks(); }
    history.breakGroup();
    mode = next;
    boolean editing = next != NoteMode.READ;
    boolean showPreview = next == NoteMode.READ || next == NoteMode.PREVIEW;
    if (!editing)
    {
      InputMethodManager keyboard = (InputMethodManager) requireContext()
          .getSystemService(Context.INPUT_METHOD_SERVICE);
      if (keyboard != null) keyboard.hideSoftInputFromWindow(editor.getWindowToken(), 0);
      editor.clearFocus();
      titleEditor.clearFocus();
    }
    titleEditor.setEnabled(editing);
    editor.setVisibility(editing ? View.VISIBLE : View.GONE);
    formatting.setVisibility(editing ? View.VISIBLE : View.GONE);
    renderedNote.setVisibility(showPreview ? View.VISIBLE : View.GONE);
    int modeLabel=switch(next)
    {
      case INLINE -> R.string.es_notes_inline_mode;
      case SOURCE -> R.string.es_notes_source_mode;
      case READ -> R.string.es_notes_read_mode;
      case PREVIEW -> R.string.es_notes_preview_mode;
    };
    modeButton.setText(getString(modeLabel)+" ▾");
    modeButton.setContentDescription(getString(R.string.es_notes_editor_mode)+": "+getString(modeLabel));
    if (inlineEditor != null)
    {
      if (next == NoteMode.INLINE) inlineEditor.request();
      else inlineEditor.hide();
    }
    if (showPreview) markdownPreview.request(editor.getText().toString());
    else markdownPreview.hide();
  }

  private void closeMarkdownPreview()
  {
    editorRevision++;
    invalidateLinks();
    imageGeneration++;
    pendingImageResult=null;
    imageBusy=false;
    clearImageSelection();
    if (inlineEditor != null) inlineEditor.close();
    inlineEditor = null;
    if (markdownPreview != null) markdownPreview.close();
    markdownPreview = null;
    renderedNote = null;
    formatting = null;
    modeButton = undoButton = redoButton = null;
    history.clear();
  }

  private static MarkdownDraftStore draftStore(Context context) throws IOException
  {
    return new MarkdownDraftStore(new java.io.File(context.getNoBackupFilesDir(),"exploresense-notes"));
  }

  private MarkdownDraftStore draftStore() throws IOException
  { return draftStore(requireContext().getApplicationContext()); }

  private MarkdownDraftStore.Draft currentDraft()
  {
    String base="new";
    if(existing)
      try
      {
        var note=new WorkspaceNote(UUID.fromString(editingId),folder,savedTitle,savedText);
        base=app.organicmaps.workspace.WorkspaceRevision.sha256(note.encode());
      }
      catch(IllegalArgumentException ex) { base="unknown"; }
    return new MarkdownDraftStore.Draft(UUID.fromString(editingId),base,folder,
        titleEditor.getText().toString(),editor.getText().toString());
  }

  /** Emergency storage is independent of the catalog, including when its
   * index is damaged or the portable catalog limit prevents saving. */
  private boolean preserveFailedDraft()
  {
    try
    {
      var draft=currentDraft();
      var storage=draftStore();
      if(emergencyDraft!=null && emergencyDraft.draft().equals(draft))
      {
        try { if(emergencyDraft.equals(storage.read(emergencyDraft.token()))) return true; }
        catch(IOException ignored) { /* Publish a new record if possible. */ }
      }
      var previous=emergencyDraft;
      emergencyDraft=storage.save(draft);
      if(previous!=null)
        try { storage.remove(previous); }
        catch(IOException ignored) { /* Keep both verified copies. */ }
      return true;
    }
    catch(IOException | IllegalArgumentException ex) { return false; }
  }

  private void retireEmergencyDraft()
  {
    if(emergencyDraft==null) return;
    try
    {
      // Verify the visible editor content against the canonical catalog.
      // No deletion on a mere successful no-op from a stale editor.
      WorkspaceNote current=store.readNote(editingId);
      if(current==null || !current.title.equals(titleEditor.getText().toString().trim()) ||
          !current.text.contentEquals(editor.getText())) return;
      draftStore().remove(emergencyDraft);
      emergencyDraft=null;
    }
    catch(IOException | IllegalArgumentException ignored) { /* Keep recovery record. */ }
  }

  private void chooseEmergencyDraft()
  {
    if(page==null || editor!=null || importBusy || draftBusy || importExecutor==null) return;
    var expectedPage=page;
    long token=beginLinkReview();
    Context context=requireContext().getApplicationContext();
    draftBusy=true;
    importExecutor.execute(()->{
      MarkdownDraftStore.Inventory inventory;
      try { inventory=draftStore(context).list(); }
      catch(IOException | RuntimeException ex)
      {
        importHandler.post(()->{
          draftBusy=false;
          if(page==expectedPage && isAdded()) linkMessage(R.string.es_notes_draft_error);
        });
        return;
      }
      importHandler.post(()->{
        draftBusy=false;
        if(token!=linkGeneration || page!=expectedPage || editor!=null || !isAdded() || !isResumed()) return;
        if(inventory.unreadable()>0) linkMessage(R.string.es_notes_draft_corrupt);
        if(inventory.drafts().isEmpty())
        {
          if(inventory.unreadable()==0) linkMessage(R.string.es_notes_draft_empty);
          return;
        }
        CharSequence[] labels=new CharSequence[inventory.drafts().size()];
        for(int i=0;i<labels.length;i++)
        {
          var draft=inventory.drafts().get(i).draft();
          String title=draft.title().trim();
          String preview=draft.text().substring(0,Math.min(80,draft.text().length())).replace('\n',' ').replace('\r',' ');
          labels[i]=(i+1)+". "+(title.isEmpty()?getString(R.string.es_notes_untitled):title)+
              (draft.folder().isEmpty()?"":" — "+draft.folder())+"\n"+preview;
        }
        linkDialog=new PaletteAlertDialogBuilder(requireContext()).setTitle(R.string.es_notes_drafts)
            .setItems(labels,(d,w)->{
              if(token!=linkGeneration || page!=expectedPage || editor!=null || !isResumed()) return;
              var reviewed=inventory.drafts().get(w);
              linkDialog=new PaletteAlertDialogBuilder(requireContext()).setTitle(R.string.es_notes_drafts)
                  .setMessage(R.string.es_notes_draft_review)
                  .setPositiveButton(R.string.es_notes_draft_open,(dialog,which)->{
                    if(token!=linkGeneration || page!=expectedPage || editor!=null || !isResumed()) return;
                    try { restoreEmergencyDraft(reviewed); }
                    catch(IOException | IllegalArgumentException ex) { linkMessage(R.string.es_notes_draft_error); }
                  })
                  .setNeutralButton(R.string.es_notes_draft_discard,(dialog,which)->{
                    if(token!=linkGeneration || page!=expectedPage || editor!=null || !isResumed()) return;
                    linkDialog=new PaletteAlertDialogBuilder(requireContext()).setTitle(R.string.es_notes_draft_discard)
                        .setMessage(R.string.es_notes_draft_discard_confirm)
                        .setNegativeButton(android.R.string.cancel,null)
                        .setPositiveButton(R.string.es_notes_draft_discard,(confirm,button)->{
                          if(token!=linkGeneration || page!=expectedPage || editor!=null || !isResumed()) return;
                          try { draftStore().remove(reviewed); }
                          catch(IOException ex) { linkMessage(R.string.es_notes_draft_error); }
                        }).show();
                  }).setNegativeButton(android.R.string.cancel,null).show();
            }).setNegativeButton(android.R.string.cancel,null).show();
      });
    });
  }

  private void restoreEmergencyDraft(MarkdownDraftStore.Saved reviewed) throws IOException
  {
    if(!reviewed.equals(draftStore().read(reviewed.token()))) throw new IOException("Draft changed");
    var draft=reviewed.draft();
    WorkspaceNote current=null;
    boolean catalogAvailable=true;
    try { current=store.readNote(draft.note().toString()); }
    catch(IOException ex) { catalogAvailable=false; }
    // An unsaved new draft has no canonical association; use a new UUID
    // rather than risk reusing a deleted identity. Preserve a matching
    // existing note only when its reviewed base or exact final bytes agree.
    boolean resume=current!=null && (draft.matches(current) || draft.alreadySaved(current));
    String id=resume?current.id.toString():NotesStore.newId();
    folder=resume?current.folder:draft.folder();
    if(!catalogAvailable) folder="";
    else if(!folder.isEmpty())
      try { if(!store.folders().contains(folder)) folder=""; }
      catch(IOException ex) { folder=""; catalogAvailable=false; }
    directEditor=false;
    noteTrail.clear();
    showEditor(id,resume?current.text:null,draft.text());
    if(editor==null || titleEditor==null) throw new IOException("Cannot open recovery editor");
    if(resume) savedTitle=current.title;
    emergencyDraft=reviewed;
    titleEditor.setText(draft.title());
    setNoteMode(NoteMode.SOURCE);
    if(!catalogAvailable) linkMessage(R.string.es_notes_draft_catalog_unavailable);
    else if(!resume && (!draft.base().equals("new") || current!=null))
      linkMessage(R.string.es_notes_draft_recovered_copy);
  }

  private boolean save()
  {
    if (editor == null || editingId == null) return true;
    String value = editor.getText().toString(), title=titleEditor.getText().toString().trim();
    if ((value.equals(savedText) && title.equals(savedTitle)) ||
        (!existing && title.isEmpty() && value.trim().isEmpty()))
    {
      retireEmergencyDraft();
      return true;
    }
    try
    {
      if (existing) store.updateNote(editingId,savedTitle,savedText,title,value);
      else store.createNote(editingId,folder,title,value);
      savedText = value;
      savedTitle = title;
      existing = true;
      retireEmergencyDraft();
      return true;
    }
    catch (IOException | IllegalArgumentException ex)
    {
      linkMessage(preserveFailedDraft()?R.string.es_notes_draft_preserved:R.string.es_notes_draft_write_failed);
      return false;
    }
  }

  private void leaveEditor()
  {
    while (!noteTrail.isEmpty())
    {
      String id=noteTrail.removeLast();
      try
      {
        String value=store.read(id);
        if (value==null) continue;
        folder=store.folderOf(id);
        showEditor(id,value,value);
        setNoteMode(NoteMode.INLINE);
        return;
      }
      catch (IOException ex) { error(); break; }
    }
    if (directEditor) requireActivity().finish();
    else renderList();
  }

  private void confirmDelete(String id)
  {
    final app.organicmaps.workspace.WorkspaceNote reviewed;
    final app.organicmaps.workspace.ActiveWorkspace binding;
    try
    {
      reviewed = store.deletionCandidate(id);
      binding = app.organicmaps.workspace.ActiveWorkspace.read(requireContext());
    }
    catch (IOException ex) { error(); return; }
    String message;
    try
    {
      var assigned=NoteLinks.assignedObjects(requireContext(),id);
      message=assigned.isEmpty() ? getString(R.string.es_notes_delete_confirm) :
          getString(R.string.es_notes_delete_assigned,android.text.TextUtils.join("\n",assigned));
    }
    catch (Exception ex)
    {
      // Still allow confirmation; retry the safe unlink scan when confirmed.
      message=getString(R.string.es_notes_delete_scan_pending);
    }
    InstrumentPage expectedPage=page;
    EditText expectedEditor=editor;
    String expectedId=editingId, expectedFolder=folder;
    long token=beginLinkReview();
    linkDialog=new PaletteAlertDialogBuilder(requireContext()).setTitle(R.string.es_notes_delete)
        .setMessage(message).setNegativeButton(android.R.string.cancel,null)
        .setPositiveButton(R.string.es_notes_delete,(d,w) -> {
          if(token!=linkGeneration || !isResumed() || page!=expectedPage || editor!=expectedEditor ||
              !java.util.Objects.equals(editingId,expectedId) || !folder.equals(expectedFolder)) return;
          try
          {
            app.organicmaps.workspace.ActiveWorkspace.requireCurrent(requireContext(), binding);
            if (!java.util.Arrays.equals(reviewed.encode(), store.deletionCandidate(id).encode()))
              throw new IOException("Reviewed note changed");
            NoteLinks.detachAll(requireContext(),id);
            app.organicmaps.workspace.ActiveWorkspace.requireCurrent(requireContext(), binding);
            store.deleteReviewed(reviewed, binding == null ? null : binding.id,
                binding == null ? null : binding.epoch);
            // A list deletion must not navigate away from an unrelated editor.
            if(expectedEditor==null) renderList();
            else
            {
              editor = titleEditor = null;
              editingId = null;
              leaveEditor();
            }
          }
          catch (Exception ex)
          {
            Toast.makeText(requireContext(),R.string.es_notes_delete_incomplete,Toast.LENGTH_LONG).show();
          }
        }).show();
  }

  @Override public boolean onBackPressed()
  {
    if (editor != null)
    {
      if (save()) leaveEditor();
      return true;
    }
    if (!folder.isEmpty())
    {
      folder = NotesStore.parent(folder);
      renderList();
      return true;
    }
    return false;
  }

  @Override public void onResume()
  {
    super.onResume();
    Runnable pending=pendingImageResult;
    pendingImageResult=null;
    if(pending!=null) importHandler.post(pending);
  }

  @Override public void onPause()
  {
    invalidateLinks();
    invalidateSearch();
    save();
    super.onPause();
  }

  @Override public void onSaveInstanceState(@NonNull Bundle out)
  {
    super.onSaveInstanceState(out);
    out.putString("notes_folder",folder);
    out.putBoolean("note_direct_editor",directEditor);
    out.putStringArrayList("note_trail",new ArrayList<>(noteTrail));
    out.putString("notes_import_destination",importDestinationFolder);
    if (editor != null && editingId != null)
    {
      out.putInt("note_selection_start",editor.getSelectionStart());
      out.putInt("note_selection_end",editor.getSelectionEnd());
      out.putString("note_id",editingId);
      out.putString("note_mode",mode.name());
      out.putBoolean("note_existing",existing);
      // The Bundle holds only a verified emergency record token. Retain the
      // previous bounded fallback if independent storage is also unavailable.
      if (!save())
      {
        if(preserveFailedDraft())
        {
          out.putString("note_emergency_draft",emergencyDraft.token().toString());
          return;
        }
        if(editor.length()>32768) return;
        out.putString("note_text",editor.getText().toString());
        out.putString("note_title",titleEditor.getText().toString());
        if(!existing) out.putString("note_base","new");
        else
          try
          {
            var base=new WorkspaceNote(UUID.fromString(editingId),folder,savedTitle,savedText);
            out.putString("note_base",app.organicmaps.workspace.WorkspaceRevision.sha256(base.encode()));
          }
          catch(IllegalArgumentException ignored) { /* Restore as a separate draft. */ }
      }
    }
  }

  @Override public void onDestroy()
  {
    if (importExecutor != null)
    {
      importExecutor.shutdown();
      importExecutor = null;
    }
    super.onDestroy();
  }

  @Override public void onDestroyView()
  {
    invalidateSearch();
    closeMarkdownPreview();
    editor = titleEditor = null;
    page = null;
    notesRoot=notesHeader=null;
    if (workspaceViewRegistered)
    {
      workspaceViewRegistered = false;
      NotesStore.closeWorkspaceView();
      app.organicmaps.workspace.WorkspaceForegroundSync.requestSoon();
    }
    super.onDestroyView();
  }
}
