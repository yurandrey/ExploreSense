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
import app.organicmaps.workspace.WorkspaceMarkdownUpdate;
import app.organicmaps.workspace.WorkspaceMarkdownRestore;
import app.organicmaps.workspace.WorkspaceMarkdownDelete;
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
  private static final int PAGE_SIZE=30;
  private int devicePage, resourcePage, unregisteredPage;
  private ActiveWorkspace displayedBinding;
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
    getPreference("es_ws_markdown").setOnPreferenceClickListener(pref -> { markdownOverview(); return true; });
    getPreference("es_md_auto").setOnPreferenceClickListener(pref -> { markdownAutomaticMode(); return true; });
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

  private void markdownAutomaticMode()
  {
    WorkspaceSession current = session;
    if (current == null || busy || !isResumed()) return;
    var enabled = new java.util.concurrent.atomic.AtomicBoolean();
    run(context -> {
      ActiveWorkspace.requireCurrent(context, current.binding);
      enabled.set(current.binding.automaticMarkdownEnabled(context));
      return current;
    }, false, ready -> {
      boolean wasEnabled = enabled.get();
      new PaletteAlertDialogBuilder(requireContext()).setTitle(R.string.es_md_auto)
          .setMessage(wasEnabled ? R.string.es_md_auto_enabled : R.string.es_md_auto_disabled)
          .setNegativeButton(android.R.string.cancel, null)
          .setPositiveButton(wasEnabled ? R.string.es_md_auto_off : R.string.es_md_auto_on, (d,w) -> {
            if (!isAdded() || !isResumed() || busy || session != ready) return;
            run(context -> {
              if (ready.binding.automaticMarkdownEnabled(context) != wasEnabled)
                throw new java.io.IOException("Markdown automatic mode changed");
              if (!wasEnabled && !ready.binding.open(context).hasMarkdownVault())
                throw new java.io.IOException("Create Markdown vault first");
              ready.binding.setAutomaticMarkdownEnabled(context, !wasEnabled);
              return ready;
            }, false, updated -> {
              app.organicmaps.workspace.WorkspaceForegroundSync.requestSoon();
              message(wasEnabled ? R.string.es_md_auto_disabled_short : R.string.es_md_auto_enabled_short);
            });
          }).show();
    });
  }

  private void markdownOverview()
  {
    WorkspaceSession current = session;
    if (current == null || busy || !isResumed()) return;
    var result = new java.util.concurrent.atomic.AtomicReference<WorkspaceSession.MarkdownVaultOverview>();
    run(context -> { result.set(current.markdownVaultOverview(context)); return current; }, false, ready -> {
      var overview = result.get();
      if (overview == null) return;
      if (!overview.exists)
      {
        new PaletteAlertDialogBuilder(requireContext()).setTitle(R.string.es_ws_markdown)
            .setMessage(R.string.es_md_setup_confirm)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.es_md_setup, (d,w) -> run(context -> {
              ready.setupMarkdownVault(context);
              return ready;
            }, false, unused -> markdownOverview())).show();
        return;
      }
      var rows = new ArrayList<>(overview.rows);
      // Sorting must not normalize or copy an entire untitled Markdown
      // body repeatedly on the main thread.
      rows.sort(java.util.Comparator
          .comparing((WorkspaceSession.MarkdownVaultRow r) -> r.display == null ? "" : r.display.folder,
              String.CASE_INSENSITIVE_ORDER)
          .thenComparing(r -> r.display == null ? "" : r.display.title, String.CASE_INSENSITIVE_ORDER));
      markdownPage(ready, overview, rows, 0);
    });
  }

  private int markdownState(WorkspaceSession.MarkdownVaultRow row)
  {
    if (row.journal.conflict && row.provenance.conflict) return R.string.es_md_joint_conflict;
    if (row.journal.conflict) return R.string.es_md_journal_conflict;
    if (row.provenance.conflict) return R.string.es_md_provenance_conflict;
    if (row.journal.pending) return R.string.es_md_pending;
    return switch (row.file.action)
    {
      case UNCHANGED -> R.string.es_md_unchanged;
      case EXTERNAL_CHANGE -> R.string.es_md_external_change;
      case SHARED_CHANGE -> R.string.es_md_shared_change;
      case CONVERGED -> R.string.es_md_converged;
      case CONFLICT -> R.string.es_md_conflict;
      case MISSING -> R.string.es_md_missing;
      case UNTRACKED -> R.string.es_md_untracked;
      case DUPLICATE -> R.string.es_md_duplicate;
      case SHARED_DELETED -> R.string.es_md_shared_deleted;
      case NEW_SHARED -> R.string.es_md_new_shared;
      case RESERVED -> R.string.es_md_reserved;
      case RECOVERABLE -> R.string.es_md_recoverable;
      case RETIRED -> R.string.es_md_retired;
    };
  }

  private void markdownPage(WorkspaceSession current, WorkspaceSession.MarkdownVaultOverview overview,
      List<WorkspaceSession.MarkdownVaultRow> rows, int start)
  {
    if (!isAdded() || !isResumed() || busy || session != current) return;
    final int end = Math.min(rows.size(), start + 50);
    List<CharSequence> labels = new ArrayList<>();
    for (int i = start; i < end; i++)
    {
      var row = rows.get(i);
      labels.add((i + 1) + ". " + noteDisplayLabel(row.display) + "\n" + getString(markdownState(row)));
    }
    String title = getString(R.string.es_md_overview, rows.size(), overview.unmanaged);
    var dialog = new PaletteAlertDialogBuilder(requireContext()).setTitle(title)
        .setNegativeButton(android.R.string.cancel, null);
    if (rows.isEmpty()) dialog.setMessage(R.string.es_md_empty);
    else dialog.setItems(labels.toArray(new CharSequence[0]), (d,w) -> markdownRow(current, rows.get(start + w)));
    if (start > 0) dialog.setNeutralButton(R.string.es_md_previous, (d,w) ->
        markdownPage(current, overview, rows, Math.max(0, start - 50)));
    if (end < rows.size()) dialog.setPositiveButton(R.string.es_md_next, (d,w) ->
        markdownPage(current, overview, rows, end));
    dialog.show();
  }

  @FunctionalInterface
  private interface MarkdownWork { void execute(Context context) throws Exception; }
  @FunctionalInterface
  private interface MarkdownReviewTask { List<MarkdownChoice> execute(Context context) throws Exception; }

  private static final class MarkdownChoice
  {
    final int action;
    final WorkspaceNote before, after;
    final MarkdownWork work;
    MarkdownChoice(int action, WorkspaceNote before, WorkspaceNote after, MarkdownWork work)
    {
      this.action = action;
      this.before = before;
      this.after = after;
      this.work = work;
    }
  }

  private void reviewMarkdown(WorkspaceSession current, MarkdownReviewTask task)
  {
    if (!isAdded() || !isResumed() || busy || session != current) return;
    var result = new java.util.concurrent.atomic.AtomicReference<List<MarkdownChoice>>();
    run(context -> { result.set(task.execute(context)); return current; }, false, ready -> {
      var choices = result.get();
      if (choices == null || choices.isEmpty()) { message(R.string.es_md_blocked); return; }
      if (choices.size() == 1) { confirmMarkdown(ready, choices.get(0)); return; }
      CharSequence[] labels = new CharSequence[choices.size()];
      for (int i = 0; i < choices.size(); i++) labels[i] = getString(choices.get(i).action);
      new PaletteAlertDialogBuilder(requireContext()).setTitle(R.string.es_md_review)
          .setItems(labels, (d,w) -> confirmMarkdown(ready, choices.get(w)))
          .setNegativeButton(android.R.string.cancel, null).show();
    });
  }

  private void confirmMarkdown(WorkspaceSession current, MarkdownChoice choice)
  {
    if (!isAdded() || !isResumed() || busy || session != current) return;
    android.widget.ScrollView scroll = new android.widget.ScrollView(requireContext());
    android.widget.TextView text = new android.widget.TextView(requireContext());
    text.setTextIsSelectable(true);
    int pad = (int) (16 * getResources().getDisplayMetrics().density);
    text.setPadding(pad, pad, pad, pad);
    StringBuilder body = new StringBuilder(getString(R.string.es_md_action_confirm));
    if (choice.before != null && choice.after != null &&
        !choice.before.folder.equals(choice.after.folder))
      body.append("\n\n").append(getString(R.string.es_md_move_warning));
    if (choice.action == R.string.es_md_cancel_operation)
      body.append("\n\n").append(getString(R.string.es_md_cancel_warning));
    if (choice.before != null) body.append("\n\n").append(getString(R.string.es_md_before))
        .append("\n").append(noteDisplayLabel(choice.before)).append("\n\n").append(choice.before.text);
    if (choice.after != null) body.append("\n\n").append(getString(R.string.es_md_after))
        .append("\n").append(noteDisplayLabel(choice.after)).append("\n\n").append(choice.after.text);
    text.setText(body.toString());
    scroll.addView(text);
    new PaletteAlertDialogBuilder(requireContext()).setTitle(choice.action).setView(scroll)
        .setNegativeButton(android.R.string.cancel, null)
        .setPositiveButton(android.R.string.ok, (d,w) -> {
          if (session != current || busy || !isResumed()) return;
          run(context -> { choice.work.execute(context); return current; }, false, ready -> {
            app.organicmaps.workspace.WorkspaceForegroundSync.requestSoon();
            markdownOverview();
          });
        }).show();
  }

  private void markdownRow(WorkspaceSession current, WorkspaceSession.MarkdownVaultRow row)
  {
    if (!isAdded() || !isResumed() || busy || session != current) return;
    var file = row.file;
    var head = file.head;
    var target = file.id;
    var actual = file.files.size() == 1 ? file.files.get(0).note : null;
    if (row.journal.conflict || row.provenance.conflict)
    {
      reviewMarkdownJournals(current, target);
      return;
    }
    if (row.journal.pending)
    {
      reviewMarkdown(current, context -> pendingMarkdownChoices(context, current, row));
      return;
    }
    String revision = head == null ? null : head.id();
    switch (file.action)
    {
      case NEW_SHARED:
        confirmMarkdown(current, new MarkdownChoice(R.string.es_md_create, null, row.current,
            context -> current.projectNewMarkdown(context, target, revision)));
        break;
      case RECOVERABLE:
        confirmMarkdown(current, new MarkdownChoice(R.string.es_md_acknowledge, actual, null,
            context -> current.recoverFirstMarkdown(context, target, revision)));
        break;
      case CONVERGED:
        confirmMarkdown(current, new MarkdownChoice(R.string.es_md_acknowledge, actual, null,
            context -> current.acknowledgeConvergedMarkdown(context, target, revision)));
        break;
      case EXTERNAL_CHANGE:
        if (actual == null || revision == null) { message(R.string.es_md_blocked); break; }
        var entry = file.files.get(0);
        // Prefer preserving both branches when a divergent saved local
        // edit already exists. The ordinary publication still verifies
        // its exact checkpoint and file hash if no conflict plan applies.
        reviewMarkdown(current, context -> {
          try
          {
            var plan = current.previewMarkdownConflict(context, target);
            if (!entry.path().equals(plan.path) || !entry.hash.equals(plan.hash))
              throw new java.io.IOException("External Markdown review changed");
            return List.of(new MarkdownChoice(R.string.es_md_preserve, row.current, plan.external,
                c -> current.preserveMarkdownConflict(c, target, plan.reviewId)));
          }
          catch (java.io.IOException ignored)
          {
            return List.of(new MarkdownChoice(R.string.es_md_publish, row.current, actual,
                c -> current.publishExternalMarkdown(c, target, revision, entry.path(), entry.hash)));
          }
        });
        break;
      case SHARED_CHANGE:
        if (actual == null || row.current == null) { message(R.string.es_md_blocked); break; }
        reviewMarkdown(current, context -> {
          if (!actual.title.equals(row.current.title) || !actual.folder.equals(row.current.folder))
          {
            var plan = current.previewMarkdownMove(context, target, revision);
            return List.of(new MarkdownChoice(R.string.es_md_move, plan.previous, plan.desired,
                c -> current.moveMarkdown(c, target, revision, plan.reviewId)));
          }
          var plan = current.previewMarkdownBodyUpdate(context, target, revision);
          return List.of(new MarkdownChoice(R.string.es_md_update, plan.previous, plan.desired,
              c -> current.replaceMarkdownBody(c, target, revision, plan.reviewId)));
        });
        break;
      case MISSING: case RESERVED:
        if (row.current == null || !row.provenance.verified || !revision.equals(row.provenance.head))
        { message(R.string.es_md_blocked); break; }
        reviewMarkdown(current, context -> {
          var plan = current.previewMissingMarkdown(context, target, revision);
          return List.of(new MarkdownChoice(R.string.es_md_restore, null, plan.note,
              c -> current.restoreMissingMarkdown(c, target, revision, plan.reviewId)));
        });
        break;
      case SHARED_DELETED:
        reviewMarkdown(current, context -> {
          var plan = current.previewMarkdownDeletion(context, target, revision);
          return List.of(new MarkdownChoice(R.string.es_md_delete, plan.previous, null,
              c -> current.deleteMarkdown(c, target, revision, plan.reviewId)));
        });
        break;
      case CONFLICT:
        reviewMarkdown(current, context -> {
          var plan = current.previewMarkdownConflict(context, target);
          return List.of(new MarkdownChoice(R.string.es_md_preserve, row.current, plan.external,
              c -> current.preserveMarkdownConflict(c, target, plan.reviewId)));
        });
        break;
      case UNCHANGED: case RETIRED:
        new PaletteAlertDialogBuilder(requireContext()).setTitle(noteDisplayLabel(row.display))
            .setMessage(markdownState(row)).setPositiveButton(android.R.string.ok, null).show();
        break;
      default: message(R.string.es_md_blocked);
    }
  }

  private void reviewMarkdownJournals(WorkspaceSession current, UUID target)
  {
    if (!isAdded() || !isResumed() || busy || session != current) return;
    var result = new java.util.concurrent.atomic.AtomicReference<WorkspaceSession.MarkdownJournalReview>();
    run(context -> {
      try { result.set(current.reviewMarkdownJournals(context, target)); }
      catch (java.io.IOException blocked) { /* No verified choice; no writes. */ }
      return current;
    }, false, ready -> {
      var review = result.get();
      if (review == null) { message(R.string.es_md_journal_blocked); return; }
      confirmMarkdownJournals(ready, review);
    });
  }

  private void confirmMarkdownJournals(WorkspaceSession current, WorkspaceSession.MarkdownJournalReview review)
  {
    if (!isAdded() || !isResumed() || busy || session != current) return;
    int title = switch (review.kind)
    {
      case PROVENANCE -> R.string.es_md_settle_provenance;
      case TERMINAL -> R.string.es_md_settle_terminal;
      case PENDING -> R.string.es_md_settle_pending;
      case JOINT_TERMINAL -> R.string.es_md_settle_joint_terminal;
      case JOINT_PENDING -> R.string.es_md_settle_joint_pending;
      case DELETE_FINISH -> R.string.es_md_settle_delete_finish;
      case DELETE_CANCEL -> R.string.es_md_settle_delete_cancel;
    };
    StringBuilder body = new StringBuilder(getString(R.string.es_md_journal_confirm));
    body.append("\n\n").append(getString(R.string.es_md_journal_branches,
        review.versionBranches, review.operationBranches));
    if (review.inspectedArtifacts > 0)
      body.append("\n").append(getString(R.string.es_md_journal_artifacts,
          review.inspectedArtifacts, review.stages, review.backups));
    else body.append("\n").append(getString(R.string.es_md_journal_no_artifacts));
    if (review.kind == WorkspaceSession.MarkdownJournalReview.Kind.DELETE_CANCEL)
      body.append("\n\n").append(getString(R.string.es_md_cancel_warning));
    if (review.materialized != null)
    {
      body.append("\n\n").append(getString(review.kind ==
          WorkspaceSession.MarkdownJournalReview.Kind.DELETE_FINISH ?
          R.string.es_md_journal_backup_content : R.string.es_md_journal_file_content));
      body.append("\n").append(noteDisplayLabel(review.materialized))
          .append("\n\n").append(review.materialized.text);
    }
    android.widget.ScrollView scroll = new android.widget.ScrollView(requireContext());
    android.widget.TextView text = new android.widget.TextView(requireContext());
    int pad = (int) (16 * getResources().getDisplayMetrics().density);
    text.setPadding(pad, pad, pad, pad);
    text.setTextIsSelectable(true);
    text.setText(body.toString());
    scroll.addView(text);
    new PaletteAlertDialogBuilder(requireContext()).setTitle(title).setView(scroll)
        .setNegativeButton(android.R.string.cancel, null)
        .setPositiveButton(android.R.string.ok, (d,w) -> {
          if (!isAdded() || !isResumed() || busy || session != current) return;
          run(context -> {
            current.applyMarkdownJournalReview(context, review);
            return current;
          }, false, ready -> {
            app.organicmaps.workspace.WorkspaceForegroundSync.requestSoon();
            markdownOverview();
          });
        }).show();
  }

  private static int recoveryAction(WorkspaceMarkdownUpdate.RecoveryAction action)
  {
    return switch (action)
    {
      case RESUME -> R.string.es_md_resume;
      case CANCEL -> R.string.es_md_cancel_operation;
      case FINISH -> R.string.es_md_finish;
    };
  }

  private List<MarkdownChoice> pendingMarkdownChoices(Context context, WorkspaceSession current,
      WorkspaceSession.MarkdownVaultRow row) throws Exception
  {
    var state = row.journal;
    var target = row.file.id;
    var intent = state.record.id();
    var head = state.head;
    List<MarkdownChoice> choices = new ArrayList<>();
    if (state.deleting)
    {
      var review = current.previewMarkdownDeletionRecovery(context, target, head, intent);
      if (review.phase == WorkspaceMarkdownDelete.Phase.ORIGINAL)
      {
        choices.add(new MarkdownChoice(R.string.es_md_resume, review.plan.previous, null,
            c -> current.recoverMarkdownDeletion(c, target, head, intent, review.reviewId, false)));
        choices.add(new MarkdownChoice(R.string.es_md_cancel_operation, review.plan.previous, review.plan.previous,
            c -> current.recoverMarkdownDeletion(c, target, head, intent, review.reviewId, true)));
      }
      else if (review.phase == WorkspaceMarkdownDelete.Phase.RETIRED)
        choices.add(new MarkdownChoice(R.string.es_md_finish, review.plan.previous, null,
            c -> current.recoverMarkdownDeletion(c, target, head, intent, review.reviewId, false)));
    }
    else if (state.restoring)
    {
      var review = current.previewMarkdownRestoreRecovery(context, target, head, intent);
      if (WorkspaceMarkdownRestore.canResume(review.phase))
        choices.add(new MarkdownChoice(review.phase == WorkspaceMarkdownRestore.Phase.RESTORED ?
            R.string.es_md_finish : R.string.es_md_resume, null, review.plan.note,
            c -> current.recoverMissingMarkdown(c, target, head, intent, review.reviewId)));
      if (WorkspaceMarkdownRestore.canCancel(review.phase))
        choices.add(new MarkdownChoice(R.string.es_md_cancel_operation, null, null,
            c -> current.cancelMissingMarkdownRestore(c, target, head, intent, review.reviewId)));
    }
    else if (state.moving)
    {
      var review = current.previewMarkdownMoveRecovery(context, target, head, intent);
      for (var action : WorkspaceMarkdownUpdate.RecoveryAction.values())
        if (review.actions().contains(action))
          choices.add(new MarkdownChoice(recoveryAction(action), review.plan.previous,
              action == WorkspaceMarkdownUpdate.RecoveryAction.CANCEL ? review.plan.previous : review.plan.desired,
              c -> current.recoverMarkdownMove(c, target, head, intent, review.reviewId, action)));
    }
    else
    {
      var review = current.previewMarkdownBodyRecovery(context, target, intent);
      for (var action : WorkspaceMarkdownUpdate.RecoveryAction.values())
        if (review.actions().contains(action))
          choices.add(new MarkdownChoice(recoveryAction(action), review.plan.previous,
              action == WorkspaceMarkdownUpdate.RecoveryAction.CANCEL ? review.plan.previous : review.plan.desired,
              c -> current.recoverMarkdownBodyUpdate(c, target, intent, review.reviewId, action)));
    }
    return choices;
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
    String summary=noteStatus == null ?
        getString(R.string.es_ws_note_auto_wait) : noteStatus.failed ?
        getString(R.string.es_ws_note_auto_error) : noteStatus.deferred ?
        getString(R.string.es_ws_note_auto_deferred) :
        getString(R.string.es_ws_note_auto_conflicts, noteStatus.conflicts);
    var images=WorkspaceNoteSyncStatus.getImages(binding);
    if(images!=null)
    {
      if(images.failed) summary+="\n"+getString(R.string.es_ws_image_sync_failed);
      else if(images.batch!=null)
      {
        var batch=images.batch;
        summary+="\n"+getString(R.string.es_ws_image_sync_batch,batch.inspected(),
            batch.uploaded(),batch.downloaded(),batch.missing());
        if(batch.more()) summary+="\n"+getString(R.string.es_ws_image_sync_more);
      }
    }
    getPreference("es_ws_sync_notes").setSummary(summary);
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
    getPreference("es_ws_markdown").setEnabled(ready);
    getPreference("es_md_auto").setEnabled(ready);
    renderNoteStatus();
    getPreference("es_ws_name").setSummary(session == null ? "" : session.device.name());
    getPreference("es_ws_restore_known").setEnabled(enabled && session != null && !session.missingKnown.isEmpty());
    PreferenceCategory devices = getPreference("es_ws_devices");
    PreferenceCategory resources = getPreference("es_ws_resources");
    PreferenceCategory unregistered = getPreference("es_ws_unregistered");
    if(!java.util.Objects.equals(displayedBinding,binding))
    {
      devicePage=resourcePage=unregisteredPage=0;
      displayedBinding=binding;
    }
    devices.removeAll();
    resources.removeAll();
    unregistered.removeAll();
    devices.setVisible(session!=null);
    resources.setVisible(session!=null);
    unregistered.setVisible(session!=null);
    if(session==null) return;
    final WorkspaceSession reviewed=session;
    java.text.Collator collator=java.text.Collator.getInstance();
    List<WorkspaceDeviceRecord.Entry> deviceRows=new ArrayList<>(reviewed.devices);
    deviceRows.sort(java.util.Comparator
        .comparing((WorkspaceDeviceRecord.Entry d)->!d.id.equals(reviewed.device.id()))
        .thenComparing(d->String.join(" / ",d.names),collator)
        .thenComparing(d->d.id.toString()));
    devicePage=page(devices,R.string.es_ws_devices,deviceRows,devicePage,enabled,
        n->devicePage=n,entry->{
      Preference row=new Preference(requireContext());
      row.setPersistent(false);
      String name=String.join(" / ",entry.names);
      row.setTitle(name.isEmpty()?entry.id.toString():name);
      boolean self=entry.id.equals(reviewed.device.id());
      boolean conflict=entry.state==app.organicmaps.workspace.WorkspaceHistory.State.CONFLICT;
      String status=self?getString(R.string.es_ws_this_device):"";
      if(conflict) status+=(status.isEmpty()?"":"\n")+getString(R.string.es_ws_conflict);
      row.setSummary(status.isEmpty()?getString(R.string.es_ui_ws_device_details):status);
      row.setEnabled(enabled);
      String details=entry.id+(status.isEmpty()?"":"\n"+status);
      row.setOnPreferenceClickListener(pref->{
        if(isResumed() && session==reviewed && !busy)
          new PaletteAlertDialogBuilder(requireContext()).setTitle(row.getTitle())
              .setMessage(details).setPositiveButton(android.R.string.ok,null).show();
        return true;
      });
      devices.addPreference(row);
    });
    Set<UUID> registered=new HashSet<>();
    List<ResourceInventory.Entry> resourceRows=new ArrayList<>(reviewed.inventory.entries());
    java.util.Map<UUID,String> titles=new java.util.HashMap<>();
    for(ResourceInventory.Entry entry:resourceRows)
    {
      registered.add(entry.key.id());
      titles.put(entry.key.id(),MapResourceAdapter.supports(entry.key)?
          resourceTitle(entry.key.resource):entry.key.resource);
    }
    resourceRows.sort(java.util.Comparator
        .comparing((ResourceInventory.Entry entry)->titles.get(entry.key.id()),collator)
        .thenComparing(entry->entry.key.id().toString()));
    resourcePage=page(resources,R.string.es_ws_resources,resourceRows,resourcePage,enabled,
        n->resourcePage=n,entry->{
      Preference row=new Preference(requireContext());
      row.setPersistent(false);
      row.setTitle(titles.get(entry.key.id()));
      row.setSummary(localText(entry)+"\n"+scopeText(reviewed,entry)+removalText(reviewed,entry));
      row.setEnabled(ready);
      row.setOnPreferenceClickListener(pref->{
        if(isResumed() && session==reviewed && !busy) actions(entry);
        return true;
      });
      resources.addPreference(row);
    });
    List<String> installed=new ArrayList<>();
    MapManager.nativeListWorkspaceInstalledMaps(installed);
    List<ResourceIntent.Key> localRows=new ArrayList<>();
    java.util.Map<UUID,String> localTitles=new java.util.HashMap<>();
    for(String id:installed)
    {
      ResourceIntent.Key key;
      try { key=new ResourceIntent.Key(MapResourceAdapter.PROVIDER,MapResourceAdapter.TYPE,id); }
      catch(IllegalArgumentException ex) { continue; }
      if(registered.contains(key.id())) continue;
      localRows.add(key);
      localTitles.put(key.id(),resourceTitle(id));
    }
    localRows.sort(java.util.Comparator
        .comparing((ResourceIntent.Key key)->localTitles.get(key.id()),collator)
        .thenComparing(key->key.id().toString()));
    unregisteredPage=page(unregistered,R.string.es_ws_unregistered,localRows,unregisteredPage,enabled,
        n->unregisteredPage=n,key->{
      Preference row=new Preference(requireContext());
      row.setPersistent(false);
      row.setTitle(localTitles.get(key.id()));
      row.setSummary(R.string.es_ws_unregistered_summary);
      row.setEnabled(ready);
      row.setOnPreferenceClickListener(pref->{
        if(isResumed() && session==reviewed && !busy) adopt(key);
        return true;
      });
      unregistered.addPreference(row);
    });
  }

  /** Bound only the visible preference rows, not the underlying workspace inventory. */
  private <T> int page(PreferenceCategory category,int title,List<T> rows,int requested,
      boolean enabled,java.util.function.IntConsumer select,Consumer<T> add)
  {
    category.setTitle(getString(R.string.es_ui_ws_count,getString(title),rows.size()));
    category.setVisible(!rows.isEmpty());
    if(rows.isEmpty()) return 0;
    int start=Math.max(0,Math.min(requested,((rows.size()-1)/PAGE_SIZE)*PAGE_SIZE));
    int end=Math.min(rows.size(),start+PAGE_SIZE);
    if(start>0) pageAction(category,R.string.es_md_previous,enabled,()->select.accept(start-PAGE_SIZE));
    for(int i=start;i<end;i++) add.accept(rows.get(i));
    if(rows.size()>PAGE_SIZE)
    {
      Preference position=new Preference(requireContext());
      position.setPersistent(false);
      position.setSelectable(false);
      position.setTitle(getString(R.string.es_ui_ws_page,start+1,end,rows.size()));
      category.addPreference(position);
    }
    if(end<rows.size()) pageAction(category,R.string.es_md_next,enabled,()->select.accept(end));
    return start;
  }

  private void pageAction(PreferenceCategory category,int title,boolean enabled,Runnable select)
  {
    Preference row=new Preference(requireContext());
    row.setPersistent(false);
    row.setTitle(title);
    row.setEnabled(enabled);
    row.setOnPreferenceClickListener(pref->{
      if(isResumed() && !busy && !pickerPending) { select.run(); render(); }
      return true;
    });
    category.addPreference(row);
  }

  private boolean currentResourceReview(WorkspaceSession reviewed)
  {
    return isResumed() && getView()!=null && !busy && !pickerPending &&
        reviewed!=null && session==reviewed && reviewed.binding.equals(binding) &&
        reviewed.inventory.complete();
  }

  private static String resourceTitle(String id)
  {
    String name=MapManager.nativeGetName(id);
    return name==null || name.isEmpty()?id:name;
  }

  private void adopt(ResourceIntent.Key key)
  {
    WorkspaceSession current = session;
    if (!currentResourceReview(current) || !MapResourceAdapter.supports(key) ||
        !MapManager.nativeCanDeleteWorkspaceMap(key.resource)) return;
    CharSequence[] labels = {getString(R.string.es_ws_sync_all), getString(R.string.es_ws_sync_here)};
    new PaletteAlertDialogBuilder(requireContext()).setTitle(resourceTitle(key.resource))
        .setItems(labels, (d,w) -> {
          if (currentResourceReview(current) && MapResourceAdapter.supports(key) &&
              MapManager.nativeCanDeleteWorkspaceMap(key.resource))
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
    if (!currentResourceReview(current)) return;
    if (entry.evaluation.canMergeAdditions())
    {
      new PaletteAlertDialogBuilder(requireContext()).setMessage(R.string.es_ws_merge_confirm)
          .setNegativeButton(android.R.string.cancel, null)
          .setPositiveButton(android.R.string.ok, (d,w) -> {
            if(currentResourceReview(current)) run(context -> current.mergeAdditions(context, entry), false);
          }).show();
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
    new PaletteAlertDialogBuilder(requireContext()).setTitle(resourceTitle(entry.key.resource))
        .setItems(labels.toArray(new CharSequence[0]), (d,w) -> {
          if(currentResourceReview(current)) choices.get(w).run();
        }).show();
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
          if (!currentResourceReview(current)) return;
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
        .setPositiveButton(android.R.string.ok, (d,w) -> {
          if(currentResourceReview(current)) run(context -> current.remove(context, entry, mode, selected), false);
        }).show();
  }

  private void confirmLocalRemoval(WorkspaceSession current, ResourceInventory.Entry entry, String directive)
  {
    new PaletteAlertDialogBuilder(requireContext()).setTitle(resourceTitle(entry.key.resource))
        .setMessage(R.string.es_ws_apply_removal_confirm)
        .setNegativeButton(android.R.string.cancel, null)
        .setPositiveButton(android.R.string.ok, (d,w) -> {
          if(!currentResourceReview(current)) return;
          run(context -> current.reviewRemoval(context, entry, directive), false, fresh -> {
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
            });
        }).show();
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
