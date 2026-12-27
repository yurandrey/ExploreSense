package app.organicmaps.workspace;

import android.content.Context;
import java.io.IOException;
import java.util.List;
import java.util.Set;
import java.util.HashSet;
import java.util.UUID;

/** Storage-thread operations for the selected workspace. No native map calls. */
public final class WorkspaceSession
{
  public final ActiveWorkspace binding;
  public final UUID ownershipEpoch;
  public final WorkspaceDeviceIdentity device;
  public final ResourceInventory inventory;
  public final List<WorkspaceDeviceRecord.Entry> devices;
  public final Set<String> missingKnown;
  private final WorkspaceNoteSync.Entry incomingRemoval;
  private final String removalBaseline;

  private WorkspaceSession(ActiveWorkspace binding, WorkspaceDeviceIdentity device,
                           WorkspaceReplica.Snapshot snapshot, UUID ownershipEpoch) throws IOException
  {
    this(binding, device, snapshot, ownershipEpoch, null, null);
  }

  private WorkspaceSession(ActiveWorkspace binding, WorkspaceDeviceIdentity device,
      WorkspaceReplica.Snapshot snapshot, UUID ownershipEpoch,
      WorkspaceNoteSync.Entry incomingRemoval, String removalBaseline) throws IOException
  {
    this.incomingRemoval = incomingRemoval;
    this.removalBaseline = removalBaseline;
    this.binding = binding;
    this.ownershipEpoch = ownershipEpoch;
    this.device = device;
    inventory = new ResourceInventory(snapshot);
    devices = WorkspaceDeviceRecord.entries(snapshot);
    missingKnown = snapshot.missingFromShared();
  }

  public static WorkspaceSession load(Context context, ActiveWorkspace binding, String initialName) throws IOException
  {
    UUID epoch = ActiveWorkspace.ownershipEpoch(context, binding);
    SafWorkspace workspace = binding.open(context);
    WorkspaceReplica replica = workspace.replica();
    WorkspaceDeviceIdentity device = workspace.device(initialName);
    WorkspaceReplica.Snapshot snapshot = replica.refresh();
    if (snapshot.sharedComplete())
    {
      WorkspaceRevision registration = WorkspaceDeviceRecord.registration(snapshot, device.id(), device.name());
      if (registration != null)
      {
        replica.publish(registration);
        snapshot = replica.refresh();
      }
    }
    if (!epoch.equals(ActiveWorkspace.ownershipEpoch(context, binding)))
      throw new IOException("Workspace reconnected during scan");
    return new WorkspaceSession(binding, device, snapshot, epoch);
  }

  /** Prepare initial note publication from a consistent local snapshot. */
  public WorkspaceNoteSeed.Plan previewNotes(Context context) throws IOException
  {
    ActiveWorkspace.requireCurrent(context, binding);
    WorkspaceReplica replica = binding.open(context).replica();
    WorkspaceReplica.Snapshot fresh = replica.refresh();
    requireRegistered(fresh);
    return WorkspaceNoteSeed.prepare(fresh, device.id(),
        app.organicmaps.settings.NotesStore.workspaceNotes(context));
  }

  private void requireRegistered(WorkspaceReplica.Snapshot fresh) throws IOException
  {
    if (!fresh.sharedComplete()) throw new IOException("Workspace inventory incomplete");
    for (WorkspaceDeviceRecord.Entry record : WorkspaceDeviceRecord.entries(fresh))
      if (record.id.equals(device.id()) && record.state == WorkspaceHistory.State.LIVE) return;
    throw new IOException("Device not registered");
  }

  /** Exact reviewed local contents and remote heads must still match. No local
   * notes are changed. Publication may be partial, never silently rolled back. */
  public WorkspaceSession publishNotes(Context context, String reviewed) throws IOException
  {
    WorkspaceReplica replica = binding.open(context).replica();
    WorkspaceReplica.Snapshot fresh = replica.refresh();
    requireRegistered(fresh);
    WorkspaceNoteSeed.Plan plan = WorkspaceNoteSeed.prepare(fresh, device.id(),
        app.organicmaps.settings.NotesStore.workspaceNotes(context));
    if (!plan.reviewId.equals(reviewed)) throw new IOException("Notes changed since preview");
    for (WorkspaceRevision revision : plan.additions)
    {
      ActiveWorkspace.requireCurrent(context, binding);
      replica.publish(revision);
    }
    if (!WorkspaceNoteSeed.published(replica.refresh(), plan))
      throw new IOException("Note publication incomplete or concurrent change");
    return load(context, binding, device.name());
  }

  /** Only this workspace and its current continuous binding can authorize a
   * deletion. Evidence from a prior connection blocks unreviewed import of
   * the missing UUID but cannot authorize publication. */
  private java.util.Map<UUID, String> noteDeletionProofs(
      app.organicmaps.settings.NotesStore.WorkspaceSnapshot local)
  {
    java.util.Map<UUID, String> proofs = new java.util.TreeMap<>();
    for (var evidence : local.deletions)
      if (binding.id.equals(evidence.workspaceId))
        proofs.put(evidence.noteId, binding.epoch.equals(evidence.bindingEpoch) ? evidence.contentHash : "");
    return proofs;
  }

  /** Read-only review of an explicitly created/opened Markdown vault. */
  /** Read-only presentation snapshot. Storage IDs remain internal; callers
   * display the logical note metadata, never a managed filename. */
  public static final class MarkdownVaultRow
  {
    public final WorkspaceMarkdownInventory.Review file;
    public final WorkspaceMarkdownUpdateJournal.State journal;
    public final WorkspaceMarkdownProvenance.State provenance;
    public final WorkspaceNote display, current;

    private MarkdownVaultRow(WorkspaceMarkdownInventory.Review file,
        WorkspaceMarkdownUpdateJournal.State journal, WorkspaceMarkdownProvenance.State provenance,
        WorkspaceNote display, WorkspaceNote current)
    {
      this.file = file;
      this.journal = journal;
      this.provenance = provenance;
      this.display = display;
      this.current = current;
    }
  }

  public static final class MarkdownVaultOverview
  {
    public final boolean exists;
    public final int unmanaged;
    public final List<MarkdownVaultRow> rows;

    private MarkdownVaultOverview(boolean exists, int unmanaged, List<MarkdownVaultRow> rows)
    {
      this.exists = exists;
      this.unmanaged = unmanaged;
      this.rows = List.copyOf(rows);
    }
  }

  public MarkdownVaultOverview markdownVaultOverview(Context context) throws IOException
  {
    SafWorkspace workspace = binding.open(context);
    var snapshot = workspace.replica().refresh();
    requireRegistered(snapshot);
    if (!workspace.hasMarkdownVault())
    {
      ActiveWorkspace.requireCurrent(context, binding);
      return new MarkdownVaultOverview(false, 0, List.of());
    }
    var files = workspace.openMarkdownVault().scan();
    var baseline = new WorkspaceMarkdownCheckpoint(context, binding.id, device.id()).read();
    var rows = new java.util.ArrayList<MarkdownVaultRow>();
    for (var item : files.review(snapshot, baseline))
    {
      var journal = WorkspaceMarkdownUpdateJournal.inspect(snapshot, item.id);
      var provenance = WorkspaceMarkdownProvenance.inspect(snapshot, item.id);
      WorkspaceNote current = item.head != null && !item.head.deleted() ? WorkspaceNote.decode(item.head) : null;
      WorkspaceNote display = current;
      if (display == null && !item.files.isEmpty()) display = item.files.get(0).note;
      if (display == null)
      {
        // Use the last known live revision for a deleted/missing note label.
        // Never select a competing version as the canonical live note.
        String base = baseline.get(item.id);
        if (base == null) base = provenance.head;
        if (base != null)
          for (var revision : snapshot.revisionsFor(item.id, WorkspaceNote.KIND))
            if (!revision.deleted() && base.equals(revision.id())) { display = WorkspaceNote.decode(revision); break; }
      }
      rows.add(new MarkdownVaultRow(item, journal, provenance, display, current));
    }
    ActiveWorkspace.requireCurrent(context, binding);
    return new MarkdownVaultOverview(true, files.unmanaged.size(), rows);
  }

  /** Explicit setup; do not adopt any existing Markdown content. */
  public void setupMarkdownVault(Context context) throws IOException
  {
    SafWorkspace workspace = binding.open(context);
    requireRegistered(workspace.replica().refresh());
    ActiveWorkspace.requireCurrent(context, binding);
    if (workspace.hasMarkdownVault()) throw new IOException("Markdown vault already exists");
    workspace.createMarkdownVault();
    ActiveWorkspace.requireCurrent(context, binding);
  }

  public List<WorkspaceMarkdownInventory.Review> previewMarkdownVault(Context context) throws IOException
  {
    SafWorkspace workspace = binding.open(context);
    WorkspaceReplica replica = workspace.replica();
    WorkspaceMarkdownInventory files = workspace.openMarkdownVault().scan();
    WorkspaceReplica.Snapshot snapshot = replica.refresh();
    requireRegistered(snapshot);
    var checkpoint = new WorkspaceMarkdownCheckpoint(context, binding.id, device.id());
    var result = files.review(snapshot, checkpoint.read());
    ActiveWorkspace.requireCurrent(context, binding);
    return result;
  }

  private void requireProjectionSource(Context context, WorkspaceNote note, String head) throws IOException
  {
    ActiveWorkspace.requireCurrent(context, binding);
    if (app.organicmaps.settings.NotesStore.workspaceViewOpen())
      throw new IOException("Note view is open");
    var noteCheckpoint = new WorkspaceNoteCheckpoint(context, binding.id, device.id());
    if (!head.equals(noteCheckpoint.read().get(note.id)))
      throw new IOException("Local note is not acknowledged at the shared head");
    var local = app.organicmaps.settings.NotesStore.workspaceSnapshot(context);
    for (WorkspaceNote saved : local.notes)
      if (saved.id.equals(note.id) && java.util.Arrays.equals(saved.encode(), note.encode()))
        return;
    throw new IOException("Local note changed or missing");
  }

  /** Materialize a specifically reviewed, already synchronized live note.
   * Existing or previously projected files cannot be overwritten/recreated.
   * This operation is not yet invoked by automatic foreground reconciliation. */
  public void projectNewMarkdown(Context context, UUID target, String reviewedHead) throws IOException
  {
    SafWorkspace workspace = binding.open(context);
    WorkspaceReplica replica = workspace.replica();
    SafMarkdownVault vault = workspace.openMarkdownVault();
    var checkpoint = new WorkspaceMarkdownCheckpoint(context, binding.id, device.id());
    var baseline = checkpoint.read();
    var files = vault.scan();
    var fresh = replica.refresh();
    requireRegistered(fresh);
    WorkspaceMarkdownUpdateJournal.requireIdle(fresh, target);
    WorkspaceNote note = files.creationCandidate(fresh, baseline, target, reviewedHead);
    requireProjectionSource(context, note, reviewedHead);
    if (!checkpoint.read().equals(baseline) || !files.sameFiles(vault.scan()))
      throw new IOException("Markdown review changed");
    var before = replica.refresh();
    requireRegistered(before);
    WorkspaceMarkdownUpdateJournal.requireIdle(before, target);
    var reservation = WorkspaceMarkdownProvenance.reserve(before, files, baseline,
        device.id(), target, reviewedHead);
    requireProjectionSource(context, note, reviewedHead);
    // Persist the reservation in shared history BEFORE creating any file.
    // Once reserved, an absent document cannot be automatically recreated.
    replica.publish(reservation);
    var reserved = replica.refresh();
    requireRegistered(reserved);
    WorkspaceMarkdownUpdateJournal.requireIdle(reserved, target);
    var checked = files.creationCandidate(reserved, baseline, target, reviewedHead, reservation);
    requireProjectionSource(context, checked, reviewedHead);
    if (!checkpoint.read().equals(baseline)) throw new IOException("Markdown checkpoint changed");
    vault.createNew(checked, files);
    recoverFirstMarkdown(context, target, reviewedHead);
  }

  /** Complete or recover a previously reserved first projection by exact
   * equality only. Never creates, overwrites, renames or deletes a file.
   * May also establish an independent checkpoint on another device. */
  public void recoverFirstMarkdown(Context context, UUID target, String reviewedHead) throws IOException
  {
    recoverFirstMarkdown(context, target, reviewedHead, null);
  }

  private void recoverFirstMarkdown(Context context, UUID target, String reviewedHead,
      java.util.function.BooleanSupplier active) throws IOException
  {
    requireMarkdownActive(active);
    SafWorkspace workspace = binding.open(context);
    WorkspaceReplica replica = workspace.replica();
    SafMarkdownVault vault = workspace.openMarkdownVault();
    var checkpoint = new WorkspaceMarkdownCheckpoint(context, binding.id, device.id());
    var baseline = checkpoint.read();
    var files = vault.scan();
    var fresh = replica.refresh();
    requireRegistered(fresh);
    WorkspaceMarkdownUpdateJournal.requireIdle(fresh, target);
    var confirmation = WorkspaceMarkdownProvenance.confirm(fresh, files, baseline,
        device.id(), target, reviewedHead);
    WorkspaceNote note = WorkspaceNote.decode(fresh.history(target, WorkspaceNote.KIND).heads().get(0));
    requireProjectionSource(context, note, reviewedHead);
    if (!files.sameFiles(vault.scan()) || !checkpoint.read().equals(baseline))
      throw new IOException("Markdown recovery changed");
    var before = replica.refresh();
    requireRegistered(before);
    WorkspaceMarkdownUpdateJournal.requireIdle(before, target);
    var checked = WorkspaceMarkdownProvenance.confirm(before, files, baseline,
        device.id(), target, reviewedHead);
    if (confirmation != null && checked != null && !confirmation.id().equals(checked.id()))
      throw new IOException("Markdown confirmation changed");
    requireProjectionSource(context, note, reviewedHead);
    requireAutomaticMarkdownCandidate(context, before, files, baseline, target, reviewedHead,
        WorkspaceMarkdownInventory.Action.RECOVERABLE, active);
    requireMarkdownActive(active);
    if (checked != null) replica.publish(checked);
    var verified = replica.refresh();
    requireRegistered(verified);
    WorkspaceMarkdownUpdateJournal.requireIdle(verified, target);
    WorkspaceMarkdownProvenance.requireConfirmed(verified, target, reviewedHead);
    var verifiedFiles = vault.scan();
    if (!files.sameFiles(verifiedFiles)) throw new IOException("Markdown inventory changed");
    ActiveWorkspace.withCurrent(context, binding, () -> {
      requireProjectionSource(context, note, reviewedHead);
      requireMarkdownActive(active);
      checkpoint.acknowledge(baseline, java.util.Map.of(target, reviewedHead), verifiedFiles, verified);
    });
  }

  private WorkspaceMarkdownEdit.Plan prepareMarkdownEdit(Context context,
      WorkspaceReplica.Snapshot snapshot, WorkspaceMarkdownInventory files,
      java.util.Map<UUID, String> projected, UUID target, String reviewedHead,
      String reviewedPath, String reviewedHash) throws IOException
  {
    ActiveWorkspace.requireCurrent(context, binding);
    if (app.organicmaps.settings.NotesStore.workspaceViewOpen())
      throw new IOException("Note view is open");
    WorkspaceMarkdownUpdateJournal.requireIdle(snapshot, target);
    // A tracked external edit requires confirmed shared projection history.
    WorkspaceMarkdownProvenance.requireConfirmed(snapshot, target, reviewedHead);
    var notes = new WorkspaceNoteCheckpoint(context, binding.id, device.id());
    var local = app.organicmaps.settings.NotesStore.workspaceSnapshot(context);
    return WorkspaceMarkdownEdit.prepare(snapshot, files, projected, notes.read(),
        local.notes, device.id(), target, reviewedHead, reviewedPath, reviewedHash);
  }

  /** Publish one reviewed external edit without touching the mutable file
   * or overwriting local note content. Ordinary note reconciliation imports
   * the resulting revision, or reports a concurrent local edit as a conflict. */
  public void publishExternalMarkdown(Context context, UUID target, String reviewedHead,
      String reviewedPath, String reviewedHash) throws IOException
  {
    publishExternalMarkdown(context, target, reviewedHead, reviewedPath, reviewedHash, null);
  }

  private void publishExternalMarkdown(Context context, UUID target, String reviewedHead,
      String reviewedPath, String reviewedHash, java.util.function.BooleanSupplier active) throws IOException
  {
    requireMarkdownActive(active);
    SafWorkspace workspace = binding.open(context);
    WorkspaceReplica replica = workspace.replica();
    SafMarkdownVault vault = workspace.openMarkdownVault();
    var checkpoint = new WorkspaceMarkdownCheckpoint(context, binding.id, device.id());
    var baseline = checkpoint.read();
    var files = vault.scan();
    var fresh = replica.refresh();
    requireRegistered(fresh);
    var plan = prepareMarkdownEdit(context, fresh, files, baseline, target,
        reviewedHead, reviewedPath, reviewedHash);
    // Recheck the mutable file and shared history immediately before publication.
    var beforeFiles = vault.scan();
    if (!files.sameFiles(beforeFiles) || !checkpoint.read().equals(baseline))
      throw new IOException("Markdown review changed");
    var before = replica.refresh();
    requireRegistered(before);
    var checked = prepareMarkdownEdit(context, before, beforeFiles, baseline, target,
        reviewedHead, reviewedPath, reviewedHash);
    if (!plan.publication.id().equals(checked.publication.id()))
      throw new IOException("Markdown publication changed");
    requireAutomaticMarkdownCandidate(context, before, beforeFiles, baseline, target, reviewedHead,
        WorkspaceMarkdownInventory.Action.EXTERNAL_CHANGE, active);
    requireMarkdownActive(active);
    replica.publish(checked.publication);
    var verifiedHistory = replica.refresh();
    requireRegistered(verifiedHistory);
    var verifiedFiles = vault.scan();
    WorkspaceMarkdownEdit.verify(verifiedHistory, verifiedFiles, baseline, checked);
    var checkedHistory = recordMarkdownObservation(context, replica, vault, checkpoint,
        baseline, verifiedHistory, verifiedFiles, target, checked.publication.id(), null, active);
    WorkspaceMarkdownEdit.verify(checkedHistory, verifiedFiles, baseline, checked);
    ActiveWorkspace.withCurrent(context, binding, () -> {
      // Validate the local source against the prepublication state again.
      // No local catalog or ordinary note baseline is written here.
      var localCheck = prepareMarkdownEdit(context, before, beforeFiles, baseline, target,
          reviewedHead, reviewedPath, reviewedHash);
      if (!localCheck.publication.id().equals(checked.publication.id()))
        throw new IOException("Local Markdown source changed");
      requireMarkdownActive(active);
      checkpoint.acknowledge(baseline, java.util.Map.of(target, checked.publication.id()),
          verifiedFiles, checkedHistory);
    });
  }

  /** Record an exact observed file version in shared history before advancing
   * the device checkpoint. This is observation only, never a file write. */
  private WorkspaceReplica.Snapshot recordMarkdownObservation(Context context,
      WorkspaceReplica replica, SafMarkdownVault vault, WorkspaceMarkdownCheckpoint checkpoint,
      java.util.Map<UUID, String> baseline, WorkspaceReplica.Snapshot history,
      WorkspaceMarkdownInventory files, UUID target, String head, WorkspaceRevision intent) throws IOException
  {
    return recordMarkdownObservation(context, replica, vault, checkpoint, baseline, history,
        files, target, head, intent, null);
  }

  private WorkspaceReplica.Snapshot recordMarkdownObservation(Context context,
      WorkspaceReplica replica, SafMarkdownVault vault, WorkspaceMarkdownCheckpoint checkpoint,
      java.util.Map<UUID, String> baseline, WorkspaceReplica.Snapshot history,
      WorkspaceMarkdownInventory files, UUID target, String head, WorkspaceRevision intent,
      java.util.function.BooleanSupplier active) throws IOException
  {
    requireMarkdownActive(active);
    requireRegistered(history);
    requireMarkdownObservationJournal(history, target, baseline.get(target), head, intent);
    ActiveWorkspace.requireCurrent(context, binding);
    var planned = WorkspaceMarkdownProvenance.advance(history, files, baseline,
        device.id(), target, head);
    if (!checkpoint.read().equals(baseline) || !files.sameFiles(vault.scan()))
      throw new IOException("Markdown observation changed");
    var before = replica.refresh();
    requireRegistered(before);
    requireMarkdownObservationJournal(before, target, baseline.get(target), head, intent);
    var checked = WorkspaceMarkdownProvenance.advance(before, files, baseline,
        device.id(), target, head);
    if (planned != null && checked != null && !planned.id().equals(checked.id()))
      throw new IOException("Markdown observation history changed");
    ActiveWorkspace.requireCurrent(context, binding);
    requireMarkdownActive(active);
    if (checked != null) replica.publish(checked);
    var verified = replica.refresh();
    requireRegistered(verified);
    requireMarkdownObservationJournal(verified, target, baseline.get(target), head, intent);
    WorkspaceMarkdownProvenance.requireConfirmed(verified, target, head);
    if (!files.sameFiles(vault.scan())) throw new IOException("Observed Markdown file changed");
    files.acknowledgeExact(verified, baseline, java.util.Map.of(target, head));
    return verified;
  }

  private static void requireMarkdownObservationJournal(WorkspaceReplica.Snapshot snapshot,
      UUID target, String base, String head, WorkspaceRevision intent) throws IOException
  {
    if (intent == null) WorkspaceMarkdownUpdateJournal.requireIdle(snapshot, target);
    else if (WorkspaceMarkdownUpdateJournal.inspect(snapshot, target).moving)
      WorkspaceMarkdownUpdateJournal.requireMove(snapshot, target, intent, base, head);
    else WorkspaceMarkdownUpdateJournal.requirePending(snapshot, target, intent, base, head);
  }

  /** Recover an already projected edit after an interrupted checkpoint
   * commit or a convergent remote publication. Never adopt an untracked file. */
  public void acknowledgeConvergedMarkdown(Context context, UUID target, String reviewedHead)
      throws IOException
  {
    acknowledgeConvergedMarkdown(context, target, reviewedHead, null);
  }

  private void acknowledgeConvergedMarkdown(Context context, UUID target, String reviewedHead,
      java.util.function.BooleanSupplier active) throws IOException
  {
    requireMarkdownActive(active);
    SafWorkspace workspace = binding.open(context);
    WorkspaceReplica replica = workspace.replica();
    SafMarkdownVault vault = workspace.openMarkdownVault();
    var checkpoint = new WorkspaceMarkdownCheckpoint(context, binding.id, device.id());
    var baseline = checkpoint.read();
    if (!baseline.containsKey(target) || !WorkspaceRevision.validHash(reviewedHead))
      throw new IOException("Markdown projection not tracked");
    var files = vault.scan();
    var fresh = replica.refresh();
    requireRegistered(fresh);
    WorkspaceMarkdownUpdateJournal.requireIdle(fresh, target);
    WorkspaceNote note = null;
    for (var item : files.review(fresh, baseline))
      if (item.id.equals(target) && item.action == WorkspaceMarkdownInventory.Action.CONVERGED &&
          item.head != null && item.head.id().equals(reviewedHead))
        note = WorkspaceNote.decode(item.head);
    if (note == null) throw new IOException("Markdown convergence not verified");
    final WorkspaceNote source = note;
    if (!files.sameFiles(vault.scan())) throw new IOException("Markdown inventory changed");
    var verified = replica.refresh();
    requireRegistered(verified);
    requireProjectionSource(context, source, reviewedHead);
    WorkspaceMarkdownUpdateJournal.requireIdle(verified, target);
    requireAutomaticMarkdownCandidate(context, verified, files, baseline, target, reviewedHead,
        WorkspaceMarkdownInventory.Action.CONVERGED, active);
    var observed = recordMarkdownObservation(context, replica, vault, checkpoint,
        baseline, verified, files, target, reviewedHead, null, active);
    ActiveWorkspace.withCurrent(context, binding, () -> {
      requireProjectionSource(context, source, reviewedHead);
      requireMarkdownActive(active);
      checkpoint.acknowledge(baseline, java.util.Map.of(target, reviewedHead), files, observed);
    });
  }

  /** Read-only conflict preservation review. Does not publish or resolve. */
  public WorkspaceMarkdownConflict.Plan previewMarkdownConflict(Context context, UUID target)
      throws IOException
  {
    SafWorkspace workspace = binding.open(context);
    var snapshot = workspace.replica().refresh();
    requireRegistered(snapshot);
    var files = workspace.openMarkdownVault().scan();
    var projected = new WorkspaceMarkdownCheckpoint(context, binding.id, device.id()).read();
    var notes = new WorkspaceNoteCheckpoint(context, binding.id, device.id()).read();
    ActiveWorkspace.requireCurrent(context, binding);
    if (app.organicmaps.settings.NotesStore.workspaceViewOpen())
      throw new IOException("Note view is open");
    var local = app.organicmaps.settings.NotesStore.workspaceSnapshot(context);
    WorkspaceMarkdownUpdateJournal.requireIdle(snapshot, target);
    var plan = WorkspaceMarkdownConflict.prepare(snapshot, files, projected, notes,
        local.notes, device.id(), target);
    ActiveWorkspace.requireCurrent(context, binding);
    return plan;
  }

  /** Preserve exactly the reviewed branches, without changing either
   * mutable note store or checkpoint. A partial publication remains in
   * immutable history and must be reviewed again, not rolled back. */
  public void preserveMarkdownConflict(Context context, UUID target, String reviewed)
      throws IOException
  {
    var plan = previewMarkdownConflict(context, target);
    if (!plan.reviewId.equals(reviewed)) throw new IOException("Markdown conflict review changed");
    SafWorkspace workspace = binding.open(context);
    WorkspaceReplica replica = workspace.replica();
    SafMarkdownVault vault = workspace.openMarkdownVault();
    var projected = new WorkspaceMarkdownCheckpoint(context, binding.id, device.id());
    var notes = new WorkspaceNoteCheckpoint(context, binding.id, device.id());
    for (int i = 0; i <= plan.publications.size(); i++)
    {
      ActiveWorkspace.requireCurrent(context, binding);
      var snapshot = replica.refresh();
      requireRegistered(snapshot);
      WorkspaceMarkdownUpdateJournal.requireIdle(snapshot, target);
      WorkspaceMarkdownConflict.verifyProgress(snapshot, plan, i);
      var files = vault.scan();
      if (app.organicmaps.settings.NotesStore.workspaceViewOpen())
        throw new IOException("Note view is open");
      var local = app.organicmaps.settings.NotesStore.workspaceSnapshot(context);
      WorkspaceMarkdownConflict.verifySource(plan, files, projected.read(), notes.read(), local.notes);
      ActiveWorkspace.requireCurrent(context, binding);
      if (i < plan.publications.size())
      {
        snapshot.requireCapacity(plan.publications.subList(i, plan.publications.size()));
        replica.publish(plan.publications.get(i));
      }
    }
  }

  /** Read-only preview of an unchanged file whose shared body has advanced. */
  public WorkspaceMarkdownUpdate.Plan previewMarkdownBodyUpdate(Context context, UUID target,
      String reviewedHead) throws IOException
  {
    SafWorkspace workspace = binding.open(context);
    var files = workspace.openMarkdownVault().scan();
    var snapshot = workspace.replica().refresh();
    requireRegistered(snapshot);
    WorkspaceMarkdownUpdateJournal.requireIdle(snapshot, target);
    var baseline = new WorkspaceMarkdownCheckpoint(context, binding.id, device.id()).read();
    var plan = WorkspaceMarkdownUpdate.prepare(snapshot, files, baseline, target, reviewedHead);
    requireProjectionSource(context, plan.desired, reviewedHead);
    return plan;
  }

  /** Reviewed body-only replacement. Publish the shared intent before any
   * mutable file operation. Incomplete operations remain blocked, never
   * silently repeated. Retain the old document and immutable history. */
  public void replaceMarkdownBody(Context context, UUID target, String reviewedHead,
      String reviewed) throws IOException
  {
    replaceMarkdownBody(context, target, reviewedHead, reviewed, null);
  }

  /** Automatic mode uses the same staged replacement and journal as manual
   * review. Consent is checked immediately before the intent is published;
   * once published, finish this one transaction rather than strand the file
   * between backup and promotion when the foreground screen changes. */
  private void replaceMarkdownBody(Context context, UUID target, String reviewedHead,
      String reviewed, java.util.function.BooleanSupplier automatic) throws IOException
  {
    var plan = previewMarkdownBodyUpdate(context, target, reviewedHead);
    if (!plan.reviewId.equals(reviewed)) throw new IOException("Markdown update review changed");
    SafWorkspace workspace = binding.open(context);
    WorkspaceReplica replica = workspace.replica();
    SafMarkdownVault vault = workspace.openMarkdownVault();
    var checkpoint = new WorkspaceMarkdownCheckpoint(context, binding.id, device.id());
    var baseline = checkpoint.read();
    var files = vault.scan();
    if (!plan.before.sameFiles(files) || !plan.base.equals(baseline.get(target)))
      throw new IOException("Markdown update source changed");
    var snapshot = replica.refresh();
    requireRegistered(snapshot);
    if (automatic != null)
    {
      requireAutomaticMarkdownCandidate(context, snapshot, files, baseline, target,
          reviewedHead, WorkspaceMarkdownInventory.Action.SHARED_CHANGE, automatic);
      var checked = WorkspaceMarkdownUpdate.prepare(snapshot, files, baseline, target, reviewedHead);
      if (!checked.reviewId.equals(reviewed) || !plan.before.sameFiles(vault.scan()) ||
          !checkpoint.read().equals(baseline))
        throw new IOException("Automatic Markdown projection changed");
      plan = checked;
    }
    final WorkspaceMarkdownUpdate.Plan execution = plan;
    var intent = WorkspaceMarkdownUpdateJournal.begin(snapshot, execution, device.id());
    requireProjectionSource(context, execution.desired, execution.head);
    requireMarkdownActive(automatic);
    ActiveWorkspace.requireCurrent(context, binding);
    replica.publish(intent);
    vault.replaceBody(execution, intent, () -> {
      ActiveWorkspace.requireCurrent(context, binding);
      var fresh = replica.refresh();
      requireRegistered(fresh);
      WorkspaceMarkdownUpdateJournal.requirePending(fresh, target, intent, execution.base, execution.head);
      WorkspaceMarkdownUpdate.verifyHistory(fresh, execution);
      if (!checkpoint.read().equals(baseline)) throw new IOException("Markdown update checkpoint changed");
      requireProjectionSource(context, execution.desired, execution.head);
    });
    finishMarkdownBodyUpdate(context, target, intent.id());
  }

  private void replaceMarkdownBodyAutomatically(Context context, UUID target, String head,
      java.util.function.BooleanSupplier active) throws IOException
  {
    requireMarkdownActive(active);
    var plan = previewMarkdownBodyUpdate(context, target, head);
    replaceMarkdownBody(context, target, head, plan.reviewId, active);
  }

  /** Complete a promoted replacement after an interruption. Only observes
   * an exact new file and exact retained original; never retries a rename,
   * restores a missing document or writes a partial staging file. */
  public void finishMarkdownBodyUpdate(Context context, UUID target, String reviewedIntent)
      throws IOException
  {
    SafWorkspace workspace = binding.open(context);
    WorkspaceReplica replica = workspace.replica();
    SafMarkdownVault vault = workspace.openMarkdownVault();
    var checkpoint = new WorkspaceMarkdownCheckpoint(context, binding.id, device.id());
    var baseline = checkpoint.read();
    var files = vault.scan();
    var snapshot = replica.refresh();
    requireRegistered(snapshot);
    var plan = WorkspaceMarkdownUpdate.recoveryPlan(snapshot, files, baseline, target, reviewedIntent);
    var intent = WorkspaceMarkdownUpdateJournal.inspect(snapshot, target).record;
    requireProjectionSource(context, plan.desired, plan.head);
    var verifiedFiles = vault.verifyReplacement(plan, intent);
    var observed = recordMarkdownObservation(context, replica, vault, checkpoint,
        baseline, snapshot, verifiedFiles, target, plan.head, intent);
    WorkspaceMarkdownUpdateJournal.requirePending(observed, target, intent, plan.base, plan.head);
    var receipt = WorkspaceMarkdownUpdateJournal.complete(observed, verifiedFiles, baseline,
        target, intent, device.id());
    if (!verifiedFiles.sameFiles(vault.verifyReplacement(plan, intent)) ||
        !checkpoint.read().equals(baseline))
      throw new IOException("Markdown replacement changed before completion");
    requireProjectionSource(context, plan.desired, plan.head);
    replica.publish(receipt);
    var verified = replica.refresh();
    requireRegistered(verified);
    WorkspaceMarkdownUpdateJournal.requireIdle(verified, target);
    var state = WorkspaceMarkdownUpdateJournal.inspect(verified, target);
    if (state.record == null || state.cancelled || state.settled ||
        !verified.history(WorkspaceMarkdownUpdateJournal.objectId(target),
            WorkspaceMarkdownUpdateJournal.KIND).headIds().contains(receipt.id()))
      throw new IOException("Markdown replacement receipt changed");
    WorkspaceMarkdownProvenance.requireConfirmed(verified, target, plan.head);
    var finalFiles = vault.verifyReplacement(plan, intent);
    ActiveWorkspace.withCurrent(context, binding, () -> {
      requireProjectionSource(context, plan.desired, plan.head);
      checkpoint.acknowledge(baseline, java.util.Map.of(target, plan.head), finalFiles, verified);
    });
  }

  public static final class MarkdownRecoveryReview
  {
    public final WorkspaceMarkdownUpdate.Plan plan;
    public final WorkspaceRevision intent;
    public final WorkspaceMarkdownUpdate.Phase phase;
    public final String reviewId;

    private MarkdownRecoveryReview(WorkspaceMarkdownUpdate.Plan plan, WorkspaceRevision intent,
        WorkspaceMarkdownUpdate.Phase phase) throws IOException
    {
      this.plan = plan;
      this.intent = intent;
      this.phase = phase;
      reviewId = WorkspaceMarkdownUpdate.recoveryReview(plan, intent, phase);
    }

    public Set<WorkspaceMarkdownUpdate.RecoveryAction> actions()
    {
      return WorkspaceMarkdownUpdate.recoveryActions(phase);
    }
  }

  /** Read-only observation of a pending replacement and its artifacts. */
  public MarkdownRecoveryReview previewMarkdownBodyRecovery(Context context, UUID target,
      String reviewedIntent) throws IOException
  {
    SafWorkspace workspace = binding.open(context);
    var vault = workspace.openMarkdownVault();
    var files = vault.scan();
    var snapshot = workspace.replica().refresh();
    requireRegistered(snapshot);
    var baseline = new WorkspaceMarkdownCheckpoint(context, binding.id, device.id()).read();
    var plan = WorkspaceMarkdownUpdate.recoveryPlan(snapshot, files, baseline, target, reviewedIntent);
    var intent = WorkspaceMarkdownUpdateJournal.inspect(snapshot, target).record;
    var phase = vault.replacementPhase(plan, intent);
    if (phase != WorkspaceMarkdownUpdate.Phase.PROMOTED &&
        phase != WorkspaceMarkdownUpdate.Phase.AMBIGUOUS)
      WorkspaceMarkdownUpdate.verifyHistory(snapshot, plan);
    ActiveWorkspace.requireCurrent(context, binding);
    return new MarkdownRecoveryReview(plan, intent, phase);
  }

  /** An explicit review permits only the observed phase and selected action.
   * Incomplete/ambiguous artifacts are never overwritten or deleted. */
  public void recoverMarkdownBodyUpdate(Context context, UUID target, String reviewedIntent,
      String reviewed, WorkspaceMarkdownUpdate.RecoveryAction action) throws IOException
  {
    var review = previewMarkdownBodyRecovery(context, target, reviewedIntent);
    if (action == null || !review.reviewId.equals(reviewed) || !review.actions().contains(action))
      throw new IOException("Markdown recovery review changed");
    if (action == WorkspaceMarkdownUpdate.RecoveryAction.FINISH)
    {
      finishMarkdownBodyUpdate(context, target, reviewedIntent);
      return;
    }
    SafWorkspace workspace = binding.open(context);
    WorkspaceReplica replica = workspace.replica();
    SafMarkdownVault vault = workspace.openMarkdownVault();
    var checkpoint = new WorkspaceMarkdownCheckpoint(context, binding.id, device.id());
    var baseline = checkpoint.read();
    var plan = review.plan;
    var intent = review.intent;
    ActiveWorkspace.CheckedAction guard = () -> {
      ActiveWorkspace.requireCurrent(context, binding);
      var fresh = replica.refresh();
      requireRegistered(fresh);
      WorkspaceMarkdownUpdateJournal.requirePending(fresh, target, intent, plan.base, plan.head);
      WorkspaceMarkdownUpdate.verifyHistory(fresh, plan);
      if (!plan.base.equals(baseline.get(target)) || !checkpoint.read().equals(baseline))
        throw new IOException("Markdown recovery checkpoint changed");
      requireProjectionSource(context, plan.desired, plan.head);
    };
    guard.run();
    if (action == WorkspaceMarkdownUpdate.RecoveryAction.RESUME)
    {
      vault.resumeBody(plan, intent, review.phase, guard);
      finishMarkdownBodyUpdate(context, target, reviewedIntent);
      return;
    }
    var restored = vault.cancelBody(plan, intent, review.phase, guard);
    guard.run();
    var before = replica.refresh();
    requireRegistered(before);
    var receipt = WorkspaceMarkdownUpdateJournal.cancel(before, restored, baseline,
        target, intent, device.id());
    if (!restored.sameFiles(vault.verifyCancelled(plan, intent)))
      throw new IOException("Markdown cancellation source changed");
    guard.run();
    replica.publish(receipt);
    var verified = replica.refresh();
    requireRegistered(verified);
    WorkspaceMarkdownUpdateJournal.requireIdle(verified, target);
    var state = WorkspaceMarkdownUpdateJournal.inspect(verified, target);
    if (!state.cancelled || state.record == null ||
        !verified.history(WorkspaceMarkdownUpdateJournal.objectId(target),
            WorkspaceMarkdownUpdateJournal.KIND).headIds().contains(receipt.id()))
      throw new IOException("Markdown cancellation receipt changed");
    WorkspaceMarkdownProvenance.requireConfirmed(verified, target, plan.base);
    if (!restored.sameFiles(vault.verifyCancelled(plan, intent)) || !checkpoint.read().equals(baseline))
      throw new IOException("Markdown cancellation verification failed");
    ActiveWorkspace.requireCurrent(context, binding);
    // Cancellation leaves both local checkpoints and shared note history intact.
  }

  /** Read-only review of terminal journal reconciliation. The proposed
   * immutable revision binds the exact reviewed heads and confirmed note. */
  public WorkspaceRevision previewMarkdownJournalSettlement(Context context, UUID target,
      String head) throws IOException
  {
    SafWorkspace workspace = binding.open(context);
    var files = workspace.openMarkdownVault().scan();
    var snapshot = workspace.replica().refresh();
    requireRegistered(snapshot);
    var projected = new WorkspaceMarkdownCheckpoint(context, binding.id, device.id()).read();
    var reviewed = snapshot.history(WorkspaceMarkdownUpdateJournal.objectId(target),
        WorkspaceMarkdownUpdateJournal.KIND).headIds();
    var settlement = WorkspaceMarkdownUpdateJournal.settle(snapshot, files, projected,
        target, device.id(), head, reviewed);
    requireProjectionSource(context, WorkspaceNote.decode(snapshot.history(target,
        WorkspaceNote.KIND).heads().get(0)), head);
    return settlement;
  }

  /** Close only exactly reviewed terminal branches; never modify a file,
   * retire a backup or advance either local checkpoint here. */
  public void settleMarkdownJournal(Context context, UUID target, String head, String reviewed)
      throws IOException
  {
    var plan = previewMarkdownJournalSettlement(context, target, head);
    if (!plan.id().equals(reviewed)) throw new IOException("Markdown settlement review changed");
    SafWorkspace workspace = binding.open(context);
    var replica = workspace.replica();
    var vault = workspace.openMarkdownVault();
    var checkpoint = new WorkspaceMarkdownCheckpoint(context, binding.id, device.id());
    var baseline = checkpoint.read();
    var files = vault.scan();
    var snapshot = replica.refresh();
    requireRegistered(snapshot);
    var checked = WorkspaceMarkdownUpdateJournal.settle(snapshot, files, baseline,
        target, device.id(), head, plan.parents());
    if (!checked.id().equals(reviewed) || !files.sameFiles(vault.scan()) ||
        !checkpoint.read().equals(baseline))
      throw new IOException("Markdown settlement changed");
    var fresh = replica.refresh();
    requireRegistered(fresh);
    var latest = WorkspaceMarkdownUpdateJournal.settle(fresh, files, baseline,
        target, device.id(), head, plan.parents());
    if (!latest.id().equals(reviewed)) throw new IOException("Markdown settlement heads changed");
    var source = WorkspaceNote.decode(fresh.history(target, WorkspaceNote.KIND).heads().get(0));
    requireProjectionSource(context, source, head);
    replica.publish(latest);
    var verified = replica.refresh();
    requireRegistered(verified);
    var state = WorkspaceMarkdownUpdateJournal.inspect(verified, target);
    if (state.conflict || state.pending || !state.settled || !head.equals(state.head) ||
        !verified.history(WorkspaceMarkdownUpdateJournal.objectId(target),
            WorkspaceMarkdownUpdateJournal.KIND).headIds().contains(latest.id()))
      throw new IOException("Markdown settlement not verified");
    WorkspaceMarkdownProvenance.requireConfirmed(verified, target, head);
    var observed = vault.scan();
    if (!files.sameFiles(observed) || !checkpoint.read().equals(baseline))
      throw new IOException("Markdown settlement source changed");
    observed.acknowledgeExact(verified, baseline, java.util.Map.of(target, head));
    requireProjectionSource(context, source, head);
  }

  /** Read-only review of the exact existing file and conflicting projection
   * branches. Does not acknowledge a file or create a missing document. */
  public WorkspaceRevision previewMarkdownProvenanceSettlement(Context context, UUID target,
      String head) throws IOException
  {
    SafWorkspace workspace = binding.open(context);
    var files = workspace.openMarkdownVault().scan();
    var snapshot = workspace.replica().refresh();
    requireRegistered(snapshot);
    var projected = new WorkspaceMarkdownCheckpoint(context, binding.id, device.id()).read();
    var reviewed = snapshot.history(WorkspaceMarkdownProvenance.objectId(target),
        WorkspaceMarkdownProvenance.KIND).headIds();
    var settlement = WorkspaceMarkdownProvenance.settle(snapshot, files, projected,
        device.id(), target, head, reviewed);
    requireProjectionSource(context, WorkspaceNote.decode(snapshot.history(target,
        WorkspaceNote.KIND).heads().get(0)), head);
    return settlement;
  }

  /** Resolve only the reviewed metadata conflict. The actual file must
   * already equal the merged note, and the update journal must be idle.
   * Neither the managed document nor either local checkpoint is written. */
  public void settleMarkdownProvenance(Context context, UUID target, String head, String reviewed)
      throws IOException
  {
    var plan = previewMarkdownProvenanceSettlement(context, target, head);
    if (!plan.id().equals(reviewed)) throw new IOException("Markdown provenance review changed");
    SafWorkspace workspace = binding.open(context);
    var replica = workspace.replica();
    var vault = workspace.openMarkdownVault();
    var checkpoint = new WorkspaceMarkdownCheckpoint(context, binding.id, device.id());
    var baseline = checkpoint.read();
    var files = vault.scan();
    var snapshot = replica.refresh();
    requireRegistered(snapshot);
    var checked = WorkspaceMarkdownProvenance.settle(snapshot, files, baseline,
        device.id(), target, head, plan.parents());
    if (!checked.id().equals(reviewed) || !files.sameFiles(vault.scan()) ||
        !checkpoint.read().equals(baseline))
      throw new IOException("Markdown provenance settlement source changed");
    var fresh = replica.refresh();
    requireRegistered(fresh);
    var latest = WorkspaceMarkdownProvenance.settle(fresh, files, baseline,
        device.id(), target, head, plan.parents());
    if (!latest.id().equals(reviewed)) throw new IOException("Markdown provenance heads changed");
    var source = WorkspaceNote.decode(fresh.history(target, WorkspaceNote.KIND).heads().get(0));
    requireProjectionSource(context, source, head);
    replica.publish(latest);
    var verified = replica.refresh();
    requireRegistered(verified);
    WorkspaceMarkdownUpdateJournal.requireIdle(verified, target);
    WorkspaceMarkdownProvenance.requireConfirmed(verified, target, head);
    if (!verified.history(WorkspaceMarkdownProvenance.objectId(target),
        WorkspaceMarkdownProvenance.KIND).headIds().contains(latest.id()))
      throw new IOException("Markdown provenance settlement no longer current");
    var observed = vault.scan();
    if (!files.sameFiles(observed) || !checkpoint.read().equals(baseline))
      throw new IOException("Markdown provenance settlement source changed");
    observed.acknowledgeExact(verified, baseline, java.util.Map.of(target, head));
    requireProjectionSource(context, source, head);
  }

  /** Read-only pending recovery. The review token binds all current journal
   * heads, current note version and each known pending artifact observation. */
  public WorkspaceRevision previewMarkdownPendingRecovery(Context context, UUID target,
      String anchor) throws IOException
  {
    SafWorkspace workspace = binding.open(context);
    var vault = workspace.openMarkdownVault();
    var files = vault.scan();
    var snapshot = workspace.replica().refresh();
    requireRegistered(snapshot);
    var baseline = new WorkspaceMarkdownCheckpoint(context, binding.id, device.id()).read();
    var heads = snapshot.history(WorkspaceMarkdownUpdateJournal.objectId(target),
        WorkspaceMarkdownUpdateJournal.KIND).headIds();
    var plan = WorkspaceMarkdownPendingRecovery.prepare(snapshot, files, baseline, target, anchor, heads);
    var artifacts = vault.observePendingArtifacts(plan);
    if (!files.sameFiles(vault.scan()) || !artifacts.equals(vault.observePendingArtifacts(plan)))
      throw new IOException("Pending Markdown recovery changed");
    requireProjectionSource(context, WorkspaceNote.decode(snapshot.history(target,
        WorkspaceNote.KIND).heads().get(0)), plan.current);
    return WorkspaceMarkdownPendingRecovery.receipt(snapshot, plan, artifacts, device.id());
  }

  /** Explicit non-mutating recovery of competing pending operations.
   * Keep all artifacts, note revisions and local checkpoints. The user
   * must stop other writers before reviewing this distributed operation. */
  public void recoverCompetingMarkdownUpdates(Context context, UUID target, String anchor,
      String reviewed) throws IOException
  {
    var proposed = previewMarkdownPendingRecovery(context, target, anchor);
    if (!proposed.id().equals(reviewed)) throw new IOException("Pending Markdown recovery review changed");
    SafWorkspace workspace = binding.open(context);
    var replica = workspace.replica();
    var vault = workspace.openMarkdownVault();
    var checkpoint = new WorkspaceMarkdownCheckpoint(context, binding.id, device.id());
    var baseline = checkpoint.read();
    var files = vault.scan();
    var snapshot = replica.refresh();
    requireRegistered(snapshot);
    var plan = WorkspaceMarkdownPendingRecovery.prepare(snapshot, files, baseline,
        target, anchor, proposed.parents());
    var artifacts = vault.observePendingArtifacts(plan);
    var checked = WorkspaceMarkdownPendingRecovery.receipt(snapshot, plan, artifacts, device.id());
    if (!checked.id().equals(reviewed) || !files.sameFiles(vault.scan()) ||
        !artifacts.equals(vault.observePendingArtifacts(plan)) || !checkpoint.read().equals(baseline))
      throw new IOException("Pending Markdown recovery source changed");
    var fresh = replica.refresh();
    requireRegistered(fresh);
    var latestPlan = WorkspaceMarkdownPendingRecovery.prepare(fresh, files, baseline,
        target, anchor, proposed.parents());
    var latest = WorkspaceMarkdownPendingRecovery.receipt(fresh, latestPlan, artifacts, device.id());
    if (!latest.id().equals(reviewed)) throw new IOException("Pending Markdown recovery history changed");
    var source = WorkspaceNote.decode(fresh.history(target, WorkspaceNote.KIND).heads().get(0));
    requireProjectionSource(context, source, plan.current);
    replica.publish(latest);
    var verified = replica.refresh();
    requireRegistered(verified);
    WorkspaceMarkdownUpdateJournal.requireIdle(verified, target);
    var state = WorkspaceMarkdownUpdateJournal.inspect(verified, target);
    if (!state.settled || !anchor.equals(state.head) ||
        !verified.history(WorkspaceMarkdownUpdateJournal.objectId(target),
            WorkspaceMarkdownUpdateJournal.KIND).headIds().contains(latest.id()) ||
        !verified.history(target, WorkspaceNote.KIND).headIds().equals(java.util.Set.of(plan.current)))
      throw new IOException("Pending Markdown recovery receipt changed");
    WorkspaceMarkdownProvenance.requireConfirmed(verified, target, anchor);
    if (!files.sameFiles(vault.scan()) || !artifacts.equals(vault.observePendingArtifacts(plan)) ||
        !checkpoint.read().equals(baseline))
      throw new IOException("Pending Markdown recovery source changed");
    requireProjectionSource(context, source, plan.current);
  }

  /** Read-only review of an absent previously confirmed document. */
  public WorkspaceMarkdownRestore.Plan previewMissingMarkdown(Context context, UUID target,
      String head) throws IOException
  {
    SafWorkspace workspace = binding.open(context);
    var files = workspace.openMarkdownVault().scan();
    var snapshot = workspace.replica().refresh();
    requireRegistered(snapshot);
    var baseline = new WorkspaceMarkdownCheckpoint(context, binding.id, device.id()).read();
    var plan = WorkspaceMarkdownRestore.prepare(snapshot, files, baseline, target, head);
    requireProjectionSource(context, plan.note, head);
    return plan;
  }

  /** Register the explicit repair before touching the selected vault. */
  public void restoreMissingMarkdown(Context context, UUID target, String head, String reviewed)
      throws IOException
  {
    var plan = previewMissingMarkdown(context, target, head);
    if (!plan.reviewId.equals(reviewed)) throw new IOException("Missing Markdown review changed");
    SafWorkspace workspace = binding.open(context);
    var replica = workspace.replica();
    var vault = workspace.openMarkdownVault();
    var checkpoint = new WorkspaceMarkdownCheckpoint(context, binding.id, device.id());
    var baseline = checkpoint.read();
    var files = vault.scan();
    var snapshot = replica.refresh();
    requireRegistered(snapshot);
    var checked = WorkspaceMarkdownRestore.prepare(snapshot, files, baseline, target, head);
    if (!checked.reviewId.equals(reviewed) || !plan.before.sameFiles(files) ||
        !files.sameFiles(vault.scan()) || !checkpoint.read().equals(baseline))
      throw new IOException("Missing Markdown source changed");
    var intent = WorkspaceMarkdownUpdateJournal.beginRestore(snapshot, target, device.id(), head);
    requireProjectionSource(context, checked.note, head);
    replica.publish(intent);
    executeMarkdownRestore(context, target, head, intent, checked,
        WorkspaceMarkdownRestore.Phase.ABSENT, baseline);
  }

  public static final class MarkdownRestoreReview
  {
    public final WorkspaceMarkdownRestore.Plan plan;
    public final WorkspaceRevision intent;
    public final WorkspaceMarkdownRestore.Phase phase;
    public final String reviewId;

    private MarkdownRestoreReview(WorkspaceMarkdownRestore.Plan plan, WorkspaceRevision intent,
        WorkspaceMarkdownRestore.Phase phase) throws IOException
    {
      this.plan = plan;
      this.intent = intent;
      this.phase = phase;
      reviewId = WorkspaceMarkdownRestore.recoveryReview(plan, intent, phase);
    }
  }

  /** Review the exact pending repair; a partial stage is never replayed. */
  public MarkdownRestoreReview previewMarkdownRestoreRecovery(Context context, UUID target,
      String head, String reviewedIntent) throws IOException
  {
    SafWorkspace workspace = binding.open(context);
    var snapshot = workspace.replica().refresh();
    requireRegistered(snapshot);
    var state = WorkspaceMarkdownUpdateJournal.inspect(snapshot, target);
    if (state.record == null || !state.record.id().equals(reviewedIntent))
      throw new IOException("Missing Markdown restore intent changed");
    var vault = workspace.openMarkdownVault();
    var baseline = new WorkspaceMarkdownCheckpoint(context, binding.id, device.id()).read();
    var plan = WorkspaceMarkdownRestore.recover(snapshot, vault.scan(), baseline, target, state.record, head);
    var phase = vault.restorePhase(plan, state.record);
    requireProjectionSource(context, plan.note, head);
    return new MarkdownRestoreReview(plan, state.record, phase);
  }

  public void recoverMissingMarkdown(Context context, UUID target, String head,
      String reviewedIntent, String reviewed) throws IOException
  {
    var review = previewMarkdownRestoreRecovery(context, target, head, reviewedIntent);
    if (!review.reviewId.equals(reviewed) || !WorkspaceMarkdownRestore.canResume(review.phase))
      throw new IOException("Missing Markdown recovery needs review");
    var baseline = new WorkspaceMarkdownCheckpoint(context, binding.id, device.id()).read();
    executeMarkdownRestore(context, target, head, review.intent, review.plan, review.phase, baseline);
  }

  /** Cancel a still-absent restore without changing any artifact or local
   * checkpoint. Retain the stage even when incomplete. */
  public void cancelMissingMarkdownRestore(Context context, UUID target, String head,
      String reviewedIntent, String reviewed) throws IOException
  {
    var review = previewMarkdownRestoreRecovery(context, target, head, reviewedIntent);
    if (!review.reviewId.equals(reviewed) || !WorkspaceMarkdownRestore.canCancel(review.phase))
      throw new IOException("Missing Markdown restore cancellation needs review");
    SafWorkspace workspace = binding.open(context);
    var replica = workspace.replica();
    var vault = workspace.openMarkdownVault();
    var checkpoint = new WorkspaceMarkdownCheckpoint(context, binding.id, device.id());
    var baseline = checkpoint.read();
    var files = vault.scan();
    var snapshot = replica.refresh();
    requireRegistered(snapshot);
    var plan = WorkspaceMarkdownRestore.recover(snapshot, files, baseline, target, review.intent, head);
    var receipt = WorkspaceMarkdownUpdateJournal.cancelRestore(snapshot, files, baseline,
        target, review.intent, device.id(), head);
    if (!plan.before.sameFiles(review.plan.before) || !files.sameFiles(vault.scan()) ||
        vault.restorePhase(plan, review.intent) != review.phase || !checkpoint.read().equals(baseline))
      throw new IOException("Markdown restore cancellation source changed");
    var fresh = replica.refresh();
    requireRegistered(fresh);
    var checked = WorkspaceMarkdownUpdateJournal.cancelRestore(fresh, files, baseline,
        target, review.intent, device.id(), head);
    if (!checked.id().equals(receipt.id()))
      throw new IOException("Markdown restore cancellation history changed");
    requireProjectionSource(context, plan.note, head);
    replica.publish(checked);
    var verified = replica.refresh();
    requireRegistered(verified);
    WorkspaceMarkdownUpdateJournal.requireIdle(verified, target);
    var state = WorkspaceMarkdownUpdateJournal.inspect(verified, target);
    if (!state.restoring || !state.cancelled || !head.equals(state.head) ||
        !verified.history(WorkspaceMarkdownUpdateJournal.objectId(target),
            WorkspaceMarkdownUpdateJournal.KIND).headIds().contains(checked.id()))
      throw new IOException("Markdown restore cancellation receipt changed");
    WorkspaceMarkdownProvenance.requireConfirmed(verified, target, head);
    if (!files.sameFiles(vault.scan()) || vault.restorePhase(plan, review.intent) != review.phase ||
        !checkpoint.read().equals(baseline))
      throw new IOException("Markdown restore cancellation source changed");
    requireProjectionSource(context, plan.note, head);
  }

  /** Complete or resume only the exact reviewed phase. */
  private void executeMarkdownRestore(Context context, UUID target, String head,
      WorkspaceRevision intent, WorkspaceMarkdownRestore.Plan plan,
      WorkspaceMarkdownRestore.Phase phase, java.util.Map<UUID, String> baseline) throws IOException
  {
    SafWorkspace workspace = binding.open(context);
    var replica = workspace.replica();
    var vault = workspace.openMarkdownVault();
    var checkpoint = new WorkspaceMarkdownCheckpoint(context, binding.id, device.id());
    ActiveWorkspace.CheckedAction guard = () -> {
      var fresh = replica.refresh();
      requireRegistered(fresh);
      WorkspaceMarkdownRestore.recover(fresh, plan.before, baseline, target, intent, head);
      if (!checkpoint.read().equals(baseline)) throw new IOException("Markdown restore checkpoint changed");
      requireProjectionSource(context, plan.note, head);
    };
    guard.run();
    if (phase != WorkspaceMarkdownRestore.Phase.RESTORED)
      vault.restoreMissing(plan, intent, phase, guard);
    var files = vault.verifyRestored(plan, intent);
    guard.run();
    var snapshot = replica.refresh();
    requireRegistered(snapshot);
    var receipt = WorkspaceMarkdownUpdateJournal.finishRestore(snapshot, files, baseline,
        target, intent, device.id(), head);
    if (!files.sameFiles(vault.verifyRestored(plan, intent)))
      throw new IOException("Markdown restored source changed");
    guard.run();
    replica.publish(receipt);
    var verified = replica.refresh();
    requireRegistered(verified);
    WorkspaceMarkdownUpdateJournal.requireIdle(verified, target);
    var state = WorkspaceMarkdownUpdateJournal.inspect(verified, target);
    if (!state.restoring || !head.equals(state.head) ||
        !verified.history(WorkspaceMarkdownUpdateJournal.objectId(target),
            WorkspaceMarkdownUpdateJournal.KIND).headIds().contains(receipt.id()))
      throw new IOException("Markdown restore receipt changed");
    WorkspaceMarkdownProvenance.requireConfirmed(verified, target, head);
    var observed = vault.verifyRestored(plan, intent);
    ActiveWorkspace.withCurrent(context, binding, () -> {
      requireProjectionSource(context, plan.note, head);
      checkpoint.acknowledge(baseline, java.util.Map.of(target, head), observed, verified);
    });
  }

  /** Read-only review of a shared path change, optionally including a body edit. */
  public WorkspaceMarkdownMove.Plan previewMarkdownMove(Context context, UUID target, String head)
      throws IOException
  {
    SafWorkspace workspace = binding.open(context);
    var files = workspace.openMarkdownVault().scan();
    var snapshot = workspace.replica().refresh();
    requireRegistered(snapshot);
    var baseline = new WorkspaceMarkdownCheckpoint(context, binding.id, device.id()).read();
    var plan = WorkspaceMarkdownMove.prepare(snapshot, files, baseline, target, head);
    requireProjectionSource(context, plan.desired, head);
    return plan;
  }

  public void moveMarkdown(Context context, UUID target, String head, String reviewed)
      throws IOException
  {
    var plan = previewMarkdownMove(context, target, head);
    if (!plan.reviewId.equals(reviewed)) throw new IOException("Markdown move review changed");
    SafWorkspace workspace = binding.open(context);
    var replica = workspace.replica();
    var vault = workspace.openMarkdownVault();
    var baseline = new WorkspaceMarkdownCheckpoint(context, binding.id, device.id()).read();
    var files = vault.scan();
    var snapshot = replica.refresh();
    requireRegistered(snapshot);
    var checked = WorkspaceMarkdownMove.prepare(snapshot, files, baseline, target, head);
    if (!checked.reviewId.equals(reviewed) || !plan.before.sameFiles(files) || !files.sameFiles(vault.scan()))
      throw new IOException("Markdown move source changed");
    var intent = WorkspaceMarkdownUpdateJournal.beginMove(snapshot, checked, device.id());
    requireProjectionSource(context, checked.desired, head);
    replica.publish(intent);
    executeMarkdownMove(context, checked, intent, WorkspaceMarkdownUpdate.Phase.INITIAL,
        WorkspaceMarkdownUpdate.RecoveryAction.RESUME, baseline);
  }

  public static final class MarkdownMoveReview
  {
    public final WorkspaceMarkdownMove.Plan plan;
    public final WorkspaceRevision intent;
    public final WorkspaceMarkdownUpdate.Phase phase;
    public final String reviewId;

    private MarkdownMoveReview(WorkspaceMarkdownMove.Plan plan, WorkspaceRevision intent,
        WorkspaceMarkdownUpdate.Phase phase) throws IOException
    {
      this.plan = plan;
      this.intent = intent;
      this.phase = phase;
      reviewId = WorkspaceMarkdownMove.recoveryReview(plan, intent, phase);
    }

    public java.util.Set<WorkspaceMarkdownUpdate.RecoveryAction> actions()
    {
      return WorkspaceMarkdownUpdate.recoveryActions(phase);
    }
  }

  public MarkdownMoveReview previewMarkdownMoveRecovery(Context context, UUID target,
      String head, String reviewedIntent) throws IOException
  {
    SafWorkspace workspace = binding.open(context);
    var snapshot = workspace.replica().refresh();
    requireRegistered(snapshot);
    var state = WorkspaceMarkdownUpdateJournal.inspect(snapshot, target);
    if (state.record == null || !state.record.id().equals(reviewedIntent))
      throw new IOException("Markdown move intent changed");
    var vault = workspace.openMarkdownVault();
    var baseline = new WorkspaceMarkdownCheckpoint(context, binding.id, device.id()).read();
    var plan = WorkspaceMarkdownMove.recover(snapshot, vault.scan(), baseline, target, state.record, head);
    var phase = vault.movePhase(plan, state.record);
    if (phase != WorkspaceMarkdownUpdate.Phase.PROMOTED &&
        phase != WorkspaceMarkdownUpdate.Phase.AMBIGUOUS)
      WorkspaceMarkdownMove.verifyHistory(snapshot, plan);
    requireProjectionSource(context, plan.desired, head);
    return new MarkdownMoveReview(plan, state.record, phase);
  }

  public void recoverMarkdownMove(Context context, UUID target, String head, String reviewedIntent,
      String reviewed, WorkspaceMarkdownUpdate.RecoveryAction action) throws IOException
  {
    var review = previewMarkdownMoveRecovery(context, target, head, reviewedIntent);
    if (action == null || !review.reviewId.equals(reviewed) || !review.actions().contains(action))
      throw new IOException("Markdown move recovery review changed");
    var baseline = new WorkspaceMarkdownCheckpoint(context, binding.id, device.id()).read();
    executeMarkdownMove(context, review.plan, review.intent, review.phase, action, baseline);
  }

  private void executeMarkdownMove(Context context, WorkspaceMarkdownMove.Plan plan,
      WorkspaceRevision intent, WorkspaceMarkdownUpdate.Phase phase,
      WorkspaceMarkdownUpdate.RecoveryAction action, java.util.Map<UUID, String> baseline) throws IOException
  {
    UUID target = plan.previous.id;
    SafWorkspace workspace = binding.open(context);
    var replica = workspace.replica();
    var vault = workspace.openMarkdownVault();
    var checkpoint = new WorkspaceMarkdownCheckpoint(context, binding.id, device.id());
    ActiveWorkspace.CheckedAction guard = () -> {
      var fresh = replica.refresh();
      requireRegistered(fresh);
      WorkspaceMarkdownUpdateJournal.requireMove(fresh, target, intent, plan.base, plan.head);
      if (action != WorkspaceMarkdownUpdate.RecoveryAction.FINISH)
        WorkspaceMarkdownMove.verifyHistory(fresh, plan);
      else
        WorkspaceMarkdownMove.recover(fresh, plan.after, baseline, target, intent, plan.head);
      if (!plan.base.equals(baseline.get(target)) || !checkpoint.read().equals(baseline))
        throw new IOException("Markdown move checkpoint changed");
      requireProjectionSource(context, plan.desired, plan.head);
    };
    guard.run();
    if (action == WorkspaceMarkdownUpdate.RecoveryAction.CANCEL)
    {
      var restored = vault.cancelMove(plan, intent, phase, guard);
      guard.run();
      var snapshot = replica.refresh();
      requireRegistered(snapshot);
      var receipt = WorkspaceMarkdownUpdateJournal.cancelMove(snapshot, restored, baseline,
          target, intent, device.id(), plan.head);
      if (!restored.sameFiles(vault.verifyMoveCancelled(plan, intent)))
        throw new IOException("Markdown move cancellation changed");
      guard.run();
      replica.publish(receipt);
      var verified = replica.refresh();
      requireRegistered(verified);
      WorkspaceMarkdownUpdateJournal.requireIdle(verified, target);
      var state = WorkspaceMarkdownUpdateJournal.inspect(verified, target);
      if (!state.moving || !state.cancelled ||
          !verified.history(WorkspaceMarkdownUpdateJournal.objectId(target),
              WorkspaceMarkdownUpdateJournal.KIND).headIds().contains(receipt.id()))
        throw new IOException("Markdown move cancellation receipt changed");
      WorkspaceMarkdownMove.verifyHistory(verified, plan);
      if (!restored.sameFiles(vault.verifyMoveCancelled(plan, intent)) || !checkpoint.read().equals(baseline))
        throw new IOException("Markdown move cancellation changed");
      requireProjectionSource(context, plan.desired, plan.head);
      return;
    }
    if (action == WorkspaceMarkdownUpdate.RecoveryAction.RESUME)
      vault.resumeMove(plan, intent, phase, guard);
    var files = vault.verifyMoved(plan, intent);
    var snapshot = replica.refresh();
    requireRegistered(snapshot);
    WorkspaceMarkdownMove.recover(snapshot, files, baseline, target, intent, plan.head);
    requireProjectionSource(context, plan.desired, plan.head);
    var observed = recordMarkdownObservation(context, replica, vault, checkpoint,
        baseline, snapshot, files, target, plan.head, intent);
    var receipt = WorkspaceMarkdownUpdateJournal.finishMove(observed, files, baseline,
        target, intent, device.id(), plan.head);
    if (!files.sameFiles(vault.verifyMoved(plan, intent)) || !checkpoint.read().equals(baseline))
      throw new IOException("Markdown move completion changed");
    requireProjectionSource(context, plan.desired, plan.head);
    replica.publish(receipt);
    var verified = replica.refresh();
    requireRegistered(verified);
    WorkspaceMarkdownUpdateJournal.requireIdle(verified, target);
    var state = WorkspaceMarkdownUpdateJournal.inspect(verified, target);
    if (!state.moving || state.cancelled ||
        !verified.history(WorkspaceMarkdownUpdateJournal.objectId(target),
            WorkspaceMarkdownUpdateJournal.KIND).headIds().contains(receipt.id()))
      throw new IOException("Markdown move receipt changed");
    WorkspaceMarkdownProvenance.requireConfirmed(verified, target, plan.head);
    var finalFiles = vault.verifyMoved(plan, intent);
    ActiveWorkspace.withCurrent(context, binding, () -> {
      requireProjectionSource(context, plan.desired, plan.head);
      checkpoint.acknowledge(baseline, java.util.Map.of(target, plan.head), finalFiles, verified);
    });
  }

  /** Require ordinary note removal to have finished independently. Never
   * remove an editable document while an unsynchronized local note survives. */
  private void requireDeletedProjectionSource(Context context, UUID target, String head)
      throws IOException
  {
    ActiveWorkspace.requireCurrent(context, binding);
    if (app.organicmaps.settings.NotesStore.workspaceViewOpen())
      throw new IOException("Note view is open");
    var notes = new WorkspaceNoteCheckpoint(context, binding.id, device.id());
    if (!head.equals(notes.read().get(target)))
      throw new IOException("Local note deletion not acknowledged");
    for (var saved : app.organicmaps.settings.NotesStore.workspaceSnapshot(context).notes)
      if (target.equals(saved.id)) throw new IOException("Local note still exists");
    ActiveWorkspace.requireCurrent(context, binding);
  }

  public WorkspaceMarkdownDelete.Plan previewMarkdownDeletion(Context context, UUID target,
      String head) throws IOException
  {
    SafWorkspace workspace = binding.open(context);
    var snapshot = workspace.replica().refresh();
    requireRegistered(snapshot);
    var baseline = new WorkspaceMarkdownCheckpoint(context, binding.id, device.id()).read();
    var plan = WorkspaceMarkdownDelete.prepare(snapshot, workspace.openMarkdownVault().scan(),
        baseline, target, head);
    requireDeletedProjectionSource(context, target, head);
    return plan;
  }

  /** Retire an exactly reviewed document only after a shared intent. */
  public void deleteMarkdown(Context context, UUID target, String head, String reviewed)
      throws IOException
  {
    var plan = previewMarkdownDeletion(context, target, head);
    if (!plan.reviewId.equals(reviewed)) throw new IOException("Markdown deletion review changed");
    SafWorkspace workspace = binding.open(context);
    var replica = workspace.replica();
    var vault = workspace.openMarkdownVault();
    var checkpoint = new WorkspaceMarkdownCheckpoint(context, binding.id, device.id());
    var baseline = checkpoint.read();
    var files = vault.scan();
    var snapshot = replica.refresh();
    requireRegistered(snapshot);
    var checked = WorkspaceMarkdownDelete.prepare(snapshot, files, baseline, target, head);
    if (!checked.reviewId.equals(reviewed) || !plan.before.sameFiles(files) ||
        !files.sameFiles(vault.scan()) || !checkpoint.read().equals(baseline))
      throw new IOException("Markdown deletion source changed");
    var intent = WorkspaceMarkdownUpdateJournal.beginDelete(snapshot, checked, device.id());
    requireDeletedProjectionSource(context, target, head);
    replica.publish(intent);
    executeMarkdownDeletion(context, checked, intent, WorkspaceMarkdownDelete.Phase.ORIGINAL, false, baseline);
  }

  public static final class MarkdownDeletionReview
  {
    public final WorkspaceMarkdownDelete.Plan plan;
    public final WorkspaceRevision intent;
    public final WorkspaceMarkdownDelete.Phase phase;
    public final String reviewId;

    private MarkdownDeletionReview(WorkspaceMarkdownDelete.Plan plan, WorkspaceRevision intent,
        WorkspaceMarkdownDelete.Phase phase) throws IOException
    {
      this.plan = plan;
      this.intent = intent;
      this.phase = phase;
      reviewId = WorkspaceMarkdownDelete.recoveryReview(plan, intent, phase);
    }
  }

  public MarkdownDeletionReview previewMarkdownDeletionRecovery(Context context, UUID target,
      String head, String reviewedIntent) throws IOException
  {
    SafWorkspace workspace = binding.open(context);
    var snapshot = workspace.replica().refresh();
    requireRegistered(snapshot);
    var state = WorkspaceMarkdownUpdateJournal.inspect(snapshot, target);
    if (state.record == null || !state.record.id().equals(reviewedIntent))
      throw new IOException("Markdown deletion intent changed");
    var vault = workspace.openMarkdownVault();
    var baseline = new WorkspaceMarkdownCheckpoint(context, binding.id, device.id()).read();
    var plan = WorkspaceMarkdownDelete.recover(snapshot, vault.scan(), baseline, target, state.record, head);
    var phase = vault.deletePhase(plan, state.record);
    requireDeletedProjectionSource(context, target, head);
    return new MarkdownDeletionReview(plan, state.record, phase);
  }

  public void recoverMarkdownDeletion(Context context, UUID target, String head,
      String reviewedIntent, String reviewed, boolean cancel) throws IOException
  {
    var review = previewMarkdownDeletionRecovery(context, target, head, reviewedIntent);
    if (!review.reviewId.equals(reviewed) || review.phase == WorkspaceMarkdownDelete.Phase.AMBIGUOUS ||
        cancel && review.phase != WorkspaceMarkdownDelete.Phase.ORIGINAL)
      throw new IOException("Markdown deletion recovery needs review");
    var baseline = new WorkspaceMarkdownCheckpoint(context, binding.id, device.id()).read();
    executeMarkdownDeletion(context, review.plan, review.intent, review.phase, cancel, baseline);
  }

  private void executeMarkdownDeletion(Context context, WorkspaceMarkdownDelete.Plan plan,
      WorkspaceRevision intent, WorkspaceMarkdownDelete.Phase phase, boolean cancel,
      java.util.Map<UUID, String> baseline) throws IOException
  {
    UUID target = plan.previous.id;
    SafWorkspace workspace = binding.open(context);
    var replica = workspace.replica();
    var vault = workspace.openMarkdownVault();
    var checkpoint = new WorkspaceMarkdownCheckpoint(context, binding.id, device.id());
    ActiveWorkspace.CheckedAction guard = () -> {
      var fresh = replica.refresh();
      requireRegistered(fresh);
      WorkspaceMarkdownDelete.recover(fresh, plan.before, baseline, target, intent, plan.head);
      if (!checkpoint.read().equals(baseline)) throw new IOException("Markdown deletion checkpoint changed");
      requireDeletedProjectionSource(context, target, plan.head);
    };
    guard.run();
    if (vault.deletePhase(plan, intent) != phase) throw new IOException("Markdown deletion phase changed");
    if (!cancel && phase == WorkspaceMarkdownDelete.Phase.ORIGINAL)
      vault.retireMarkdown(plan, intent, guard);
    var files = cancel ? vault.verifyDeleteCancelled(plan, intent) : vault.verifyRetiredMarkdown(plan, intent);
    guard.run();
    var snapshot = replica.refresh();
    requireRegistered(snapshot);
    var receipt = cancel ? WorkspaceMarkdownUpdateJournal.cancelDelete(snapshot, files, baseline,
        target, intent, device.id(), plan.head) :
        WorkspaceMarkdownUpdateJournal.finishDelete(snapshot, files, baseline, target, intent, device.id(), plan.head);
    if (!files.sameFiles(cancel ? vault.verifyDeleteCancelled(plan, intent) :
        vault.verifyRetiredMarkdown(plan, intent)))
      throw new IOException("Markdown deletion artifacts changed");
    guard.run();
    replica.publish(receipt);
    var verified = replica.refresh();
    requireRegistered(verified);
    WorkspaceMarkdownUpdateJournal.requireIdle(verified, target);
    var state = WorkspaceMarkdownUpdateJournal.inspect(verified, target);
    if (!state.deleting || state.cancelled != cancel || !plan.head.equals(state.head) ||
        !verified.history(WorkspaceMarkdownUpdateJournal.objectId(target),
            WorkspaceMarkdownUpdateJournal.KIND).headIds().contains(receipt.id()) ||
        !verified.history(target, WorkspaceNote.KIND).headIds().equals(Set.of(plan.head)))
      throw new IOException("Markdown deletion receipt changed");
    WorkspaceMarkdownProvenance.requireConfirmed(verified, target, plan.base);
    if (!files.sameFiles(cancel ? vault.verifyDeleteCancelled(plan, intent) :
        vault.verifyRetiredMarkdown(plan, intent)) || !checkpoint.read().equals(baseline))
      throw new IOException("Markdown deletion source changed");
    requireDeletedProjectionSource(context, target, plan.head);
    // Retain the last live projection checkpoint and provenance for review.
    // The shared receipt, not mere absence, records successful retirement.
  }

  /** Read-only review of all conflicting retirement records and artifacts. */
  public WorkspaceRevision previewMarkdownDeletionConflict(Context context, UUID target,
      String head) throws IOException
  {
    SafWorkspace workspace = binding.open(context);
    var vault = workspace.openMarkdownVault();
    var snapshot = workspace.replica().refresh();
    requireRegistered(snapshot);
    var baseline = new WorkspaceMarkdownCheckpoint(context, binding.id, device.id()).read();
    var files = vault.scan();
    var heads = snapshot.history(WorkspaceMarkdownUpdateJournal.objectId(target),
        WorkspaceMarkdownUpdateJournal.KIND).headIds();
    var review = WorkspaceMarkdownDelete.reviewConflict(snapshot, files, baseline, target, head, heads);
    var artifacts = vault.observeDeletionConflict(review);
    if (!files.sameFiles(vault.scan()) || !artifacts.equals(vault.observeDeletionConflict(review)))
      throw new IOException("Markdown deletion conflict artifacts changed");
    requireDeletedProjectionSource(context, target, head);
    return WorkspaceMarkdownDelete.conflictReceipt(snapshot, review, artifacts, device.id());
  }

  /** Reconcile an explicitly reviewed deletion conflict without touching any
   * managed file or retained artifact. Stop other writers before review. */
  public void reconcileMarkdownDeletion(Context context, UUID target, String head, String reviewed)
      throws IOException
  {
    var proposed = previewMarkdownDeletionConflict(context, target, head);
    if (!proposed.id().equals(reviewed)) throw new IOException("Markdown deletion conflict review changed");
    SafWorkspace workspace = binding.open(context);
    var replica = workspace.replica();
    var vault = workspace.openMarkdownVault();
    var checkpoint = new WorkspaceMarkdownCheckpoint(context, binding.id, device.id());
    var baseline = checkpoint.read();
    var snapshot = replica.refresh();
    requireRegistered(snapshot);
    var files = vault.scan();
    var review = WorkspaceMarkdownDelete.reviewConflict(snapshot, files, baseline, target, head,
        proposed.parents());
    var artifacts = vault.observeDeletionConflict(review);
    var receipt = WorkspaceMarkdownDelete.conflictReceipt(snapshot, review, artifacts, device.id());
    if (!receipt.id().equals(reviewed) || !files.sameFiles(vault.scan()) ||
        !artifacts.equals(vault.observeDeletionConflict(review)) || !checkpoint.read().equals(baseline))
      throw new IOException("Markdown deletion conflict source changed");
    var fresh = replica.refresh();
    requireRegistered(fresh);
    var checkedReview = WorkspaceMarkdownDelete.reviewConflict(fresh, files, baseline, target, head,
        proposed.parents());
    var checked = WorkspaceMarkdownDelete.conflictReceipt(fresh, checkedReview, artifacts, device.id());
    if (!checked.id().equals(reviewed))
      throw new IOException("Markdown deletion conflict history changed");
    requireDeletedProjectionSource(context, target, head);
    replica.publish(checked);
    var verified = replica.refresh();
    requireRegistered(verified);
    WorkspaceMarkdownUpdateJournal.requireIdle(verified, target);
    var state = WorkspaceMarkdownUpdateJournal.inspect(verified, target);
    if (!state.deleting || state.cancelled == review.retired ||
        !head.equals(state.head) || !review.plan.base.equals(state.base) ||
        !verified.history(WorkspaceMarkdownUpdateJournal.objectId(target),
            WorkspaceMarkdownUpdateJournal.KIND).headIds().contains(checked.id()) ||
        !verified.history(target, WorkspaceNote.KIND).headIds().equals(Set.of(head)))
      throw new IOException("Markdown deletion conflict receipt changed");
    WorkspaceMarkdownProvenance.requireConfirmed(verified, target, review.plan.base);
    if (!files.sameFiles(vault.scan()) || !artifacts.equals(vault.observeDeletionConflict(review)) ||
        !checkpoint.read().equals(baseline))
      throw new IOException("Markdown deletion conflict artifacts changed");
    requireDeletedProjectionSource(context, target, head);
  }

  /** Joint terminal-only review. Both records and the exact physical file
   * are bound into one token; no mutable file or checkpoint changes. */
  public WorkspaceMarkdownProvenance.JointSettlement previewJointMarkdownSettlement(
      Context context, UUID target, String head) throws IOException
  {
    SafWorkspace workspace = binding.open(context);
    var snapshot = workspace.replica().refresh();
    requireRegistered(snapshot);
    var projected = new WorkspaceMarkdownCheckpoint(context, binding.id, device.id()).read();
    var files = workspace.openMarkdownVault().scan();
    var provenanceHeads = snapshot.history(WorkspaceMarkdownProvenance.objectId(target),
        WorkspaceMarkdownProvenance.KIND).headIds();
    var journalHeads = snapshot.history(WorkspaceMarkdownUpdateJournal.objectId(target),
        WorkspaceMarkdownUpdateJournal.KIND).headIds();
    var review = WorkspaceMarkdownProvenance.reviewJointSettlement(snapshot, files, projected,
        device.id(), target, head, provenanceHeads, journalHeads);
    requireProjectionSource(context, WorkspaceNote.decode(snapshot.history(target,
        WorkspaceNote.KIND).heads().get(0)), head);
    return review;
  }

  /** Publish the exact reviewed provenance before settling the terminal
   * update journal. Interruption leaves that journal conflicting, so the
   * existing terminal settlement path can finish after a fresh review. */
  public void settleJointMarkdownJournals(Context context, UUID target, String head,
      String reviewed) throws IOException
  {
    var plan = previewJointMarkdownSettlement(context, target, head);
    if (!plan.reviewId.equals(reviewed)) throw new IOException("Joint Markdown settlement review changed");
    SafWorkspace workspace = binding.open(context);
    var replica = workspace.replica();
    var vault = workspace.openMarkdownVault();
    var checkpoint = new WorkspaceMarkdownCheckpoint(context, binding.id, device.id());
    var baseline = checkpoint.read();
    var snapshot = replica.refresh();
    requireRegistered(snapshot);
    var files = vault.scan();
    var checked = WorkspaceMarkdownProvenance.reviewJointSettlement(snapshot, files, baseline,
        device.id(), target, head, plan.provenance.parents(), plan.journal.parents());
    if (!checked.reviewId.equals(reviewed) || !files.sameFiles(vault.scan()) ||
        !checkpoint.read().equals(baseline))
      throw new IOException("Joint Markdown settlement source changed");
    var fresh = replica.refresh();
    requireRegistered(fresh);
    var latest = WorkspaceMarkdownProvenance.reviewJointSettlement(fresh, files, baseline,
        device.id(), target, head, plan.provenance.parents(), plan.journal.parents());
    if (!latest.reviewId.equals(reviewed)) throw new IOException("Joint Markdown settlement heads changed");
    var source = WorkspaceNote.decode(fresh.history(target, WorkspaceNote.KIND).heads().get(0));
    requireProjectionSource(context, source, head);
    replica.publish(latest.provenance);
    var observed = replica.refresh();
    requireRegistered(observed);
    WorkspaceMarkdownProvenance.requireConfirmed(observed, target, head);
    if (!observed.history(WorkspaceMarkdownProvenance.objectId(target),
        WorkspaceMarkdownProvenance.KIND).headIds().contains(latest.provenance.id()) ||
        !files.sameFiles(vault.scan()) || !checkpoint.read().equals(baseline))
      throw new IOException("Joint Markdown provenance observation changed");
    var journal = WorkspaceMarkdownUpdateJournal.settle(observed, files, baseline, target,
        device.id(), head, latest.journal.parents());
    if (!journal.id().equals(latest.journal.id()))
      throw new IOException("Joint Markdown journal review changed");
    requireProjectionSource(context, source, head);
    settleMarkdownJournal(context, target, head, journal.id());
    // Neither checkpoint was advanced. Existing exact convergence handles it.
  }

  /** Joint review including exact artifacts of competing pending live-file
   * operations. No filesystem write or shared publication during preview. */
  public WorkspaceMarkdownProvenance.JointSettlement previewJointPendingMarkdownSettlement(
      Context context, UUID target, String head) throws IOException
  {
    SafWorkspace workspace = binding.open(context);
    var snapshot = workspace.replica().refresh();
    requireRegistered(snapshot);
    var checkpoint = new WorkspaceMarkdownCheckpoint(context, binding.id, device.id());
    var baseline = checkpoint.read();
    var vault = workspace.openMarkdownVault();
    var files = vault.scan();
    var provenanceHeads = snapshot.history(WorkspaceMarkdownProvenance.objectId(target),
        WorkspaceMarkdownProvenance.KIND).headIds();
    var journalHeads = snapshot.history(WorkspaceMarkdownUpdateJournal.objectId(target),
        WorkspaceMarkdownUpdateJournal.KIND).headIds();
    var draft = WorkspaceMarkdownProvenance.prepareJointPending(snapshot, files, baseline,
        device.id(), target, head, provenanceHeads, journalHeads);
    var artifacts = vault.observePendingArtifacts(draft.pending);
    var review = draft.review(artifacts, device.id());
    if (!files.sameFiles(vault.scan()) || !artifacts.equals(vault.observePendingArtifacts(draft.pending)) ||
        !checkpoint.read().equals(baseline))
      throw new IOException("Joint pending settlement source changed");
    requireProjectionSource(context, draft.pending.materialized, head);
    return review;
  }

  /** Explicit review authorizes only the two immutable records. After
   * publication of provenance, all pending-operation checks are repeated
   * against actual shared history before publishing the second receipt. */
  public void settleJointPendingMarkdownJournals(Context context, UUID target, String head,
      String reviewed) throws IOException
  {
    var proposed = previewJointPendingMarkdownSettlement(context, target, head);
    if (!proposed.reviewId.equals(reviewed))
      throw new IOException("Joint pending settlement review changed");
    SafWorkspace workspace = binding.open(context);
    var replica = workspace.replica();
    var vault = workspace.openMarkdownVault();
    var checkpoint = new WorkspaceMarkdownCheckpoint(context, binding.id, device.id());
    var baseline = checkpoint.read();
    var snapshot = replica.refresh();
    requireRegistered(snapshot);
    var files = vault.scan();
    var draft = WorkspaceMarkdownProvenance.prepareJointPending(snapshot, files, baseline,
        device.id(), target, head, proposed.provenance.parents(), proposed.journal.parents());
    var artifacts = vault.observePendingArtifacts(draft.pending);
    if (!draft.review(artifacts, device.id()).reviewId.equals(reviewed) ||
        !files.sameFiles(vault.scan()) || !artifacts.equals(vault.observePendingArtifacts(draft.pending)) ||
        !checkpoint.read().equals(baseline))
      throw new IOException("Joint pending settlement source changed");
    var fresh = replica.refresh();
    requireRegistered(fresh);
    var latestDraft = WorkspaceMarkdownProvenance.prepareJointPending(fresh, files, baseline,
        device.id(), target, head, proposed.provenance.parents(), proposed.journal.parents());
    var latest = latestDraft.review(artifacts, device.id());
    if (!latest.reviewId.equals(reviewed) || !files.sameFiles(vault.scan()) ||
        !artifacts.equals(vault.observePendingArtifacts(latestDraft.pending)) ||
        !checkpoint.read().equals(baseline))
      throw new IOException("Joint pending settlement review changed");
    requireProjectionSource(context, latestDraft.pending.materialized, head);
    replica.publish(latest.provenance);
    var observed = replica.refresh();
    requireRegistered(observed);
    WorkspaceMarkdownProvenance.requireConfirmed(observed, target, head);
    if (!observed.history(WorkspaceMarkdownProvenance.objectId(target),
        WorkspaceMarkdownProvenance.KIND).headIds().contains(latest.provenance.id()))
      throw new IOException("Joint pending provenance observation changed");
    var actualPlan = WorkspaceMarkdownPendingRecovery.prepare(observed, files, baseline,
        target, head, latest.journal.parents());
    if (!files.sameFiles(vault.scan()) || !artifacts.equals(vault.observePendingArtifacts(actualPlan)) ||
        !checkpoint.read().equals(baseline))
      throw new IOException("Joint pending settlement artifacts changed");
    var receipt = WorkspaceMarkdownPendingRecovery.receipt(observed, actualPlan, artifacts, device.id());
    if (!receipt.id().equals(latest.journal.id()))
      throw new IOException("Joint pending receipt changed");
    requireProjectionSource(context, actualPlan.materialized, head);
    // If interrupted, the actual confirmed provenance remains and the
    // ordinary pending-recovery review can finish without a file write.
    recoverCompetingMarkdownUpdates(context, target, head, receipt.id());
  }

  /** Presentation-only summary of a validated journal reconciliation.
   * Tokens and physical artifact names stay internal to the workspace. */
  public static final class MarkdownJournalReview
  {
    public enum Kind { PROVENANCE, TERMINAL, PENDING, JOINT_TERMINAL, JOINT_PENDING,
      DELETE_FINISH, DELETE_CANCEL }

    public final Kind kind;
    public final UUID target;
    public final WorkspaceNote materialized;
    public final int versionBranches, operationBranches, inspectedArtifacts, stages, backups;
    private final String head, token, reviewId;

    private MarkdownJournalReview(Kind kind, UUID target, String head, String token, String reviewId,
        WorkspaceNote materialized, int versionBranches, int operationBranches,
        java.util.Map<String, WorkspaceMarkdownPendingRecovery.Observation> artifacts)
    {
      this.kind = kind;
      this.target = target;
      this.head = head;
      this.token = token;
      this.reviewId = reviewId;
      this.materialized = materialized;
      this.versionBranches = versionBranches;
      this.operationBranches = operationBranches;
      inspectedArtifacts = artifacts.size();
      int stageCount = 0, backupCount = 0;
      for (var observation : artifacts.values())
      {
        if (observation.stageHash != null) stageCount++;
        if (observation.backupHash != null) backupCount++;
      }
      stages = stageCount;
      backups = backupCount;
    }
  }

  /** Select a supported planner from one fresh, complete snapshot.
   * A unique pending intent with conflicting provenance, mixed deletion
   * branches or unresolved ordinary notes cannot be forced through. */
  public MarkdownJournalReview reviewMarkdownJournals(Context context, UUID target) throws IOException
  {
    SafWorkspace workspace = binding.open(context);
    var replica = workspace.replica();
    var vault = workspace.openMarkdownVault();
    var checkpoint = new WorkspaceMarkdownCheckpoint(context, binding.id, device.id());
    var baseline = checkpoint.read();
    var files = vault.scan();
    var snapshot = replica.refresh();
    requireRegistered(snapshot);
    var journal = WorkspaceMarkdownUpdateJournal.inspect(snapshot, target);
    var provenance = WorkspaceMarkdownProvenance.inspect(snapshot, target);
    var versionHeads = snapshot.history(WorkspaceMarkdownProvenance.objectId(target),
        WorkspaceMarkdownProvenance.KIND).headIds();
    var operationHistory = snapshot.history(WorkspaceMarkdownUpdateJournal.objectId(target),
        WorkspaceMarkdownUpdateJournal.KIND);
    var operationHeads = operationHistory.headIds();
    var noteHistory = snapshot.history(target, WorkspaceNote.KIND);
    if ((!journal.conflict && !provenance.conflict) || noteHistory.heads().size() != 1)
      throw new IOException("No reviewable Markdown journal conflict");
    var current = noteHistory.heads().get(0);
    String head = current.id();
    UUID author = device.id();
    MarkdownJournalReview.Kind kind;
    WorkspaceNote materialized;
    String token;
    java.util.Map<String, WorkspaceMarkdownPendingRecovery.Observation> artifacts = java.util.Map.of();
    WorkspaceMarkdownPendingRecovery.Plan pending = null;
    WorkspaceMarkdownDelete.ConflictPlan deletion = null;

    if (current.deleted())
    {
      if (!journal.conflict || provenance.conflict)
        throw new IOException("Unsupported mixed deletion conflict");
      deletion = WorkspaceMarkdownDelete.reviewConflict(snapshot, files, baseline, target, head, operationHeads);
      artifacts = vault.observeDeletionConflict(deletion);
      token = WorkspaceMarkdownDelete.conflictReceipt(snapshot, deletion, artifacts, author).id();
      materialized = deletion.plan.previous;
      kind = deletion.retired ? MarkdownJournalReview.Kind.DELETE_FINISH : MarkdownJournalReview.Kind.DELETE_CANCEL;
      requireDeletedProjectionSource(context, target, head);
    }
    else
    {
      var source = WorkspaceNote.decode(current);
      materialized = source;
      boolean pendingBranch = false;
      for (var record : operationHistory.heads())
      {
        String status = new String(record.payload(), java.nio.charset.StandardCharsets.US_ASCII).split(":", -1)[3];
        pendingBranch |= status.equals("pending") || status.endsWith("_pending");
      }
      if (journal.conflict && provenance.conflict)
      {
        if (pendingBranch)
        {
          var draft = WorkspaceMarkdownProvenance.prepareJointPending(snapshot, files, baseline,
              author, target, head, versionHeads, operationHeads);
          pending = draft.pending;
          artifacts = vault.observePendingArtifacts(pending);
          token = draft.review(artifacts, author).reviewId;
          kind = MarkdownJournalReview.Kind.JOINT_PENDING;
        }
        else
        {
          token = WorkspaceMarkdownProvenance.reviewJointSettlement(snapshot, files, baseline,
              author, target, head, versionHeads, operationHeads).reviewId;
          kind = MarkdownJournalReview.Kind.JOINT_TERMINAL;
        }
      }
      else if (journal.conflict)
      {
        if (pendingBranch)
        {
          head = provenance.head;
          pending = WorkspaceMarkdownPendingRecovery.prepare(snapshot, files, baseline,
              target, head, operationHeads);
          materialized = pending.materialized;
          artifacts = vault.observePendingArtifacts(pending);
          token = WorkspaceMarkdownPendingRecovery.receipt(snapshot, pending, artifacts, author).id();
          kind = MarkdownJournalReview.Kind.PENDING;
        }
        else
        {
          token = WorkspaceMarkdownUpdateJournal.settle(snapshot, files, baseline,
              target, author, head, operationHeads).id();
          kind = MarkdownJournalReview.Kind.TERMINAL;
        }
      }
      else
      {
        token = WorkspaceMarkdownProvenance.settle(snapshot, files, baseline,
            author, target, head, versionHeads).id();
        kind = MarkdownJournalReview.Kind.PROVENANCE;
      }
      requireProjectionSource(context, source, current.id());
    }

    if (!files.sameFiles(vault.scan()) || !checkpoint.read().equals(baseline) ||
        (pending != null && !artifacts.equals(vault.observePendingArtifacts(pending))) ||
        (deletion != null && !artifacts.equals(vault.observeDeletionConflict(deletion))))
      throw new IOException("Markdown journal review source changed");
    var fresh = replica.refresh();
    requireRegistered(fresh);
    if (!fresh.history(target, WorkspaceNote.KIND).headIds().equals(Set.of(current.id())) ||
        !fresh.history(WorkspaceMarkdownProvenance.objectId(target),
            WorkspaceMarkdownProvenance.KIND).headIds().equals(versionHeads) ||
        !fresh.history(WorkspaceMarkdownUpdateJournal.objectId(target),
            WorkspaceMarkdownUpdateJournal.KIND).headIds().equals(operationHeads))
      throw new IOException("Markdown journal review history changed");
    ActiveWorkspace.requireCurrent(context, binding);
    // Individual legacy settlement tokens need not include the other
    // journal or the private baseline. The UI review binds those too,
    // together with the actual managed path and exact file hash.
    StringBuilder evidence = new StringBuilder(kind.name()).append('\n').append(token)
        .append('\n').append(current.id()).append('\n').append(baseline.get(target))
        .append('\n').append(new java.util.TreeSet<>(versionHeads))
        .append('\n').append(new java.util.TreeSet<>(operationHeads));
    for (var entry : files.files)
      if (entry.note != null && target.equals(entry.note.id))
        evidence.append('\n').append(entry.path()).append('\n').append(entry.hash);
    String reviewId = WorkspaceRevision.sha256(evidence.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
    return new MarkdownJournalReview(kind, target, head, token, reviewId, materialized,
        versionHeads.size(), operationHeads.size(), artifacts);
  }

  /** No direct publications here: every action retains its existing
   * exact reviewed-token, inventory and registered-history guards. */
  public void applyMarkdownJournalReview(Context context, MarkdownJournalReview reviewed) throws IOException
  {
    if (reviewed == null) throw new IOException("Missing Markdown journal review");
    var fresh = reviewMarkdownJournals(context, reviewed.target);
    if (fresh.kind != reviewed.kind || !fresh.head.equals(reviewed.head) ||
        !fresh.token.equals(reviewed.token) || !fresh.reviewId.equals(reviewed.reviewId))
      throw new IOException("Markdown journal review changed");
    switch (reviewed.kind)
    {
      case PROVENANCE -> settleMarkdownProvenance(context, reviewed.target, reviewed.head, reviewed.token);
      case TERMINAL -> settleMarkdownJournal(context, reviewed.target, reviewed.head, reviewed.token);
      case PENDING -> recoverCompetingMarkdownUpdates(context, reviewed.target, reviewed.head, reviewed.token);
      case JOINT_TERMINAL -> settleJointMarkdownJournals(context, reviewed.target, reviewed.head, reviewed.token);
      case JOINT_PENDING -> settleJointPendingMarkdownJournals(context, reviewed.target, reviewed.head, reviewed.token);
      case DELETE_FINISH, DELETE_CANCEL -> reconcileMarkdownDeletion(context, reviewed.target, reviewed.head, reviewed.token);
    }
  }

  private static void requireMarkdownActive(java.util.function.BooleanSupplier active) throws IOException
  {
    if (active != null) requireActive(active);
  }

  private void requireAutomaticMarkdownCandidate(Context context, WorkspaceReplica.Snapshot snapshot,
      WorkspaceMarkdownInventory files, java.util.Map<UUID, String> projected, UUID target,
      String head, WorkspaceMarkdownInventory.Action action, java.util.function.BooleanSupplier active)
      throws IOException
  {
    if (active == null) return; // manual review retains its existing rules
    requireActive(active);
    if (app.organicmaps.settings.NotesStore.workspaceViewOpen())
      throw new IOException("Note view is open");
    var local = app.organicmaps.settings.NotesStore.workspaceSnapshot(context);
    var localBaseline = new WorkspaceNoteCheckpoint(context, binding.id, device.id()).read();
    for (var candidate : files.automaticCandidates(snapshot, projected, localBaseline, local.notes))
      if (candidate.id.equals(target) && candidate.action == action && candidate.head.id().equals(head))
      {
        requireActive(active);
        return;
      }
    throw new IOException("Automatic Markdown candidate changed");
  }

  /** At most one eligible action per foreground pass. The selected binding
   * must explicitly opt in. Existing body-only shared changes use the
   * journaled stage/backup replacement; creation, moves and conflicts stay manual. */
  public boolean synchronizeMarkdownAutomatically(Context context,
      java.util.function.BooleanSupplier foreground) throws IOException
  {
    java.util.function.BooleanSupplier active = () -> foreground.getAsBoolean() &&
        binding.automaticMarkdownEnabled(context) &&
        !app.organicmaps.settings.NotesStore.workspaceViewOpen();
    if (!active.getAsBoolean() || hasIncomingNoteRemoval()) return false;
    SafWorkspace workspace = binding.open(context);
    if (!workspace.hasMarkdownVault()) return false;
    var vault = workspace.openMarkdownVault();
    var snapshot = workspace.replica().refresh();
    requireRegistered(snapshot);
    var files = vault.scan();
    var baseline = new WorkspaceMarkdownCheckpoint(context, binding.id, device.id()).read();
    var localBaseline = new WorkspaceNoteCheckpoint(context, binding.id, device.id()).read();
    var local = app.organicmaps.settings.NotesStore.workspaceSnapshot(context);
    for (var candidate : files.automaticCandidates(snapshot, baseline, localBaseline, local.notes))
    {
      requireActive(active);
      String head = candidate.head.id();
      switch (candidate.action)
      {
        case CONVERGED -> acknowledgeConvergedMarkdown(context, candidate.id, head, active);
        case RECOVERABLE -> recoverFirstMarkdown(context, candidate.id, head, active);
        case EXTERNAL_CHANGE -> {
          var file = candidate.files.get(0);
          publishExternalMarkdown(context, candidate.id, head, file.path(), file.hash, active);
        }
        case SHARED_CHANGE -> replaceMarkdownBodyAutomatically(context, candidate.id, head, active);
        default -> throw new IOException("Unexpected automatic Markdown action");
      }
      return true;
    }
    return false;
  }

  public WorkspaceNoteSync.Plan previewNoteSync(Context context) throws IOException
  {
    WorkspaceReplica.Snapshot fresh = binding.open(context).replica().refresh();
    requireRegistered(fresh);
    WorkspaceNoteCheckpoint checkpoint = new WorkspaceNoteCheckpoint(context, binding.id, device.id());
    var local = app.organicmaps.settings.NotesStore.workspaceSnapshot(context);
    WorkspaceNoteSync.Plan plan = WorkspaceNoteSync.prepare(fresh, device.id(),
        local.notes, checkpoint.read(), noteDeletionProofs(local));
    ActiveWorkspace.requireCurrent(context, binding);
    return plan;
  }

  /** Reviewed live synchronization. Publish immutable revisions first, then
   * verify current heads, compare-and-apply local catalog, then acknowledge.
   * A crash between catalog and checkpoint is recovered by equality on the next
   * review or reported as a conflict. Only explicit proven local deletion
   * can publish a tombstone. Incoming removal is handed to the foreground UI thread. */
  public WorkspaceSession synchronizeNotes(Context context, String reviewId) throws IOException
  {
    return synchronizeNotes(context, reviewId, () -> true);
  }

  /** Automatic reconciliation uses the same validated plan and commit path as
   * an explicit retry. The foreground generation is checked at each boundary. */
  public WorkspaceSession synchronizeNotesAutomatically(Context context,
      java.util.function.BooleanSupplier active) throws IOException
  {
    return synchronizeNotes(context, null, active);
  }

  /** Separate additive payload pass after ordinary note acknowledgement.
   * No editor is held open during exchange; note sync remains independent. */
  public WorkspaceImageSync.Result synchronizeImagesAutomatically(Context context,
      java.util.function.BooleanSupplier active,String cursor) throws IOException
  {
    WorkspaceImageSync.Guard guard=()->{
      requireActive(active);
      ActiveWorkspace.requireCurrent(context,binding);
      if(app.organicmaps.settings.NotesStore.workspaceViewOpen())
        throw new IOException("Note view is open");
    };
    guard.check();
    SafWorkspace workspace=binding.open(context);
    var snapshot=workspace.replica().refresh();
    requireRegistered(snapshot);
    var checkpoint=new WorkspaceNoteCheckpoint(context,binding.id,device.id());
    var acknowledged=checkpoint.read();
    var local=app.organicmaps.settings.NotesStore.workspaceSnapshot(context).notes;
    Set<String> refs=WorkspaceImageSync.references(snapshot,acknowledged,local);
    guard.check();
    if(refs.isEmpty()) return new WorkspaceImageSync.Result(0,0,0,0,null,false);
    var store=new MarkdownImageStore(new java.io.File(context.getNoBackupFilesDir(),"exploresense-notes"));
    var shared=new SafWorkspaceImages(context,workspace,guard);
    WorkspaceImageSync.Store localStore=new WorkspaceImageSync.Store()
    {
      @Override public byte[] read(String ref) throws IOException { return store.readIfPresent(ref); }
      @Override public void put(String ref,byte[] bytes) throws IOException
      {
        guard.check();
        if(!ref.equals(MarkdownImageStore.reference(bytes))) throw new IOException("Image identity mismatch");
        if(!ref.equals(store.put(bytes))) throw new IOException("Local image installation failed");
      }
    };
    WorkspaceImageSync.ReferenceGuard authorization=ref->{
      guard.check();
      var fresh=workspace.replica().refresh();
      requireRegistered(fresh);
      if(!checkpoint.read().equals(acknowledged))
        throw new IOException("Note acknowledgement changed");
      var current=app.organicmaps.settings.NotesStore.workspaceSnapshot(context).notes;
      if(!WorkspaceImageSync.references(fresh,acknowledged,current).contains(ref))
        throw new IOException("Image reference no longer authorized");
      guard.check();
      if(!checkpoint.read().equals(acknowledged))
        throw new IOException("Note acknowledgement changed");
    };
    var result=WorkspaceImageSync.reconcile(refs,localStore,shared,guard,authorization,cursor,8);
    shared.verifyInventory();
    if(!checkpoint.read().equals(acknowledged)) throw new IOException("Note acknowledgement changed");
    guard.check();
    return result;
  }

  private static void requireActive(java.util.function.BooleanSupplier active) throws IOException
  {
    if (!active.getAsBoolean()) throw new IOException("Synchronization deferred");
  }

  private WorkspaceSession synchronizeNotes(Context context, String reviewId,
      java.util.function.BooleanSupplier active) throws IOException
  {
    requireActive(active);
    if (app.organicmaps.settings.NotesStore.workspaceViewOpen())
    {
      WorkspaceNoteSyncStatus.deferred(binding);
      return this;
    }
    WorkspaceReplica replica = binding.open(context).replica();
    WorkspaceReplica.Snapshot fresh = replica.refresh();
    requireRegistered(fresh);
    WorkspaceNoteCheckpoint checkpoint = new WorkspaceNoteCheckpoint(context, binding.id, device.id());
    java.util.Map<UUID, String> baseline = checkpoint.read();
    var localSnapshot = app.organicmaps.settings.NotesStore.workspaceSnapshot(context);
    List<WorkspaceNote> local = localSnapshot.notes;
    var proofs = noteDeletionProofs(localSnapshot);
    WorkspaceNoteSync.Plan plan = WorkspaceNoteSync.prepare(fresh, device.id(), local, baseline, proofs);
    if (reviewId != null && !plan.reviewId.equals(reviewId)) throw new IOException("Notes changed since preview");
    // Avoid a second full scan and a catalog write when there is nothing to apply.
    if (plan.publications.isEmpty() && plan.imports.isEmpty() && plan.acknowledged.equals(baseline))
    {
      ActiveWorkspace.requireCurrent(context, binding);
      requireActive(active);
      var cleanup = acknowledgedDeletionEvidence(fresh, plan, localSnapshot);
      if (!cleanup.isEmpty())
        ActiveWorkspace.withCurrent(context, binding, () -> {
          requireActive(active);
          if (!checkpoint.read().equals(baseline)) throw new IOException("Note baseline changed");
          app.organicmaps.settings.NotesStore.clearAcknowledgedDeletions(context, cleanup);
        });
      return noteSyncResult(fresh, plan, baseline);
    }
    for (WorkspaceRevision revision : plan.publications)
    {
      requireActive(active);
      ActiveWorkspace.requireCurrent(context, binding);
      if (revision.deleted())
      {
        if (app.organicmaps.settings.NotesStore.workspaceViewOpen() ||
            !checkpoint.read().equals(baseline) ||
            !java.util.Objects.equals(proofs.get(revision.objectId()),
                noteDeletionProofs(app.organicmaps.settings.NotesStore.workspaceSnapshot(context)).get(revision.objectId())))
          throw new IOException("Note deletion evidence changed");
        // A fresh shared scan catches an edit that arrived since planning.
        WorkspaceReplica.Snapshot beforeDelete = replica.refresh();
        requireRegistered(beforeDelete);
        WorkspaceHistory history = beforeDelete.history(revision.objectId(), WorkspaceNote.KIND);
        if (history.state() != WorkspaceHistory.State.LIVE || !history.headIds().equals(revision.parents()))
          throw new IOException("Note deletion head changed");
        beforeDelete.requireCapacity(List.of(revision));
        requireActive(active);
        ActiveWorkspace.requireCurrent(context, binding);
        if (app.organicmaps.settings.NotesStore.workspaceViewOpen() ||
            !checkpoint.read().equals(baseline) ||
            !java.util.Objects.equals(proofs.get(revision.objectId()),
                noteDeletionProofs(app.organicmaps.settings.NotesStore.workspaceSnapshot(context)).get(revision.objectId())))
          throw new IOException("Note deletion evidence changed");
      }
      replica.publish(revision);
    }
    requireActive(active);
    WorkspaceReplica.Snapshot verified = replica.refresh();
    requireRegistered(verified);
    if (!WorkspaceNoteSync.verified(verified, plan)) throw new IOException("Note heads changed");
    ActiveWorkspace.withCurrent(context, binding, () -> {
      requireActive(active);
      if (!checkpoint.read().equals(baseline)) throw new IOException("Note baseline changed");
      app.organicmaps.settings.NotesStore.applyWorkspaceImports(context, local, plan.imports);
      checkpoint.write(baseline, plan.acknowledged);
      // A failure here leaves the durable checkpoint intact. The next
      // no-op scan can retry removing the same evidence.
      requireActive(active);
      app.organicmaps.settings.NotesStore.clearAcknowledgedDeletions(context,
          acknowledgedDeletionEvidence(verified, plan, localSnapshot));
    });
    return noteSyncResult(verified, plan, baseline);
  }

  /** Only a fully acknowledged, sole current tombstone in this workspace
   * makes local deletion evidence redundant. Keep unresolved or foreign
   * evidence, including absent notes that never reached shared history. */
  private List<app.organicmaps.settings.NotesStore.DeletionEvidence> acknowledgedDeletionEvidence(
      WorkspaceReplica.Snapshot snapshot, WorkspaceNoteSync.Plan plan,
      app.organicmaps.settings.NotesStore.WorkspaceSnapshot local)
  {
    var cleanup = new java.util.ArrayList<app.organicmaps.settings.NotesStore.DeletionEvidence>();
    if (!snapshot.sharedComplete()) return cleanup;
    for (var evidence : local.deletions)
    {
      if (!binding.id.equals(evidence.workspaceId)) continue;
      String acknowledged = plan.acknowledged.get(evidence.noteId);
      if (acknowledged == null) continue;
      WorkspaceHistory history = snapshot.history(evidence.noteId, WorkspaceNote.KIND);
      if (history.state() == WorkspaceHistory.State.DELETED &&
          history.headIds().equals(Set.of(acknowledged)))
        cleanup.add(evidence);
    }
    return cleanup;
  }

  private WorkspaceSession noteSyncResult(WorkspaceReplica.Snapshot snapshot,
      WorkspaceNoteSync.Plan plan, java.util.Map<UUID, String> baseline) throws IOException
  {
    WorkspaceNoteSync.Entry removal = plan.firstRemoval();
    if (removal == null)
    {
      WorkspaceNoteSyncStatus.success(binding, plan.conflicts());
      return new WorkspaceSession(binding, device, snapshot, ownershipEpoch);
    }
    WorkspaceNoteSyncStatus.deferred(binding);
    return new WorkspaceSession(binding, device, snapshot, ownershipEpoch, removal, baseline.get(removal.id));
  }

  public boolean hasIncomingNoteRemoval() { return incomingRemoval != null; }

  /** Only a freshly verified storage-thread scan may supply this candidate.
   * The UI thread checks binding and the original local checkpoint again,
   * and the catalog compares exact saved contents before and after unlink.
   * Shared-folder synchronization is not a distributed transaction. */
  public void applyIncomingNoteRemoval(Context context) throws IOException
  {
    if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper())
      throw new IOException("Note removal requires main thread");
    if (incomingRemoval == null || removalBaseline == null ||
        incomingRemoval.action != WorkspaceNoteSync.Action.REMOVE ||
        incomingRemoval.local == null || incomingRemoval.remote.size() != 1 ||
        !incomingRemoval.remote.get(0).deleted())
      throw new IOException("No verified incoming removal");
    ActiveWorkspace.withCurrent(context, binding, () -> {
      var checkpoint = new WorkspaceNoteCheckpoint(context, binding.id, device.id());
      if (!removalBaseline.equals(checkpoint.read().get(incomingRemoval.id)))
        throw new IOException("Note removal baseline changed");
      app.organicmaps.settings.NotesStore.applyWorkspaceRemoval(context, incomingRemoval.local);
    });
    // The following fresh storage scan acknowledges only actual local absence.
    // No acknowledgement is written before the catalog commit.
  }

  /** Resolve one reviewed conflict. Publish preservation branches/copies before
   * the final resolution, then compare-and-apply the local catalog. */
  public WorkspaceSession resolveNote(Context context, String reviewed, WorkspaceNote chosen,
                                      boolean keepAll) throws IOException
  {
    if (app.organicmaps.settings.NotesStore.workspaceViewOpen())
      throw new IOException("Note view is open");
    WorkspaceReplica replica = binding.open(context).replica();
    WorkspaceReplica.Snapshot fresh = replica.refresh();
    requireRegistered(fresh);
    WorkspaceNoteCheckpoint checkpoint = new WorkspaceNoteCheckpoint(context, binding.id, device.id());
    java.util.Map<UUID, String> baseline = checkpoint.read();
    var localSnapshot = app.organicmaps.settings.NotesStore.workspaceSnapshot(context);
    List<WorkspaceNote> local = localSnapshot.notes;
    WorkspaceNoteResolution.Plan plan = WorkspaceNoteResolution.prepare(fresh, device.id(), local,
        baseline, reviewed, chosen, keepAll, noteDeletionProofs(localSnapshot));
    for (WorkspaceRevision revision : plan.publications)
    {
      ActiveWorkspace.requireCurrent(context, binding);
      replica.publish(revision);
    }
    WorkspaceReplica.Snapshot verified = replica.refresh();
    requireRegistered(verified);
    if (!WorkspaceNoteResolution.verified(verified, plan)) throw new IOException("Resolution heads changed");
    ActiveWorkspace.withCurrent(context, binding, () -> {
      if (!checkpoint.read().equals(baseline)) throw new IOException("Note baseline changed");
      app.organicmaps.settings.NotesStore.applyWorkspaceImports(context, local, plan.imports);
      checkpoint.write(baseline, plan.acknowledged);
    });
    var after = app.organicmaps.settings.NotesStore.workspaceSnapshot(context);
    WorkspaceNoteSyncStatus.success(binding, WorkspaceNoteSync.prepare(verified, device.id(),
        after.notes, checkpoint.read(), noteDeletionProofs(after)).conflicts());
    return new WorkspaceSession(binding, device, verified, ownershipEpoch);
  }

  /** Explicit choice to delete a conflicted note. Preserve all reviewed
   * versions in immutable history; materialize deletion via the ordinary
   * foreground pipeline, not the settings storage executor. */
  public WorkspaceSession resolveNoteDeletion(Context context, String reviewed, UUID target) throws IOException
  {
    if (app.organicmaps.settings.NotesStore.workspaceViewOpen())
      throw new IOException("Note view is open");
    WorkspaceReplica replica = binding.open(context).replica();
    WorkspaceReplica.Snapshot fresh = replica.refresh();
    requireRegistered(fresh);
    WorkspaceNoteCheckpoint checkpoint = new WorkspaceNoteCheckpoint(context, binding.id, device.id());
    var baseline = checkpoint.read();
    var local = app.organicmaps.settings.NotesStore.workspaceSnapshot(context);
    var proofs = noteDeletionProofs(local);
    var plan = WorkspaceNoteResolution.prepareDeletion(fresh, device.id(), local.notes, baseline,
        reviewed, target, proofs);
    for (WorkspaceRevision revision : plan.publications)
    {
      ActiveWorkspace.requireCurrent(context, binding);
      if (!checkpoint.read().equals(baseline) ||
          !noteDeletionProofs(app.organicmaps.settings.NotesStore.workspaceSnapshot(context)).equals(proofs))
        throw new IOException("Note deletion review changed");
      app.organicmaps.settings.NotesStore.applyWorkspaceImports(context, local.notes, List.of());
      replica.publish(revision);
    }
    WorkspaceReplica.Snapshot verified = replica.refresh();
    requireRegistered(verified);
    if (!WorkspaceNoteResolution.verifiedDeletion(verified, plan))
      throw new IOException("Deletion resolution heads changed");
    ActiveWorkspace.withCurrent(context, binding, () -> {
      if (!checkpoint.read().equals(baseline) ||
          !noteDeletionProofs(app.organicmaps.settings.NotesStore.workspaceSnapshot(context)).equals(proofs))
        throw new IOException("Note deletion review changed");
      app.organicmaps.settings.NotesStore.applyWorkspaceImports(context, local.notes, List.of());
      // An existing local note is acknowledged only at its exact preserved
      // live parent. The tombstone is acknowledged after actual removal.
      checkpoint.write(baseline, plan.acknowledged);
    });
    var after = app.organicmaps.settings.NotesStore.workspaceSnapshot(context);
    var next = WorkspaceNoteSync.prepare(verified, device.id(), after.notes, checkpoint.read(),
        noteDeletionProofs(after));
    if (next.firstRemoval() != null) WorkspaceNoteSyncStatus.deferred(binding);
    else WorkspaceNoteSyncStatus.success(binding, next.conflicts());
    return new WorkspaceSession(binding, device, verified, ownershipEpoch);
  }

  public WorkspaceSession rename(Context context, String name) throws IOException
  {
    binding.open(context).renameDevice(name);
    return load(context, binding, name);
  }

  /** Retry interrupted immutable publications automatically. Restoring an
   * immutable history record is not a logical undelete. Never invent a revision. */
  public WorkspaceSession retryKnownAutomatically(Context context,
      java.util.function.BooleanSupplier active) throws IOException
  {
    requireActive(active);
    WorkspaceReplica replica = binding.open(context).replica();
    WorkspaceReplica.Snapshot fresh = replica.refresh();
    replica.retryMissingKnown(fresh, 16, () -> {
      if (!active.getAsBoolean()) return false;
      try { ActiveWorkspace.requireCurrent(context, binding); return true; }
      catch (IOException ex) { return false; }
    });
    requireActive(active);
    return load(context, binding, device.name());
  }

  /** User explicitly restores missing immutable records to the same workspace. */
  public WorkspaceSession retryKnown(Context context) throws IOException
  {
    WorkspaceReplica replica = binding.open(context).replica();
    WorkspaceReplica.Snapshot fresh = replica.refresh();
    for (String id : missingKnown)
      if (fresh.missingFromShared().contains(id)) replica.retryKnown(id);
    return load(context, binding, device.name());
  }

  /** Only additive user actions are exposed at this integration checkpoint.
   * Check exact reviewed heads again before appending, never overwrite a conflict. */
  public WorkspaceSession synchronize(Context context, ResourceInventory.Entry entry, boolean all) throws IOException
  {
    if (!inventory.complete() || !inventory.entries().contains(entry) ||
        entry.evaluation.state() != ResourceIntent.State.READY)
      throw new IOException("Resource not ready");
    WorkspaceReplica replica = binding.open(context).replica();
    WorkspaceReplica.Snapshot fresh = replica.refresh();
    if (!fresh.sharedComplete()) throw new IOException("Workspace inventory incomplete");
    List<WorkspaceRevision> revisions = fresh.revisionsFor(entry.key.id(), ResourceIntent.KIND);
    ResourceIntent.Evaluation current = ResourceIntent.evaluate(entry.key, revisions);
    if (current.state() != ResourceIntent.State.READY || !current.heads().equals(entry.evaluation.heads()))
      throw new IOException("Resource changed; refresh");
    ResourceScope scope = current.scope();
    if (all ? !scope.equals(ResourceScope.all()) : !scope.wants(device.id()))
    {
      ResourceIntent.Action action = all ? ResourceIntent.Action.SYNC_ALL : ResourceIntent.Action.SYNC_HERE;
      replica.publish(ResourceIntent.operation(entry.key, action).append(device.id(), revisions));
    }
    return load(context, binding, device.name());
  }

  /** Adopt an explicitly selected existing map. Never overwrite an existing
   * intent, including a removed or excluded map. Caller validates the local map. */
  public WorkspaceSession adoptMap(Context context, ResourceIntent.Key key, boolean all) throws IOException
  {
    if (!inventory.complete() || !MapResourceAdapter.PROVIDER.equals(key.provider) ||
        !MapResourceAdapter.TYPE.equals(key.type))
      throw new IOException("Map not ready for adoption");
    WorkspaceReplica replica = binding.open(context).replica();
    WorkspaceReplica.Snapshot fresh = replica.refresh();
    if (!fresh.sharedComplete() || !fresh.revisionsFor(key.id(), ResourceIntent.KIND).isEmpty())
      throw new IOException("Resource changed; refresh");
    ResourceIntent.Action action = all ? ResourceIntent.Action.SYNC_ALL : ResourceIntent.Action.SYNC_HERE;
    replica.publish(ResourceIntent.operation(key, action).append(device.id(), java.util.Collections.emptyList()));
    return load(context, binding, device.name());
  }

  /** Explicit downloader request; register all selected leaf intents before
   * enqueueing any payload. A failed publication is never silently rolled back. */
  public WorkspaceSession requestMaps(Context context, List<ResourceIntent.Key> keys, boolean all) throws IOException
  {
    WorkspaceReplica replica = binding.open(context).replica();
    WorkspaceReplica.Snapshot fresh = replica.refresh();
    for (WorkspaceRevision change : WorkspaceDownloadBatch.prepare(fresh, device.id(), keys, all))
    {
      ActiveWorkspace.requireCurrent(context, binding);
      replica.publish(change);
    }
    WorkspaceSession result = load(context, binding, device.name());
    if (!WorkspaceDownloadBatch.approved(result.inventory, device.id(), keys, all))
      throw new IOException("Map scope changed during publication");
    return result;
  }

  /** Publish the reviewed removal intent only; no native side effects here. */
  public WorkspaceSession remove(Context context, ResourceInventory.Entry entry, ResourceRemoval.Mode mode,
                                 Set<UUID> selected) throws IOException
  {
    if (!inventory.complete() || !inventory.entries().contains(entry) ||
        entry.evaluation.state() != ResourceIntent.State.READY)
      throw new IOException("Resource not ready");
    WorkspaceReplica replica = binding.open(context).replica();
    WorkspaceReplica.Snapshot fresh = replica.refresh();
    if (!fresh.sharedComplete()) throw new IOException("Workspace inventory incomplete");
    List<WorkspaceRevision> revisions = fresh.revisionsFor(entry.key.id(), ResourceIntent.KIND);
    ResourceIntent.Evaluation current = ResourceIntent.evaluate(entry.key, revisions);
    if (current.state() != ResourceIntent.State.READY || !current.heads().equals(entry.evaluation.heads()))
      throw new IOException("Resource changed; refresh");
    Set<UUID> knownDevices = new HashSet<>();
    for (WorkspaceDeviceRecord.Entry record : WorkspaceDeviceRecord.entries(fresh))
    {
      if (record.state != WorkspaceHistory.State.LIVE)
        throw new IOException("Device registry conflict");
      knownDevices.add(record.id);
    }
    if (!knownDevices.contains(device.id())) throw new IOException("Current device not registered");
    if (mode == ResourceRemoval.Mode.SELECTED)
    {
      Set<UUID> reviewed = new HashSet<>();
      for (WorkspaceDeviceRecord.Entry record : devices) reviewed.add(record.id);
      if (!reviewed.equals(knownDevices)) throw new IOException("Device list changed; refresh");
    }
    ResourceIntent operation = ResourceRemoval.operation(entry.key, mode, selected, knownDevices);
    ActiveWorkspace.requireCurrent(context, binding);
    replica.publish(operation.append(device.id(), revisions));
    return load(context, binding, device.name());
  }

  /** Validate all reviewed map heads before writing a batch of removal requests.
   * For previously unregistered leaves an explicit removal is also an intent.
   * Partial publication is possible and is never hidden or rolled back. */
  public WorkspaceSession removeMaps(Context context, List<ResourceIntent.Key> keys,
                                     ResourceRemoval.Mode mode, Set<UUID> selected) throws IOException
  {
    if (!inventory.complete() || keys.isEmpty() || keys.size() > WorkspaceDownloadBatch.MAX_MAPS)
      throw new IOException("Invalid removal batch");
    WorkspaceReplica replica = binding.open(context).replica();
    WorkspaceReplica.Snapshot fresh = replica.refresh();
    if (!fresh.sharedComplete()) throw new IOException("Workspace inventory incomplete");
    Set<UUID> registered = new HashSet<>(), reviewedDevices = new HashSet<>();
    for (WorkspaceDeviceRecord.Entry record : devices) reviewedDevices.add(record.id);
    for (WorkspaceDeviceRecord.Entry record : WorkspaceDeviceRecord.entries(fresh))
    {
      if (record.state != WorkspaceHistory.State.LIVE) throw new IOException("Device registry conflict");
      registered.add(record.id);
    }
    if (!registered.contains(device.id()) ||
        (mode == ResourceRemoval.Mode.SELECTED && !registered.equals(reviewedDevices)))
      throw new IOException("Device list changed");
    List<WorkspaceRevision> changes = WorkspaceRemovalBatch.prepare(inventory, fresh, device.id(),
        keys, mode, selected, registered);
    for (WorkspaceRevision change : changes)
    {
      ActiveWorkspace.requireCurrent(context, binding);
      replica.publish(change);
    }
    WorkspaceSession result = load(context, binding, device.name());
    if (!WorkspaceRemovalBatch.approved(result.inventory, changes))
      throw new IOException("Removal batch not fully verified");
    return result;
  }

  /** Refresh and verify an exact removal command explicitly reviewed on this device. */
  public WorkspaceSession reviewRemoval(Context context, ResourceInventory.Entry entry, String directive)
      throws IOException
  {
    if (!inventory.complete() || !inventory.entries().contains(entry) ||
        directive == null || !directive.equals(entry.removalDirective(device.id())))
      throw new IOException("Removal not reviewed");
    WorkspaceSession fresh = load(context, binding, device.name());
    ResourceInventory.Entry match = fresh.removalEntry(entry.key, directive);
    if (match == null || !match.evaluation.heads().equals(entry.evaluation.heads()))
      throw new IOException("Removal changed; refresh");
    return fresh;
  }

  public ResourceInventory.Entry removalEntry(ResourceIntent.Key key, String directive) throws IOException
  {
    if (!inventory.complete() || directive == null) return null;
    boolean registered = false;
    for (WorkspaceDeviceRecord.Entry record : devices)
      if (record.id.equals(device.id()) && record.state == WorkspaceHistory.State.LIVE)
        registered = true;
    if (!registered) return null;
    for (ResourceInventory.Entry entry : inventory.entries())
      if (key.equals(entry.key) && directive.equals(entry.removalDirective(device.id()))) return entry;
    return null;
  }

  public WorkspaceSession mergeAdditions(Context context, ResourceInventory.Entry entry) throws IOException
  {
    if (!inventory.complete() || !inventory.entries().contains(entry) || !entry.evaluation.canMergeAdditions())
      throw new IOException("Resource not mergeable");
    WorkspaceReplica replica = binding.open(context).replica();
    WorkspaceReplica.Snapshot fresh = replica.refresh();
    List<WorkspaceRevision> revisions = fresh.revisionsFor(entry.key.id(), ResourceIntent.KIND);
    ResourceIntent.Evaluation current = ResourceIntent.evaluate(entry.key, revisions);
    if (!fresh.sharedComplete() || !current.heads().equals(entry.evaluation.heads()) || !current.canMergeAdditions())
      throw new IOException("Resource changed; refresh");
    replica.publish(ResourceIntent.merge(entry.key, revisions));
    return load(context, binding, device.name());
  }
}
