package app.organicmaps.workspace;

import java.util.Collection;
import java.util.Collections;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

/** Desired download scope, independent of actual device-local installation. */
public final class ResourceScope
{
  private final boolean global;
  // Global: exclusions. Finite: included device IDs. Empty finite: removed.
  private final Set<UUID> devices;

  private ResourceScope(boolean global, Collection<UUID> devices)
  {
    this.global = global;
    TreeSet<UUID> copy = new TreeSet<>(devices);
    if (copy.size() > 4096) throw new IllegalArgumentException("Device limit");
    this.devices = Collections.unmodifiableSet(copy);
  }

  public static ResourceScope all() { return new ResourceScope(true, Collections.emptySet()); }
  public static ResourceScope globalExcept(Collection<UUID> devices) { return new ResourceScope(true, devices); }
  public static ResourceScope only(Collection<UUID> devices) { return new ResourceScope(false, devices); }
  public static ResourceScope removed() { return only(Collections.emptySet()); }
  public boolean isGlobal() { return global; }
  public boolean isRemoved() { return !global && devices.isEmpty(); }
  public Set<UUID> deviceIds() { return devices; }
  public boolean wants(UUID device)
  {
    Objects.requireNonNull(device);
    return global != devices.contains(device);
  }

  public ResourceScope synchronizeAll() { return all(); }

  public ResourceScope synchronizeHere(UUID device)
  {
    Objects.requireNonNull(device);
    TreeSet<UUID> copy = new TreeSet<>(devices);
    if (global) copy.remove(device);
    else copy.add(device);
    return new ResourceScope(global, copy);
  }

  public ResourceScope removeHere(UUID device)
  {
    Objects.requireNonNull(device);
    TreeSet<UUID> copy = new TreeSet<>(devices);
    if (global) copy.add(device);
    else copy.remove(device);
    return new ResourceScope(global, copy);
  }

  public ResourceScope retainOnly(Collection<UUID> selected) { return only(selected); }

  /** Only additive changes relative to the same known base may converge automatically.
   * Callers must also verify operation provenance: synchronize-here, never retain-only
   * or a destructive replacement that happens to produce an additive set. */
  public static ResourceScope mergeDeviceAdditions(ResourceScope base, Collection<ResourceScope> branches)
  {
    Objects.requireNonNull(base);
    if (branches.isEmpty()) throw new IllegalArgumentException("No branches");
    TreeSet<UUID> combined = new TreeSet<>(base.devices);
    for (ResourceScope branch : branches)
    {
      if (branch.global != base.global) throw new IllegalArgumentException("Scope mode conflict");
      if (base.global)
      {
        if (!base.devices.containsAll(branch.devices)) throw new IllegalArgumentException("Destructive change");
        combined.retainAll(branch.devices);
      }
      else
      {
        if (!branch.devices.containsAll(base.devices)) throw new IllegalArgumentException("Destructive change");
        combined.addAll(branch.devices);
      }
    }
    return new ResourceScope(base.global, combined);
  }

  @Override public boolean equals(Object other)
  {
    return other instanceof ResourceScope scope && global == scope.global && devices.equals(scope.devices);
  }
  @Override public int hashCode() { return Objects.hash(global, devices); }
}
