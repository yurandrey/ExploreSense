package app.organicmaps.workspace;

import java.util.ArrayDeque;
import java.util.Objects;

/** Session-local history of exact note source and title. No serialized history
 * or file mutation. A move is committed only after the caller applies it. */
public final class MarkdownEditHistory
{
  public static final int MAX_STEPS = 64;
  private static final long MAX_CHARS = 2L * 1024 * 1024;
  private static final long GROUP_MS = 750;
  public enum Field { BODY, TITLE }
  public enum Kind { INSERT, DELETE, SEPARATE }

  public static final class State
  {
    public final String title, body;
    public final Field field;
    public final int start, end;

    public State(String title, String body, Field field, int start, int end)
    {
      this.title = Objects.requireNonNull(title);
      this.body = Objects.requireNonNull(body);
      this.field = Objects.requireNonNull(field);
      if (title.length() > 200 || body.length() > WorkspaceNote.MAX_CHARS)
        throw new IllegalArgumentException("Note history size limit");
      int length = field == Field.BODY ? body.length() : title.length();
      this.start = Math.max(0, Math.min(start, length));
      this.end = Math.max(0, Math.min(end, length));
    }

    public boolean sameContent(State other)
    {
      return other != null && title.equals(other.title) && body.equals(other.body);
    }

    long chars() { return (long) title.length() + body.length(); }
  }

  private static final class Step
  {
    final State before, after;
    final Kind kind;
    final long time;
    Step(State before, State after, Kind kind, long time)
    {
      this.before = before;
      this.after = after;
      this.kind = kind;
      this.time = time;
    }
    long chars() { return before.chars() + after.chars(); }
  }

  public static final class Move
  {
    public final State target;
    private final Step step;
    private final boolean undo;
    private final long generation;

    private Move(Step step, boolean undo, long generation)
    {
      this.step = step;
      this.undo = undo;
      this.generation = generation;
      target = undo ? step.before : step.after;
    }
  }

  private final ArrayDeque<Step> undo = new ArrayDeque<>(), redo = new ArrayDeque<>();
  private long generation, chars;
  private boolean grouping;

  public void breakGroup() { grouping = false; }

  public void clear()
  {
    undo.clear(); redo.clear();
    chars = 0; grouping = false; generation++;
  }

  private static boolean adjacent(Step old, State before, State after, Kind kind, long now)
  {
    if (old.kind != kind || kind == Kind.SEPARATE || old.after.field != before.field ||
        before.field != after.field || now < old.time || now-old.time > GROUP_MS ||
        old.after.start != before.start || old.after.end != before.end ||
        before.start != before.end || after.start != after.end) return false;
    String a = before.field == Field.BODY ? before.body : before.title;
    String b = before.field == Field.BODY ? after.body : after.title;
    if (before.field == Field.BODY ? !before.title.equals(after.title) :
        !before.body.equals(after.body)) return false;
    if (kind == Kind.INSERT)
      return b.length() == a.length()+1 && after.start == before.start+1 &&
          b.regionMatches(0,a,0,before.start) &&
          b.regionMatches(after.start,a,before.start,a.length()-before.start) &&
          !Character.isWhitespace(b.charAt(before.start));
    // Backspace and forward delete have different cursor movement.
    if (a.length() != b.length()+1) return false;
    int at = after.start;
    return (at == before.start-1 || at == before.start) && at < a.length() &&
        a.regionMatches(0,b,0,at) &&
        a.regionMatches(at+1,b,at,b.length()-at);
  }

  public void record(State before, State after, Kind kind, long now)
  {
    Objects.requireNonNull(before); Objects.requireNonNull(after); Objects.requireNonNull(kind);
    if (before.sameContent(after)) return;
    if (!undo.isEmpty() && !undo.peekLast().after.sameContent(before)) clear();
    else if (!redo.isEmpty() && !redo.peekLast().before.sameContent(before)) clear();
    while (!redo.isEmpty()) chars -= redo.removeLast().chars();
    Step previous = undo.peekLast();
    Step step = new Step(before,after,kind,now);
    if (grouping && previous != null && adjacent(previous,before,after,kind,now))
    {
      undo.removeLast(); chars -= previous.chars();
      step = new Step(previous.before,after,kind,now);
    }
    undo.addLast(step); chars += step.chars(); generation++;
    grouping = kind != Kind.SEPARATE;
    while (undo.size() > MAX_STEPS || chars > MAX_CHARS)
      chars -= undo.removeFirst().chars();
  }

  public boolean canUndo(State current)
  {
    return !undo.isEmpty() && undo.peekLast().after.sameContent(current);
  }

  public boolean canRedo(State current)
  {
    return !redo.isEmpty() && redo.peekLast().before.sameContent(current);
  }

  public Move preview(State current, boolean backwards)
  {
    if (backwards ? !canUndo(current) : !canRedo(current)) return null;
    return new Move(backwards ? undo.peekLast() : redo.peekLast(),backwards,generation);
  }

  public boolean accept(Move move, State actual)
  {
    if (move == null || move.generation != generation || !move.target.sameContent(actual)) return false;
    var from = move.undo ? undo : redo;
    var to = move.undo ? redo : undo;
    if (from.peekLast() != move.step) return false;
    to.addLast(from.removeLast());
    grouping = false; generation++;
    return true;
  }
}
