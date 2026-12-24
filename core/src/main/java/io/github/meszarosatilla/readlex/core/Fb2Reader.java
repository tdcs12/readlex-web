package io.github.meszarosatilla.readlex.core;

import io.github.meszarosatilla.readlex.core.Book.Kind;

import io.github.meszarosatilla.readlex.core.sax.Attributes;
import io.github.meszarosatilla.readlex.core.sax.DefaultHandler;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** FictionBook 2 (.fb2) reader. */
public final class Fb2Reader {

    private Fb2Reader() {
    }

    private static final Pattern BINARY = Pattern.compile("<(?:\\w+:)?binary\\b([^>]*)>([^<]*)</(?:\\w+:)?binary>",
            Pattern.DOTALL);
    private static final Pattern ID = Pattern.compile("\\bid\\s*=\\s*[\"']([^\"']+)[\"']");

    public static boolean isFb2(byte[] d) {
        String head = new String(d, 0, Math.min(d.length, 1024), java.nio.charset.StandardCharsets.ISO_8859_1);
        return head.contains("<FictionBook");
    }

    public static Book read(byte[] data, Book book) throws IOException {
        String xml = Xml.decode(data);
        Map<String, byte[]> binaries = new HashMap<>();
        Matcher m = BINARY.matcher(xml);
        StringBuilder stripped = new StringBuilder(xml.length());
        int last = 0;
        while (m.find()) {
            Matcher idm = ID.matcher(m.group(1));
            if (idm.find()) {
                try {
                    binaries.put(idm.group(1), io.github.meszarosatilla.readlex.web.Jdk.base64Mime(m.group(2).trim()));
                } catch (IllegalArgumentException ignored) {
                }
            }
            stripped.append(xml, last, m.start());
            last = m.end();
        }
        stripped.append(xml, last, xml.length());
        BookBuilder bb = new BookBuilder(book);
        H h = new H(bb, binaries);
        Xml.parse(stripped.toString(), h);
        bb.finish();
        if (h.title != null) book.title = h.title;
        if (!h.authors.isEmpty()) book.author = String.join(", ", h.authors);
        if (h.lang != null) book.language = h.lang;
        if (h.coverId != null) book.cover = h.image(h.coverId);
        book.hasRealHeadings = h.headings > 0;
        return book;
    }

    private static final class H extends DefaultHandler {
        final BookBuilder bb;
        final Map<String, byte[]> binaries;
        final Map<String, String> ids = new HashMap<>();
        final List<String> path = new ArrayList<>();
        final List<String> authors = new ArrayList<>();
        final StringBuilder sb = new StringBuilder();
        String title, lang, coverId;
        String first, middle, lastName, nick;
        int headings;
        int section;          // depth of section nesting
        boolean inBody, inNotes, inTitle, inDescription, inTitleInfo, inBinary;
        int fmt;
        final List<Integer> fmtStack = new ArrayList<>();
        int quote;            // inside cite/epigraph
        boolean inPoem;
        boolean notesHeadingDone;

        H(BookBuilder bb, Map<String, byte[]> binaries) {
            this.bb = bb;
            this.binaries = binaries;
        }

        String image(String href) {
            if (href == null) return null;
            String id = href.startsWith("#") ? href.substring(1) : href;
            String bid = ids.get(id);
            if (bid != null) return bid;
            byte[] d = binaries.get(id);
            if (d == null) return null;
            bid = bb.book.addImage(null, d);
            ids.put(id, bid);
            return bid;
        }

        private void paraProps(boolean title) {
            if (title && inBody && !inNotes && section > 0) {
                bb.setNext(Kind.HEADING, Math.min(6, section), Book.AL_DEFAULT, Book.ST_NORMAL);
            } else if (title) {
                bb.setNext(Kind.PARA, 0, Book.AL_CENTER, Book.ST_NORMAL);
            } else {
                bb.setNext(Kind.PARA, 0, Book.AL_DEFAULT, inPoem ? Book.ST_VERSE : quote > 0 ? Book.ST_QUOTE : Book.ST_NORMAL);
            }
        }

        @Override
        public void startElement(String uri, String localName, String qName, Attributes a) {
            String n = Xml.local(localName, qName);
            path.add(n);
            sb.setLength(0);
            switch (n) {
                case "description": inDescription = true; return;
                case "title-info": inTitleInfo = true; return;
                case "image":
                    if (inTitleInfo && path.contains("coverpage")) {
                        coverId = Xml.attr(a, "href");
                        return;
                    }
                    if (inBody) {
                        String id = image(Xml.attr(a, "href"));
                        if (id != null) {
                            bb.image(id);
                            paraProps(inTitle);
                        }
                    }
                    return;
                case "body": {
                    inBody = true;
                    String name = Xml.attr(a, "name");
                    inNotes = name != null && (name.equals("notes") || name.equals("comments"));
                    if (inNotes) {
                        bb.endPara();
                        if (!notesHeadingDone) {
                            bb.notesHeading();
                            notesHeadingDone = true;
                        }
                    }
                    return;
                }
                case "section":
                    if (inBody) {
                        section++;
                        bb.endPara();
                    }
                    return;
                case "title":
                    if (inBody) {
                        inTitle = true;
                        bb.endPara();
                        paraProps(true);
                        if (inNotes) fmtStack.add(Book.B);
                    }
                    return;
                case "subtitle":
                    if (inBody) {
                        bb.endPara();
                        bb.setNext(Kind.PARA, 0, Book.AL_CENTER, Book.ST_NORMAL);
                        fmtStack.add(Book.B);
                    }
                    return;
                case "p":
                case "v":
                    if (inBody) {
                        if (!inTitle) {
                            bb.endPara();
                            paraProps(false);
                        } else if (bb.inParagraph()) {
                            bb.lineBreak();
                        }
                    }
                    return;
                case "text-author":
                    if (inBody) {
                        bb.endPara();
                        bb.setNext(Kind.PARA, 0, Book.AL_RIGHT, Book.ST_NORMAL);
                        fmtStack.add(Book.I);
                    }
                    return;
                case "epigraph":
                case "cite":
                case "annotation":
                    quote++;
                    if (n.equals("epigraph")) fmtStack.add(Book.I);
                    return;
                case "poem":
                    inPoem = true;
                    return;
                case "stanza":
                    bb.endPara();
                    return;
                case "empty-line":
                    bb.endPara();
                    return;
                case "strong": fmtStack.add(Book.B); return;
                case "emphasis": fmtStack.add(Book.I); return;
                case "sup": fmtStack.add(Book.SUP); return;
                case "sub": fmtStack.add(Book.SUB); return;
                case "code": fmtStack.add(Book.MONO); return;
                case "strikethrough": fmtStack.add(Book.S); return;
                case "a": {
                    String type = Xml.attr(a, "type");
                    fmtStack.add("note".equals(type) ? Book.SUP : 0);
                    return;
                }
                case "td":
                case "th":
                    if (inBody) {
                        bb.endPara();
                        paraProps(false);
                    }
                    return;
                default:
            }
        }

        private int fmt() {
            int f = 0;
            for (int v : fmtStack) f |= v;
            return f;
        }

        @Override
        public void characters(char[] ch, int start, int length) {
            if (inDescription) {
                sb.append(ch, start, length);
                return;
            }
            if (!inBody) return;
            if (path.isEmpty()) return;
            String cur = path.get(path.size() - 1);
            if (cur.equals("section") || cur.equals("body") || cur.equals("poem") || cur.equals("stanza")
                    || cur.equals("epigraph") || cur.equals("cite") || cur.equals("table") || cur.equals("tr")) return;
            bb.text(new String(ch, start, length), fmt());
        }

        @Override
        public void endElement(String uri, String localName, String qName) {
            String n = Xml.local(localName, qName);
            if (!path.isEmpty()) path.remove(path.size() - 1);
            if (inDescription) {
                String v = sb.toString().replaceAll("\\s+", " ").trim();
                if (inTitleInfo) {
                    switch (n) {
                        case "book-title": if (!v.isEmpty()) title = v; break;
                        case "lang": if (!v.isEmpty()) lang = v; break;
                        case "first-name": if (path.contains("author")) first = v; break;
                        case "middle-name": if (path.contains("author")) middle = v; break;
                        case "last-name": if (path.contains("author")) lastName = v; break;
                        case "nickname": if (path.contains("author")) nick = v; break;
                        case "author": {
                            StringBuilder name = new StringBuilder();
                            for (String s : new String[]{first, middle, lastName}) {
                                if (s != null && !s.isEmpty()) {
                                    if (name.length() > 0) name.append(' ');
                                    name.append(s);
                                }
                            }
                            if (name.length() == 0 && nick != null) name.append(nick);
                            if (name.length() > 0 && !authors.contains(name.toString())) authors.add(name.toString());
                            first = middle = lastName = nick = null;
                            break;
                        }
                        default:
                    }
                }
                if (n.equals("title-info")) inTitleInfo = false;
                if (n.equals("description")) inDescription = false;
                sb.setLength(0);
                return;
            }
            if (!inBody) return;
            switch (n) {
                case "body":
                    bb.endPara();
                    inBody = false;
                    inNotes = false;
                    break;
                case "section":
                    bb.endPara();
                    section = Math.max(0, section - 1);
                    break;
                case "title":
                    if (inTitle && inBody && !inNotes && section > 0) headings++;
                    bb.endPara();
                    inTitle = false;
                    if (inNotes && !fmtStack.isEmpty()) fmtStack.remove(fmtStack.size() - 1);
                    bb.setNextPara();
                    break;
                case "p":
                case "v":
                    if (!inTitle) bb.endPara();
                    break;
                case "subtitle":
                case "text-author":
                    bb.endPara();
                    if (!fmtStack.isEmpty()) fmtStack.remove(fmtStack.size() - 1);
                    bb.setNextPara();
                    break;
                case "epigraph":
                case "cite":
                case "annotation":
                    bb.endPara();
                    quote = Math.max(0, quote - 1);
                    if (n.equals("epigraph") && !fmtStack.isEmpty()) fmtStack.remove(fmtStack.size() - 1);
                    break;
                case "poem":
                    bb.endPara();
                    inPoem = false;
                    break;
                case "stanza":
                    bb.endPara();
                    break;
                case "strong":
                case "emphasis":
                case "sup":
                case "sub":
                case "code":
                case "strikethrough":
                case "a":
                    if (!fmtStack.isEmpty()) fmtStack.remove(fmtStack.size() - 1);
                    break;
                case "td":
                case "th":
                    bb.endPara();
                    break;
                default:
            }
        }
    }
}
