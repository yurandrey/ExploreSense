package app.organicmaps.workspace;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

/** Portable download intent; no URLs, file paths, payloads or device-local progress.
 * A provider adapter must separately validate and resolve every resource key. */
public final class ResourceIntent
{
  public static final String KIND = "resource";
  private static final int MAGIC = 0x45534931; // ESI1
  // A deterministic synthetic author is reserved for automatic merge only.
  private static final UUID MERGE_AUTHOR = new UUID(0, 0);
  public enum Action { SYNC_ALL, SYNC_HERE, REMOVE_HERE, REMOVE_ALL, RETAIN_ONLY, RESOLVE, MERGE_ADDITIONS }
  public enum State { READY, INCOMPLETE, CONFLICT }

  public static final class Key
  {
    public final String provider, type, resource;
    public Key(String provider, String type, String resource)
    {
      if (provider == null || !provider.matches("[a-z][a-z0-9_-]{0,63}") ||
          type == null || !type.matches("[a-z][a-z0-9_-]{0,31}") ||
          resource == null || resource.isEmpty() || resource.length() > 512 ||
          !resource.equals(resource.trim()) || !StandardCharsets.UTF_8.newEncoder().canEncode(resource) ||
          resource.contains("://") || resource.indexOf('\\') >= 0)
        throw new IllegalArgumentException("Invalid resource key");
      for (int i = 0; i < resource.length(); i++)
        if (Character.isISOControl(resource.charAt(i))) throw new IllegalArgumentException("Invalid resource key");
      this.provider = provider;
      this.type = type;
      this.resource = resource;
    }

    public UUID id()
    {
      String hash = WorkspaceRevision.sha256(("ExploreSense-resource-v1\n" + provider + "\n" +
          type + "\n" + resource).getBytes(StandardCharsets.UTF_8));
      return UUID.fromString(hash.substring(0, 8) + "-" + hash.substring(8, 12) + "-" +
          hash.substring(12, 16) + "-" + hash.substring(16, 20) + "-" + hash.substring(20, 32));
    }
    @Override public boolean equals(Object other)
    {
      return other instanceof Key key && provider.equals(key.provider) &&
          type.equals(key.type) && resource.equals(key.resource);
    }
    @Override public int hashCode() { return Objects.hash(provider, type, resource); }
  }

  private final Key key;
  private final Action action;
  // Only RETAIN_ONLY and RESOLVE carry a replacement scope.
  private final ResourceScope replacement;

  private ResourceIntent(Key key, Action action, ResourceScope replacement)
  {
    this.key = Objects.requireNonNull(key);
    this.action = Objects.requireNonNull(action);
    if ((action == Action.RETAIN_ONLY || action == Action.RESOLVE) != (replacement != null) ||
        (action == Action.RETAIN_ONLY && replacement.isGlobal()))
      throw new IllegalArgumentException("Invalid replacement scope");
    this.replacement = replacement;
  }

  public static ResourceIntent operation(Key key, Action action)
  {
    if (action == Action.RESOLVE || action == Action.MERGE_ADDITIONS || action == Action.RETAIN_ONLY)
      throw new IllegalArgumentException("Use explicit scope or merge API");
    return new ResourceIntent(key, action, null);
  }

  public static ResourceIntent retain(Key key, Collection<UUID> devices)
  {
    return new ResourceIntent(key, Action.RETAIN_ONLY, ResourceScope.only(devices));
  }

  private byte[] encode()
  {
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    try (DataOutputStream out = new DataOutputStream(bytes))
    {
      out.writeInt(MAGIC);
      out.writeUTF(key.provider);
      out.writeUTF(key.type);
      out.writeUTF(key.resource);
      out.writeUTF(action.name());
      if (replacement != null)
      {
        out.writeBoolean(replacement.isGlobal());
        out.writeShort(replacement.deviceIds().size());
        for (UUID id : replacement.deviceIds())
        {
          out.writeLong(id.getMostSignificantBits());
          out.writeLong(id.getLeastSignificantBits());
        }
      }
    }
    catch (IOException ex) { throw new IllegalStateException(ex); }
    return bytes.toByteArray();
  }

  /** Discover the key from a portable record, without trusting it as a URL or path. */
  public static Key keyOf(WorkspaceRevision revision) throws IOException
  {
    if (!KIND.equals(revision.kind()) || revision.deleted())
      throw new IOException("Wrong resource revision");
    byte[] bytes = revision.payload();
    if (bytes.length > 70000) throw new IOException("Resource metadata limit");
    try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes)))
    {
      if (in.readInt() != MAGIC) throw new IOException("Unknown resource operation format");
      Key key = new Key(in.readUTF(), in.readUTF(), in.readUTF());
      decode(key, revision);
      return key;
    }
    catch (IllegalArgumentException ex) { throw new IOException("Invalid resource key", ex); }
  }

  private static ResourceIntent decode(Key expected, WorkspaceRevision revision) throws IOException
  {
    if (!expected.id().equals(revision.objectId()) || !KIND.equals(revision.kind()) || revision.deleted())
      throw new IOException("Wrong resource revision");
    byte[] bytes = revision.payload();
    if (bytes.length > 70000) throw new IOException("Resource metadata limit");
    try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes)))
    {
      if (in.readInt() != MAGIC) throw new IOException("Unknown resource operation format");
      Key key = new Key(in.readUTF(), in.readUTF(), in.readUTF());
      if (!expected.equals(key)) throw new IOException("Resource key mismatch");
      Action action = Action.valueOf(in.readUTF());
      if ((action == Action.MERGE_ADDITIONS) != MERGE_AUTHOR.equals(revision.authorId()))
        throw new IOException("Invalid resource operation author");
      ResourceScope scope = null;
      if (action == Action.RETAIN_ONLY || action == Action.RESOLVE)
      {
        boolean global = in.readBoolean();
        int count = in.readUnsignedShort();
        if (count > 4096) throw new IOException("Device limit");
        Set<UUID> ids = new TreeSet<>();
        for (int i = 0; i < count; i++)
          if (!ids.add(new UUID(in.readLong(), in.readLong()))) throw new IOException("Duplicate device");
        scope = global ? ResourceScope.globalExcept(ids) : ResourceScope.only(ids);
      }
      ResourceIntent result = new ResourceIntent(key, action, scope);
      if (!Arrays.equals(bytes, result.encode())) throw new IOException("Noncanonical resource operation");
      return result;
    }
    catch (IllegalArgumentException ex) { throw new IOException("Invalid resource operation", ex); }
  }

  private ResourceScope apply(ResourceScope before, UUID author)
  {
    switch (action)
    {
      case SYNC_ALL: return before.synchronizeAll();
      case SYNC_HERE: return before.synchronizeHere(author);
      case REMOVE_HERE: return before.removeHere(author);
      case REMOVE_ALL: return ResourceScope.removed();
      case RETAIN_ONLY: return replacement;
      default: throw new IllegalArgumentException("Not a single-parent operation");
    }
  }

  public static final class Evaluation
  {
    private final State state;
    private final ResourceScope scope;
    private final Set<String> heads;
    private final boolean additiveMerge;
    private Evaluation(State state, ResourceScope scope, Set<String> heads, boolean additiveMerge)
    {
      this.state = state;
      this.scope = scope;
      this.heads = Collections.unmodifiableSet(new TreeSet<>(heads));
      this.additiveMerge = additiveMerge;
    }
    public State state() { return state; }
    public Set<String> heads() { return heads; }
    public boolean canMergeAdditions() { return additiveMerge; }
    /** Incomplete or conflicted histories never authorize download or deletion. */
    public ResourceScope scope()
    {
      if (state != State.READY) throw new IllegalStateException("Resource history needs reconciliation");
      return scope;
    }
  }

  private static ResourceScope mergeAdditions(Set<String> heads, Map<String, WorkspaceRevision> records,
      Map<String, ResourceIntent> operations, Map<String, ResourceScope> scopes)
  {
    if (heads.size() < 2) return null;
    Set<String> common = null;
    List<ResourceScope> branches = new ArrayList<>();
    for (String id : heads)
    {
      WorkspaceRevision record = records.get(id);
      if (record == null || operations.get(id).action != Action.SYNC_HERE || record.parents().size() > 1)
        return null;
      if (common == null) common = record.parents();
      else if (!common.equals(record.parents())) return null;
      branches.add(scopes.get(id));
    }
    ResourceScope base = common.isEmpty() ? ResourceScope.removed() : scopes.get(common.iterator().next());
    try { return ResourceScope.mergeDeviceAdditions(base, branches); }
    catch (IllegalArgumentException ex) { return null; }
  }

  /** Evaluate every operation, not just the most recent record. Parent provenance
   * determines what may be automatically merged; clocks never choose a winner. */
  public static Evaluation evaluate(Key key, Collection<WorkspaceRevision> input) throws IOException
  {
    WorkspaceHistory history = new WorkspaceHistory(key.id(), KIND, input);
    Map<String, WorkspaceRevision> records = new HashMap<>();
    Map<String, ResourceIntent> operations = new HashMap<>();
    Map<String, List<String>> children = new HashMap<>();
    Map<String, Integer> remaining = new HashMap<>();
    Map<String, ResourceScope> scopes = new HashMap<>();
    java.util.ArrayDeque<String> ready = new java.util.ArrayDeque<>();
    for (WorkspaceRevision r : input)
    {
      records.put(r.id(), r);
      operations.put(r.id(), decode(key, r));
    }
    if (history.state() == WorkspaceHistory.State.INCOMPLETE)
      return new Evaluation(State.INCOMPLETE, null, history.headIds(), false);
    for (WorkspaceRevision r : records.values())
    {
      remaining.put(r.id(), r.parents().size());
      if (r.parents().isEmpty()) ready.add(r.id());
      for (String parent : r.parents()) children.computeIfAbsent(parent, id -> new ArrayList<>()).add(r.id());
    }
    while (!ready.isEmpty())
    {
      String id = ready.remove();
      WorkspaceRevision r = records.get(id);
      ResourceIntent op = operations.get(id);
      ResourceScope scope;
      if (op.action == Action.RESOLVE || op.action == Action.MERGE_ADDITIONS)
      {
        if (r.parents().size() < 2) throw new IOException("Resolution needs multiple parents");
        scope = op.action == Action.RESOLVE ? op.replacement :
            mergeAdditions(r.parents(), records, operations, scopes);
        if (scope == null) throw new IOException("Invalid automatic merge provenance");
      }
      else
      {
        if (r.parents().size() > 1) throw new IOException("Operation needs one parent");
        ResourceScope base = r.parents().isEmpty() ? ResourceScope.removed() :
            scopes.get(r.parents().iterator().next());
        scope = op.apply(base, r.authorId());
      }
      scopes.put(id, scope);
      for (String child : children.getOrDefault(id, Collections.emptyList()))
        if (remaining.merge(child, -1, Integer::sum) == 0) ready.add(child);
    }
    if (scopes.size() != records.size()) throw new IOException("Invalid resource history graph");
    Set<String> heads = history.headIds();
    if (heads.isEmpty()) return new Evaluation(State.READY, ResourceScope.removed(), heads, false);
    if (heads.size() == 1) return new Evaluation(State.READY, scopes.get(heads.iterator().next()), heads, false);
    return new Evaluation(State.CONFLICT, null, heads, mergeAdditions(heads, records, operations, scopes) != null);
  }

  /** Identify an explicit destructive intent which still applies to this device.
   * Mere exclusion from a finite scope, or absence of a local file, is not
   * authorization. A directive is evidence only; a device-local execution ledger,
   * fresh binding/history validation and provider safety checks are still required.
   * A conflict resolution alone cannot authorize physical deletion. */
  public static String removalDirective(Key key, Collection<WorkspaceRevision> input, UUID device) throws IOException
  {
    Objects.requireNonNull(device);
    Evaluation evaluation = evaluate(key, input);
    if (evaluation.state() != State.READY || evaluation.heads().isEmpty() || evaluation.scope().wants(device))
      return null;
    Map<String, WorkspaceRevision> records = new HashMap<>();
    for (WorkspaceRevision revision : input) records.put(revision.id(), revision);
    String id = evaluation.heads().iterator().next();
    while (id != null)
    {
      WorkspaceRevision revision = records.get(id);
      if (revision == null) throw new IOException("Missing removal ancestor");
      ResourceIntent op = decode(key, revision);
      switch (op.action)
      {
        case REMOVE_ALL:
          return id;
        case RETAIN_ONLY:
          return op.replacement.wants(device) ? null : id;
        case REMOVE_HERE:
          if (revision.authorId().equals(device)) return id;
          break;
        case SYNC_ALL:
        case RESOLVE:
          return null;
        case SYNC_HERE:
          if (revision.authorId().equals(device)) return null;
          break;
        case MERGE_ADDITIONS:
          // evaluate() already proved direct SYNC_HERE siblings on one base.
          // An excluded device cannot have been re-added by those operations.
          WorkspaceRevision branch = records.get(revision.parents().iterator().next());
          id = branch.parents().isEmpty() ? null : branch.parents().iterator().next();
          continue;
      }
      id = revision.parents().isEmpty() ? null : revision.parents().iterator().next();
    }
    return null;
  }

  public WorkspaceRevision append(UUID author, Collection<WorkspaceRevision> input) throws IOException
  {
    if (MERGE_AUTHOR.equals(author)) throw new IOException("Reserved author");
    Evaluation current = evaluate(key, input);
    if (current.state != State.READY) throw new IOException("Resource history needs reconciliation");
    return new WorkspaceRevision(key.id(), author, KIND, current.heads, false, encode());
  }

  public static WorkspaceRevision resolve(Key key, UUID author, Collection<WorkspaceRevision> input,
      Set<String> reviewedHeads, ResourceScope chosen) throws IOException
  {
    if (MERGE_AUTHOR.equals(author)) throw new IOException("Reserved author");
    Evaluation current = evaluate(key, input);
    if (current.state != State.CONFLICT || !current.heads.equals(reviewedHeads))
      throw new IOException("Resource conflict changed");
    return new WorkspaceRevision(key.id(), author, KIND, current.heads, false,
        new ResourceIntent(key, Action.RESOLVE, Objects.requireNonNull(chosen)).encode());
  }

  public static WorkspaceRevision merge(Key key, Collection<WorkspaceRevision> input) throws IOException
  {
    Evaluation current = evaluate(key, input);
    if (current.state != State.CONFLICT || !current.additiveMerge)
      throw new IOException("Resource conflict needs manual resolution");
    return new WorkspaceRevision(key.id(), MERGE_AUTHOR, KIND, current.heads, false,
        new ResourceIntent(key, Action.MERGE_ADDITIONS, null).encode());
  }
}
