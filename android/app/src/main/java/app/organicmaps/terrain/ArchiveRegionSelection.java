// SPDX-License-Identifier: GPL-3.0-or-later
package app.organicmaps.terrain;

import java.util.Collection;
import java.util.TreeSet;

/** Presentation selection of canonical catalogue leaves, not geography.
 * Native admission remains authoritative. Group updates are atomic and
 * shared/disputed leaves are included at most once. */
public final class ArchiveRegionSelection
{
  public static final int LIMIT=65536;
  private final TreeSet<String> ids=new TreeSet<>();

  public void set(Collection<String> leaves,boolean selected)
  {
    if(leaves==null || leaves.isEmpty() || leaves.size()>LIMIT)
      throw new IllegalArgumentException("Invalid region selection");
    var next=new TreeSet<>(ids);
    for(String id:leaves)
    {
      if(id==null || id.isBlank() || id.length()>512 || id.startsWith("World"))
        throw new IllegalArgumentException("Invalid region leaf");
      if(selected) next.add(id);else next.remove(id);
    }
    if(next.size()>LIMIT) throw new IllegalArgumentException("Too many selected regions");
    ids.clear();ids.addAll(next);
  }

  public boolean contains(String id) {return ids.contains(id);}
  public int size() {return ids.size();}
  public String[] snapshot() {return ids.toArray(new String[0]);}
  public void clear() {ids.clear();}
}
