package app.organicmaps.workspace;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import org.commonmark.node.Image;
import org.commonmark.node.Node;
import org.commonmark.parser.Parser;
import org.commonmark.ext.gfm.tables.TablesExtension;
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension;

/** Conservative conversion of actual inline image destinations only.
 * Never serializes Markdown or opens a path. The caller supplies an exact
 * inventory lookup confined to the explicitly selected folder. */
public final class MarkdownFolderImages
{
  private MarkdownFolderImages() {}
  private static final Pattern INLINE=Pattern.compile(
      "!\\[[^\\]\\r\\n]{0,2048}\\]\\([ \\t]*(?:<([^<>\\r\\n]{1,2048})>|([^\\s()<>]{1,2048}))");
  private record Candidate(int start,int end,String token) {}
  private record Change(int start,int end,String reference) {}
  @FunctionalInterface public interface Lookup { String reference(String path) throws IOException; }
  public record Result(String source,int converted,int unresolved) {}

  public static boolean imageName(String name)
  {
    String lower=name.toLowerCase(Locale.ROOT);
    return lower.endsWith(".png") || lower.endsWith(".jpg") || lower.endsWith(".jpeg");
  }

  public static String relativePath(String folder,String destination)
  {
    try
    {
      URI uri=new URI(destination.replace(" ","%20"));
      if(uri.isAbsolute() || uri.getRawAuthority()!=null || uri.getRawQuery()!=null ||
          uri.getRawFragment()!=null) return null;
      String path=uri.getPath();
      if(path==null || path.isEmpty() || path.startsWith("/") || path.indexOf('\\')>=0 ||
          path.indexOf('%')>=0 || path.indexOf('\uFFFD')>=0 || !imageName(path)) return null;
      var parts=new ArrayList<String>();
      if(!folder.isEmpty()) parts.addAll(List.of(folder.split("/")));
      for(String part:path.split("/",-1))
      {
        if(part.equals(".")) continue;
        if(part.equals(".."))
        {
          if(parts.isEmpty()) return null;
          parts.remove(parts.size()-1);
        }
        else
        {
          WorkspaceMarkdownFile.requireComponent(part);
          if(WorkspaceMarkdownFile.editorDirectory(part)) return null;
          parts.add(part);
        }
      }
      return String.join("/",parts);
    }
    catch(IOException | URISyntaxException ex) { return null; }
  }

  public static Result convert(String folder,String source,Lookup lookup) throws IOException
  {
    WorkspaceMarkdownFile.requireFolder(folder);
    if(source.length()>WorkspaceNote.MAX_CHARS) throw new IOException("Note size limit");
    var parser=Parser.builder().extensions(
        List.of(TablesExtension.create(),StrikethroughExtension.create())).build();
    try { return convert(folder,source,lookup,parser); }
    catch(RuntimeException | StackOverflowError ex) { throw new IOException("Image mapping failed",ex); }
  }

  private static Result convert(String folder,String source,Lookup lookup,Parser parser) throws IOException
  {
    Node original=parser.parse(source);
    List<Image> images=images(original);
    if(images.isEmpty()) return new Result(source,0,0);
    String prefix="ESImageDestinationQ";
    while(source.contains(prefix))
    {
      prefix+="Q";
      if(prefix.length()>64) return new Result(source,0,images.size());
    }
    var matcher=INLINE.matcher(source);
    List<Candidate> candidates=new ArrayList<>();
    StringBuilder tagged=new StringBuilder();
    int last=0;
    while(matcher.find())
    {
      if(candidates.size()>=2048) return new Result(source,0,images.size());
      int group=matcher.group(1)!=null?1:2;
      String token=prefix+candidates.size()+"Z";
      int start=matcher.start(group),end=matcher.end(group);
      tagged.append(source,last,start).append(token);
      candidates.add(new Candidate(start,end,token));
      last=end;
    }
    tagged.append(source,last,source.length());
    List<Image> mapped=images(parser.parse(tagged.toString()));
    if(mapped.size()!=images.size()) return new Result(source,0,images.size());
    var byToken=new java.util.HashMap<String,Candidate>();
    for(var c:candidates) byToken.put(c.token,c);
    List<Change> changes=new ArrayList<>();
    // Establish the correspondence of actual image nodes before any lookup.
    for(int i=0;i<images.size();i++)
    {
      String before=images.get(i).getDestination(),after=mapped.get(i).getDestination();
      if(before.equals(after)) continue;
      if(!byToken.containsKey(after) ||
          !images.get(i).getClass().equals(mapped.get(i).getClass()))
        return new Result(source,0,images.size());
    }
    int unresolved=0,converted=0;
    for(int i=0;i<images.size();i++)
    {
      String before=images.get(i).getDestination(),after=mapped.get(i).getDestination();
      Candidate candidate=byToken.get(after);
      if(candidate==null) { unresolved++; continue; }
      String path=relativePath(folder,before);
      String ref=path==null?null:lookup.reference(path);
      if(ref==null) { unresolved++; continue; }
      if(!MarkdownImageStore.validReference(ref)) throw new IOException("Invalid imported image identity");
      changes.add(new Change(candidate.start,candidate.end,ref));
      converted++;
    }
    changes.sort(java.util.Comparator.comparingInt(Change::start));
    StringBuilder result=new StringBuilder();
    last=0;
    for(Change change:changes)
    {
      if(change.start<last) throw new IOException("Overlapping image mapping");
      result.append(source,last,change.start).append(change.reference);
      last=change.end;
    }
    result.append(source,last,source.length());
    if(result.length()>WorkspaceNote.MAX_CHARS) throw new IOException("Converted note size limit");
    var finalImages=images(parser.parse(result.toString()));
    if(finalImages.size()!=images.size()) throw new IOException("Image conversion changed Markdown structure");
    // All non-image destinations must be identical after conversion.
    if(!links(original).equals(links(parser.parse(result.toString()))))
      throw new IOException("Image conversion changed ordinary links");
    return new Result(result.toString(),converted,unresolved);
  }

  private static List<Image> images(Node root)
  {
    List<Image> result=new ArrayList<>();
    for(Node n=root;n!=null;n=next(n))
      if(n instanceof Image image) result.add(image);
    return result;
  }

  private static List<String> links(Node root)
  {
    List<String> result=new ArrayList<>();
    for(Node n=root;n!=null;n=next(n))
      if(n instanceof org.commonmark.node.Link link) result.add(link.getDestination());
    return result;
  }

  private static Node next(Node node)
  {
    if(node.getFirstChild()!=null) return node.getFirstChild();
    while(node!=null && node.getNext()==null) node=node.getParent();
    return node==null?null:node.getNext();
  }
}
