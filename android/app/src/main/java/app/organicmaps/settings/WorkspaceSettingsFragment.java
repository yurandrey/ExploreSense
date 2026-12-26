package app.organicmaps.settings;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputFilter;
import android.widget.EditText;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.Keep;
import androidx.preference.Preference;
import androidx.preference.PreferenceCategory;
import app.organicmaps.R;
import app.organicmaps.backup.BackupUtils;
import app.organicmaps.sdk.downloader.MapManager;
import app.organicmaps.sdk.util.concurrency.ThreadPool;
import app.organicmaps.util.PaletteAlertDialogBuilder;
import app.organicmaps.workspace.ActiveWorkspace;
import app.organicmaps.workspace.AvailabilityReport;
import app.organicmaps.workspace.WorkspaceAvailability;
import app.organicmaps.workspace.MapResourceAdapter;
import app.organicmaps.workspace.ResourceIntent;
import app.organicmaps.workspace.ResourceInventory;
import app.organicmaps.workspace.ResourceReconciler;
import app.organicmaps.workspace.ResourceScope;
import app.organicmaps.workspace.ResourceRemoval;
import app.organicmaps.workspace.RemovalLedger;
import java.util.function.Consumer;
import app.organicmaps.workspace.WorkspaceDeviceRecord;
import app.organicmaps.workspace.WorkspaceSession;
import app.organicmaps.workspace.WorkspaceNoteSync;
import app.organicmaps.workspace.WorkspaceNote;
import app.organicmaps.workspace.WorkspaceRevision;
import app.organicmaps.workspace.WorkspaceNoteSyncStatus;
import app.organicmaps.workspace.WorkspaceDownloadControl;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;
import java.util.List;
import java.util.UUID;

/** Foreground setup and resource control. Existing user data is not migrated yet. */
@Keep
public final class WorkspaceSettingsFragment extends BaseXmlSettingsFragment
{
  private final Handler main = new Handler(Looper.getMainLooper());
  private ActiveWorkspace binding;
  private WorkspaceSession session;
  private java.util.Map<UUID, AvailabilityReport> availability = java.util.Collections.emptyMap();
  private boolean busy, selectionKnown, pickerPending;
  private final Runnable noteStatusListener = this::renderNoteStatus;
  private String pickerExpected;
  private final ActivityResultLauncher<Intent> createPicker = registerForActivityResult(
      new ActivityResultContracts.StartActivityForResult(), result -> selected(result, true));
  private final ActivityResultLauncher<Intent> openPicker = registerForActivityResult(
      new ActivityResultContracts.StartActivityForResult(), result -> selected(result, false));

  @Override protected int getXmlResources() { return R.xml.prefs_workspace; }

  @Override public void onCreatePreferences(Bundle state, String root)
  {
    super.onCreatePreferences(state, root);
    if (state != null)
    {
      pickerPending = state.getBoolean("es_ws_picker_pending");
      pickerExpected = state.getString("es_ws_picker_expected");
    }
    getPreference("es_ws_create").setOnPreferenceClickListener(pref -> { pick(true); return true; });
    getPreference("es_ws_open").setOnPreferenceClickListener(pref -> { pick(false); return true; });
    getPreference("es_ws_disconnect").setOnPreferenceClickListener(pref -> {
      ActiveWorkspace previous = binding;
      new PaletteAlertDialogBuilder(requireContext()).setMessage(R.string.es_ws_disconnect_confirm)
          .setNegativeButton(android.R.string.cancel, null)
          .setPositiveButton(android.R.string.ok, (d,w) -> run(context -> {
            ActiveWorkspace.disconnect(context, previous);
            return null;
          }, false)).show();
      return true;
    });
    getPreference("es_ws_refresh").setOnPreferenceClickListener(pref -> { refresh(false); return true; });
    getPreference("es_ws_apply").setOnPreferenceClickListener(pref -> { refresh(true); return true; });
    getPreference("es_ws_resume_paused").setOnPreferenceClickListener(pref -> {
      new PaletteAlertDialogBuilder(requireContext()).setMessage(R.string.es_ws_resume_paused_confirm)
          .setNegativeButton(android.R.string.cancel, null)
          .setPositiveButton(android.R.string.ok, (d,w) -> {
            if (WorkspaceDownloadControl.resumeAll(requireContext())) refresh(true);
            else message(R.string.es_ws_pause_error);
          }).show();
      return true;
    });
    getPreference("es_ws_restore_known").setOnPreferenceClickListener(pref -> {
      WorkspaceSession current = session;
      if (current != null)
        new PaletteAlertDialogBuilder(requireContext()).setMessage(R.string.es_ws_restore_confirm)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok, (d,w) -> run(context -> current.retryKnown(context), false)).show();
      return true;
    });
    getPreference("es_ws_sync_notes").setOnPreferenceClickListener(pref -> { noteSyncDetails(); return true; });
    getPreference("es_ws_name").setOnPreferenceClickListener(pref -> { rename(); return true; });
    render();
  }

  @Override public void onResume()
  {
    super.onResume();
    WorkspaceNoteSyncStatus.addListener(noteStatusListener);
    renderNoteStatus();
    if (!busy && !pickerPending) refresh(false);
  }

  @Override public void onPause()
  {
    WorkspaceNoteSyncStatus.removeListener(noteStatusListener);
    super.onPause();
  }

  @Override public void onSaveInstanceState(android.os.Bundle state)
  {
    super.onSaveInstanceState(state);
    state.putBoolean("es_ws_picker_pending", pickerPending);
    state.putString("es_ws_picker_expected", pickerExpected);
  }

  private static String bindingToken(ActiveWorkspace value)
  {
    return value == null ? "none" : value.id + "\n" + value.tree + "\n" + value.epoch;
  }

  private void pick(boolean create)
  {
    if (busy || pickerPending || !selectionKnown || (create && binding != null)) return;
    Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
        .putExtra(Intent.EXTRA_LOCAL_ONLY, true)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION |
            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
    try
    {
      pickerExpected = bindingToken(binding);
      pickerPending = true;
      render();
      (create ? createPicker : openPicker).launch(intent);
    }
    catch (RuntimeException ex)
    {
      pickerPending = false;
      pickerExpected = null;
      render();
      message(R.string.error_no_file_manager_app);
    }
  }

  private void selected(androidx.activity.result.ActivityResult result, boolean create)
  {
    pickerPending = false;
    String expected = pickerExpected;
    pickerExpected = null;
    if (result.getResultCode() != Activity.RESULT_OK || result.getData() == null || !isAdded())
    {
      if (isAdded()) refresh(false);
      return;
    }
    Intent data = result.getData();
    // A result after rotation/recreation must still belong to the binding
    // captured before the picker launched, not a newly selected workspace.
    if (expected == null) { refresh(false); message(R.string.es_ws_select_again); return; }
    run(context -> {
      ActiveWorkspace previous = ActiveWorkspace.read(context);
      if (!expected.equals(bindingToken(previous))) throw new java.io.IOException("Workspace selection changed");
      ActiveWorkspace selected = ActiveWorkspace.connect(context, data.getData(), data.getFlags(), create, previous);
      return WorkspaceSession.load(context, selected, context.getString(R.string.es_ws_default_device));
    }, false, ready -> app.organicmaps.workspace.WorkspaceForegroundSync.requestSoon());
  }

  private interface Task { WorkspaceSession execute(Context context) throws Exception; }

  private void refresh(boolean apply)
  {
    run(context -> {
      ActiveWorkspace active = ActiveWorkspace.read(context);
      return active == null ? null :
          WorkspaceSession.load(context, active, context.getString(R.string.es_ws_default_device));
    }, apply);
  }

  private void run(Task task, boolean apply)
  {
    run(task, apply, null);
  }

  private void run(Task task, boolean apply, Consumer<WorkspaceSession> after)
  {
    if (busy || !isAdded()) return;
    busy = true;
    render();
    Context context = requireContext().getApplicationContext();
    ThreadPool.getStorage().execute(() -> {
      WorkspaceSession ready = null;
      ActiveWorkspace active = null;
      boolean known = false, ok = false;
      try { ready = task.execute(context); ok = true; }
      catch (Exception ignored) {}
      try { active = ActiveWorkspace.read(context); known = true; }
      catch (Exception ignored) {}
      java.util.Map<UUID, AvailabilityReport> reports = java.util.Collections.emptyMap();
      if (ready != null)
        try { reports = ready.binding.open(context).readAvailability(ready.devices); }
        catch (Exception ignored) {}
      final java.util.Map<UUID, AvailabilityReport> observed = reports;
      final WorkspaceSession value = ready;
      final ActiveWorkspace selected = active;
      final boolean selectionValid = known, success = ok;
      main.post(() -> {
        busy = false;
        binding = selected;
        selectionKnown = selectionValid;
        session = success && value != null && value.binding.equals(selected) ? value : null;
        availability = session == null ? java.util.Collections.emptyMap() : observed;
        if (!isAdded() || getView() == null) return;
        render();
        if (!success || !selectionValid) message(R.string.es_ws_failed);
        else if (isResumed() && session != null)
        {
          try { WorkspaceAvailability.publish(requireContext(), session); }
          catch (RuntimeException ignored) {}
          if (after != null) after.accept(session);
          else if (apply) applyDownloads(session);
        }
      });
    });
  }

  private void noteSyncDetails()
  {
    WorkspaceSession current = session;
    if (current == null || busy) return;
    java.util.concurrent.atomic.AtomicReference<WorkspaceNoteSync.Plan> result =
        new java.util.concurrent.atomic.AtomicReference<>();
    run(context -> {
      result.set(current.previewNoteSync(context));
      return current;
    }, false, ready -> {
      WorkspaceNoteSync.Plan plan = result.get();
      if (plan == null) return;
      StringBuilder summary = new StringBuilder(getString(R.string.es_ws_note_auto_details,
          plan.publications.size(), plan.imports.size(), plan.conflicts()));
      PaletteAlertDialogBuilder dialog = new PaletteAlertDialogBuilder(requireContext());
      dialog.setTitle(R.string.es_ws_sync_notes).setMessage(summary.toString())
          .setPositiveButton(android.R.string.ok, null);
      if (plan.conflicts() > 0)
        dialog.setNeutralButton(R.string.es_ws_note_conflicts_review, (d,w) -> reviewNoteConflicts(ready, plan));
      dialog.show();
    });
  }

  private void reviewNoteConflicts(WorkspaceSession current, WorkspaceNoteSync.Plan plan)
  {
    if (!isAdded() || !isResumed()) return;
    List<WorkspaceNoteSync.Entry> conflicts = new ArrayList<>();
    List<CharSequence> labels = new ArrayList<>();
    for (WorkspaceNoteSync.Entry entry : plan.entries)
    {
      if (entry.action != WorkspaceNoteSync.Action.CONFLICT) continue;
      conflicts.add(entry);
      WorkspaceNote display = entry.local;
      if (display == null)
      {
        try
        {
          for (WorkspaceRevision revision : entry.remote)
            if (!revision.deleted()) { display = WorkspaceNote.decode(revision); break; }
        }
        catch (java.io.IOException ex) { message(R.string.es_ws_failed); return; }
      }
      labels.add(conflicts.size() + ". " + noteDisplayLabel(display));
    }
    new PaletteAlertDialogBuilder(requireContext()).setTitle(R.string.es_ws_note_conflicts_review)
        .setItems(labels.toArray(new CharSequence[0]), (d,w) -> reviewNoteVersions(current, plan, conflicts.get(w)))
        .setNegativeButton(android.R.string.cancel, null).show();
  }

  /** Display only logical note metadata, never its storage filename or UUID.
   * Duplicate titles remain distinct by their reviewed list positions. */
  private String noteDisplayLabel(WorkspaceNote note)
  {
    if (note == null) return getString(R.string.es_ws_note_local_missing);
    String label = note.title;
    if (label.isEmpty())
    {
      label = note.text.trim().replaceAll("\\s+", " ");
      if (label.length() > 80)
      {
        int end = 80;
        if (Character.isHighSurrogate(label.charAt(end - 1))) end--;
        label = label.substring(0, end) + "…";
      }
      if (label.isEmpty()) label = getString(R.string.es_notes_untitled);
    }
    return note.folder.isEmpty() ? label : note.folder + " / " + label;
  }

  private String noteAuthorLabel(WorkspaceSession current, UUID author)
  {
    for (WorkspaceDeviceRecord.Entry device : current.devices)
      if (device.id.equals(author) && !device.names.isEmpty())
        return String.join(" / ", device.names);
    return getString(R.string.es_ws_note_unknown_device);
  }

  private void reviewNoteVersions(WorkspaceSession current, WorkspaceNoteSync.Plan plan,
                                  WorkspaceNoteSync.Entry entry)
  {
    if (!isAdded() || !isResumed()) return;
    List<WorkspaceNote> versions = new ArrayList<>();
    List<CharSequence> labels = new ArrayList<>();
    versions.add(entry.local);
    labels.add(getString(entry.local == null ? R.string.es_ws_note_local_missing : R.string.es_ws_note_local_version));
    try
    {
      for (WorkspaceRevision revision : entry.remote)
      {
        versions.add(revision.deleted() ? null : WorkspaceNote.decode(revision));
        labels.add(getString(revision.deleted() ? R.string.es_ws_note_deleted_version :
            R.string.es_ws_note_shared_version, noteAuthorLabel(current, revision.authorId()),
            Integer.toString(versions.size() - 1)));
      }
    }
    catch (java.io.IOException ex) { message(R.string.es_ws_failed); return; }
    boolean canDelete = !entry.remote.isEmpty();
    if (canDelete) labels.add(getString(R.string.es_ws_note_choose_deletion));
    new PaletteAlertDialogBuilder(requireContext()).setTitle(R.string.es_ws_note_versions)
        .setItems(labels.toArray(new CharSequence[0]), (d,w) -> {
          if (w == versions.size())
          {
            confirmNoteDeletion(current, plan, entry);
            return;
          }
          WorkspaceNote chosen = versions.get(w);
          if (chosen == null)
          {
            if (canDelete) confirmNoteDeletion(current, plan, entry);
            else message(R.string.es_ws_failed);
          }
          else showNoteVersion(current, plan, chosen);
        }).setNegativeButton(android.R.string.cancel, null).show();
  }

  private void confirmNoteDeletion(WorkspaceSession current, WorkspaceNoteSync.Plan plan,
                                   WorkspaceNoteSync.Entry entry)
  {
    if (!isAdded() || !isResumed() || busy || entry.remote.isEmpty()) return;
    new PaletteAlertDialogBuilder(requireContext())
        .setTitle(R.string.es_ws_note_choose_deletion)
        .setMessage(R.string.es_ws_note_delete_confirm)
        .setNegativeButton(android.R.string.cancel, null)
        .setPositiveButton(android.R.string.ok, (d,w) ->
            run(context -> current.resolveNoteDeletion(context, plan.reviewId, entry.id), false,
                result -> {
                  app.organicmaps.workspace.WorkspaceForegroundSync.requestSoon();
                  message(R.string.es_ws_note_delete_accepted);
                })).show();
  }

  private void showNoteVersion(WorkspaceSession current, WorkspaceNoteSync.Plan plan, WorkspaceNote chosen)
  {
    if (!isAdded() || !isResumed()) return;
    android.widget.ScrollView scroll = new android.widget.ScrollView(requireContext());
    android.widget.TextView text = new android.widget.TextView(requireContext());
    text.setTextIsSelectable(true);
    int pad = (int) (16 * getResources().getDisplayMetrics().density);
    text.setPadding(pad, pad, pad, pad);
    text.setText(chosen.folder + "\n" + chosen.title + "\n\n" + chosen.text);
    scroll.addView(text);
    new PaletteAlertDialogBuilder(requireContext()).setTitle(R.string.es_ws_note_versions)
        .setView(scroll)
        .setNegativeButton(android.R.string.cancel, null)
        .setPositiveButton(R.string.es_ws_note_use_version, (d,w) -> confirmNoteResolution(current, plan, chosen, false))
        .setNeutralButton(R.string.es_ws_note_more_choices, (d,w) -> noteResolutionChoices(current, plan, chosen))
        .show();
  }

  private void noteResolutionChoices(WorkspaceSession current, WorkspaceNoteSync.Plan plan, WorkspaceNote chosen)
  {
    if (!isAdded() || !isResumed()) return;
    CharSequence[] choices = {getString(R.string.es_ws_note_keep_all), getString(R.string.es_ws_note_combine)};
    new PaletteAlertDialogBuilder(requireContext()).setTitle(R.string.es_ws_note_more_choices)
        .setItems(choices, (d,w) -> {
          if (w == 0) confirmNoteResolution(current, plan, chosen, true);
          else editResolvedNote(current, plan, chosen);
        }).setNegativeButton(android.R.string.cancel, null).show();
  }

  private void editResolvedNote(WorkspaceSession current, WorkspaceNoteSync.Plan plan, WorkspaceNote chosen)
  {
    if (!isAdded() || !isResumed()) return;
    EditText input = new EditText(requireContext());
    input.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE);
    input.setGravity(android.view.Gravity.TOP);
    input.setMinLines(6);
    input.setMaxLines(14);
    input.setFilters(new InputFilter[] { new InputFilter.LengthFilter(WorkspaceNote.MAX_CHARS) });
    input.setText(chosen.text);
    new PaletteAlertDialogBuilder(requireContext()).setTitle(R.string.es_ws_note_combine).setView(input)
        .setNegativeButton(android.R.string.cancel, null)
        .setPositiveButton(android.R.string.ok, (d,w) -> {
          try
          {
            WorkspaceNote combined = new WorkspaceNote(chosen.id, chosen.folder, chosen.title, input.getText().toString());
            confirmNoteResolution(current, plan, combined, false);
          }
          catch (IllegalArgumentException ex) { message(R.string.es_ws_failed); }
        }).show();
  }

  private void confirmNoteResolution(WorkspaceSession current, WorkspaceNoteSync.Plan plan,
                                     WorkspaceNote chosen, boolean keepAll)
  {
    if (!isAdded() || !isResumed()) return;
    new PaletteAlertDialogBuilder(requireContext())
        .setMessage(keepAll ? R.string.es_ws_note_keep_all_confirm : R.string.es_ws_note_resolve_confirm)
        .setNegativeButton(android.R.string.cancel, null)
        .setPositiveButton(android.R.string.ok, (d,w) ->
            run(context -> current.resolveNote(context, plan.reviewId, chosen, keepAll), false,
                result -> {
                  app.organicmaps.workspace.WorkspaceForegroundSync.requestSoon();
                  message(R.string.es_ws_note_resolved);
                })).show();
  }

  private void rename()
  {
    WorkspaceSession current = session;
    if (current == null || busy) return;
    EditText input = new EditText(requireContext());
    input.setSingleLine(true);
    input.setFilters(new InputFilter[] { new InputFilter.LengthFilter(120) });
    input.setText(current.device.name());
    new PaletteAlertDialogBuilder(requireContext()).setTitle(R.string.es_ws_name).setView(input)
        .setNegativeButton(android.R.string.cancel, null)
        .setPositiveButton(android.R.string.ok, (d,w) -> {
          String name = input.getText().toString().trim();
          if (name.isEmpty()) { message(R.string.es_ws_failed); return; }
          run(context -> current.rename(context, name), false);
        }).show();
  }

  private void message(int text)
  {
    if (isAdded() && isResumed())
      new PaletteAlertDialogBuilder(requireContext()).setMessage(text)
          .setPositiveButton(android.R.string.ok, null).show();
  }

  private void renderNoteStatus()
  {
    if (!isAdded()) return;
    WorkspaceNoteSyncStatus.Result noteStatus = WorkspaceNoteSyncStatus.get(binding);
    getPreference("es_ws_sync_notes").setSummary(noteStatus == null ?
        getString(R.string.es_ws_note_auto_wait) : noteStatus.failed ?
        getString(R.string.es_ws_note_auto_error) : noteStatus.deferred ?
        getString(R.string.es_ws_note_auto_deferred) :
        getString(R.string.es_ws_note_auto_conflicts, noteStatus.conflicts));
  }

  private void render()
  {
    boolean enabled = !busy && !pickerPending;
    boolean connected = binding != null;
    boolean ready = enabled && session != null && session.inventory.complete();
    getPreference("es_ws_status").setSummary(busy ? getString(R.string.es_ws_busy) :
        !selectionKnown ? getString(R.string.es_ws_unknown) :
        !connected ? getString(R.string.es_ws_disconnected) :
        BackupUtils.formatReadableFolderPath(requireContext(), binding.tree) + "\n" +
            getString(session == null ? R.string.es_ws_unavailable :
                session.inventory.complete() ? R.string.es_ws_connected : R.string.es_ws_incomplete));
    getPreference("es_ws_create").setEnabled(enabled && selectionKnown && !connected);
    getPreference("es_ws_open").setEnabled(enabled && selectionKnown);
    getPreference("es_ws_disconnect").setEnabled(enabled && connected);
    getPreference("es_ws_refresh").setEnabled(enabled);
    getPreference("es_ws_apply").setEnabled(ready);
    getPreference("es_ws_resume_paused").setEnabled(ready && WorkspaceDownloadControl.hasPauses(requireContext()));
    getPreference("es_ws_name").setEnabled(ready);
    getPreference("es_ws_sync_notes").setEnabled(ready);
    renderNoteStatus();
    getPreference("es_ws_name").setSummary(session == null ? "" : session.device.name());
    getPreference("es_ws_restore_known").setEnabled(enabled && session != null && !session.missingKnown.isEmpty());
    PreferenceCategory devices = getPreference("es_ws_devices");
    PreferenceCategory resources = getPreference("es_ws_resources");
    devices.removeAll();
    resources.removeAll();
    PreferenceCategory unregistered = getPreference("es_ws_unregistered");
    unregistered.removeAll();
    if (session == null) return;
    for (WorkspaceDeviceRecord.Entry entry : session.devices)
    {
      Preference row = new Preference(requireContext());
      row.setPersistent(false);
      row.setSelectable(false);
      row.setTitle(String.join(" / ", entry.names));
      row.setSummary(entry.id.toString() + (entry.id.equals(session.device.id()) ?
          "\n" + getString(R.string.es_ws_this_device) : "") +
          (entry.state == app.organicmaps.workspace.WorkspaceHistory.State.CONFLICT ?
              "\n" + getString(R.string.es_ws_conflict) : ""));
      devices.addPreference(row);
    }
    Set<UUID> registered = new HashSet<>();
    for (ResourceInventory.Entry entry : session.inventory.entries())
    {
      registered.add(entry.key.id());
      Preference row = new Preference(requireContext());
      row.setPersistent(false);
      boolean supported = MapResourceAdapter.supports(entry.key);
      row.setTitle(supported ? MapManager.nativeGetName(entry.key.resource) : entry.key.resource);
      row.setSummary(scopeText(session, entry) + "\n" + localText(entry) + removalText(session, entry));
      row.setEnabled(ready);
      row.setOnPreferenceClickListener(pref -> { actions(entry); return true; });
      resources.addPreference(row);
    }
    List<String> installed = new ArrayList<>();
    MapManager.nativeListWorkspaceInstalledMaps(installed);
    for (String id : installed)
    {
      ResourceIntent.Key key;
      try { key = new ResourceIntent.Key(MapResourceAdapter.PROVIDER, MapResourceAdapter.TYPE, id); }
      catch (IllegalArgumentException ex) { continue; }
      if (registered.contains(key.id())) continue;
      Preference row = new Preference(requireContext());
      row.setPersistent(false);
      row.setTitle(MapManager.nativeGetName(id));
      row.setSummary(R.string.es_ws_unregistered_summary);
      row.setEnabled(ready);
      row.setOnPreferenceClickListener(pref -> { adopt(key); return true; });
      unregistered.addPreference(row);
    }
  }

  private void adopt(ResourceIntent.Key key)
  {
    WorkspaceSession current = session;
    if (current == null || busy || !current.inventory.complete() || !MapResourceAdapter.supports(key) ||
        !MapManager.nativeCanDeleteWorkspaceMap(key.resource)) return;
    CharSequence[] labels = {getString(R.string.es_ws_sync_all), getString(R.string.es_ws_sync_here)};
    new PaletteAlertDialogBuilder(requireContext()).setTitle(MapManager.nativeGetName(key.resource))
        .setItems(labels, (d,w) -> {
          if (MapResourceAdapter.supports(key) && MapManager.nativeCanDeleteWorkspaceMap(key.resource))
            run(context -> current.adoptMap(context, key, w == 0), false);
        }).show();
  }

  private String scopeText(WorkspaceSession current, ResourceInventory.Entry entry)
  {
    if (entry.evaluation.state() != ResourceIntent.State.READY) return getString(R.string.es_ws_conflict);
    ResourceScope scope = entry.evaluation.scope();
    if (scope.isRemoved()) return getString(R.string.es_ws_removed);
    List<String> names = new ArrayList<>();
    for (UUID id : scope.deviceIds())
    {
      String name = id.toString();
      for (WorkspaceDeviceRecord.Entry d : current.devices)
        if (d.id.equals(id) && !d.names.isEmpty()) { name = String.join(" / ", d.names); break; }
      names.add(name);
    }
    if (scope.isGlobal()) return names.isEmpty() ? getString(R.string.es_ws_all) :
        getString(R.string.es_ws_except, String.join(", ", names));
    return getString(R.string.es_ws_only, String.join(", ", names));
  }

  private String localText(ResourceInventory.Entry entry)
  {
    switch (MapResourceAdapter.state(entry.key))
    {
      case INSTALLED: case OUTDATED: return getString(R.string.es_ws_installed);
      case QUEUED: case ACTIVE: case APPLYING: return getString(R.string.es_ws_downloading);
      case MISSING: return getString(WorkspaceDownloadControl.paused(requireContext(), entry.key) ?
          R.string.es_ws_download_paused : R.string.es_ws_missing);
      case FAILED: return getString(R.string.es_ws_download_failed);
      default: return getString(R.string.es_ws_unsupported);
    }
  }

  private void actions(ResourceInventory.Entry entry)
  {
    WorkspaceSession current = session;
    if (current == null || busy || !current.inventory.complete()) return;
    if (entry.evaluation.canMergeAdditions())
    {
      new PaletteAlertDialogBuilder(requireContext()).setMessage(R.string.es_ws_merge_confirm)
          .setNegativeButton(android.R.string.cancel, null)
          .setPositiveButton(android.R.string.ok, (d,w) -> run(context -> current.mergeAdditions(context, entry), false)).show();
      return;
    }
    if (entry.evaluation.state() != ResourceIntent.State.READY)
    {
      message(R.string.es_ws_conflict);
      return;
    }
    if (!MapResourceAdapter.supports(entry.key)) { message(R.string.es_ws_unsupported); return; }
    List<CharSequence> labels = new ArrayList<>();
    List<Runnable> choices = new ArrayList<>();
    labels.add(getString(R.string.es_ws_availability));
    choices.add(() -> showAvailability(current, entry));
    ResourceScope scope = entry.evaluation.scope();
    if (!scope.equals(ResourceScope.all()))
    {
      labels.add(getString(R.string.es_ws_sync_all));
      choices.add(() -> run(context -> current.synchronize(context, entry, true), true));
    }
    if (!scope.wants(current.device.id()))
    {
      labels.add(getString(R.string.es_ws_sync_here));
      choices.add(() -> run(context -> current.synchronize(context, entry, false), true));
    }
    labels.add(getString(R.string.es_ws_remove_scope));
    choices.add(() -> removalChoices(current, entry));
    try
    {
      String directive = entry.removalDirective(current.device.id());
      if (directive != null && !new RemovalLedger(requireContext().getNoBackupFilesDir(),
          current.binding.id, current.device.id()).claimed(entry.key.id(), directive))
      {
        labels.add(getString(R.string.es_ws_apply_removal_here));
        choices.add(() -> confirmLocalRemoval(current, entry, directive));
      }
    }
    catch (java.io.IOException ex) { message(R.string.es_ws_failed); return; }
    new PaletteAlertDialogBuilder(requireContext()).setTitle(MapManager.nativeGetName(entry.key.resource))
        .setItems(labels.toArray(new CharSequence[0]), (d,w) -> choices.get(w).run()).show();
  }

  private void showAvailability(WorkspaceSession current, ResourceInventory.Entry entry)
  {
    StringBuilder text = new StringBuilder();
    for (WorkspaceDeviceRecord.Entry device : current.devices)
    {
      if (text.length() > 32000) break;
      if (text.length() > 0) text.append("\n\n");
      text.append(String.join(" / ", device.names)).append(" (").append(device.id).append(")\n");
      if (device.id.equals(current.device.id()))
      {
        text.append(localText(entry));
        continue;
      }
      AvailabilityReport report = availability.get(device.id);
      AvailabilityReport.State state = report == null ? null : report.entries.get(entry.key.id());
      if (state == null)
      {
        text.append(getString(R.string.es_ws_availability_unknown));
        continue;
      }
      int label = switch (state)
      {
        case AVAILABLE -> R.string.es_ws_availability_available;
        case PENDING -> R.string.es_ws_availability_pending;
        case UNAVAILABLE -> R.string.es_ws_availability_unavailable;
      };
      text.append(getString(label)).append("\n").append(getString(R.string.es_ws_availability_observed,
          java.text.DateFormat.getDateTimeInstance().format(new java.util.Date(report.observedAt))));
    }
    new PaletteAlertDialogBuilder(requireContext()).setTitle(R.string.es_ws_availability)
        .setMessage(text.toString()).setPositiveButton(android.R.string.ok, null).show();
  }

  private String removalText(WorkspaceSession current, ResourceInventory.Entry entry)
  {
    try
    {
      String directive = entry.removalDirective(current.device.id());
      if (directive == null || MapResourceAdapter.state(entry.key) == ResourceReconciler.LocalState.MISSING)
        return "";
      boolean claimed = new RemovalLedger(requireContext().getNoBackupFilesDir(),
          current.binding.id, current.device.id()).claimed(entry.key.id(), directive);
      return "\n" + getString(claimed ? R.string.es_ws_removal_claimed : R.string.es_ws_removal_pending);
    }
    catch (java.io.IOException ex) { return "\n" + getString(R.string.es_ws_failed); }
  }

  private void removalChoices(WorkspaceSession current, ResourceInventory.Entry entry)
  {
    CharSequence[] labels = {getString(R.string.es_ws_remove_here), getString(R.string.es_ws_remove_all),
        getString(R.string.es_ws_retain_only)};
    new PaletteAlertDialogBuilder(requireContext()).setTitle(R.string.es_ws_remove_scope)
        .setItems(labels, (d,w) -> {
          if (w == 2) chooseRecipients(current, entry);
          else confirmScope(current, entry, w == 0 ? ResourceRemoval.Mode.HERE : ResourceRemoval.Mode.ALL,
              java.util.Collections.emptySet());
        }).setNegativeButton(android.R.string.cancel, null).show();
  }

  private void chooseRecipients(WorkspaceSession current, ResourceInventory.Entry entry)
  {
    List<WorkspaceDeviceRecord.Entry> devices = current.devices;
    CharSequence[] names = new CharSequence[devices.size()];
    boolean[] checked = new boolean[devices.size()];
    for (int i = 0; i < devices.size(); i++)
    {
      WorkspaceDeviceRecord.Entry device = devices.get(i);
      if (device.state != app.organicmaps.workspace.WorkspaceHistory.State.LIVE)
      {
        message(R.string.es_ws_conflict);
        return;
      }
      names[i] = String.join(" / ", device.names) + " (" + device.id.toString() + ")";
      checked[i] = entry.evaluation.scope().wants(device.id);
    }
    new PaletteAlertDialogBuilder(requireContext()).setTitle(R.string.es_ws_retain_only)
        .setMultiChoiceItems(names, checked, (d,w,v) -> checked[w] = v)
        .setNegativeButton(android.R.string.cancel, null)
        .setPositiveButton(android.R.string.ok, (d,w) -> {
          Set<UUID> selected = new HashSet<>();
          for (int i = 0; i < checked.length; i++) if (checked[i]) selected.add(devices.get(i).id);
          confirmScope(current, entry, ResourceRemoval.Mode.SELECTED, selected);
        }).show();
  }

  private void confirmScope(WorkspaceSession current, ResourceInventory.Entry entry,
                            ResourceRemoval.Mode mode, Set<UUID> selected)
  {
    int text = mode == ResourceRemoval.Mode.HERE ? R.string.es_ws_remove_here_confirm :
        mode == ResourceRemoval.Mode.ALL || selected.isEmpty() ? R.string.es_ws_remove_all_confirm :
            R.string.es_ws_retain_confirm;
    new PaletteAlertDialogBuilder(requireContext()).setMessage(text)
        .setNegativeButton(android.R.string.cancel, null)
        .setPositiveButton(android.R.string.ok, (d,w) ->
            run(context -> current.remove(context, entry, mode, selected), false)).show();
  }

  private void confirmLocalRemoval(WorkspaceSession current, ResourceInventory.Entry entry, String directive)
  {
    new PaletteAlertDialogBuilder(requireContext()).setTitle(MapManager.nativeGetName(entry.key.resource))
        .setMessage(R.string.es_ws_apply_removal_confirm)
        .setNegativeButton(android.R.string.cancel, null)
        .setPositiveButton(android.R.string.ok, (d,w) -> run(
            context -> current.reviewRemoval(context, entry, directive), false, fresh -> {
              try
              {
                MapResourceAdapter.RemovalResult result =
                    MapResourceAdapter.applyReviewedRemoval(requireContext(), fresh, entry.key, directive);
                render();
                int text = switch (result)
                {
                  case SUBMITTED -> R.string.es_ws_removal_submitted;
                  case NOT_NEEDED -> R.string.es_ws_removal_not_needed;
                  case CLAIMED -> R.string.es_ws_removal_claimed;
                  case WAIT -> R.string.es_ws_removal_wait;
                };
                message(text);
              }
              catch (Exception ex) { render(); message(R.string.es_ws_failed); }
            })).show();
  }

  /** Explicit foreground action only; no hidden automatic downloads yet. */
  private void applyDownloads(WorkspaceSession current)
  {
    if (!current.inventory.complete() || !isResumed()) return;
    int submitted = 0;
    for (ResourceInventory.Entry entry : current.inventory.entries())
    {
      if (submitted >= 16) break;
      if (WorkspaceDownloadControl.paused(requireContext(), entry.key)) continue;
      try
      {
        ResourceReconciler.Action action =
            MapResourceAdapter.reconcileDownload(requireContext(), current, entry, false);
        if (action == ResourceReconciler.Action.DOWNLOAD) submitted++;
      }
      catch (Exception ex)
      {
        render();
        message(R.string.es_ws_failed);
        return;
      }
    }
    render();
    if (isResumed())
      new PaletteAlertDialogBuilder(requireContext()).setMessage(getString(R.string.es_ws_submitted, submitted))
          .setPositiveButton(android.R.string.ok, null).show();
  }
}
