package io.github.meszarosatilla.readlex.core.sax;

import java.util.ArrayList;
import java.util.List;

/** Attributes of an element, the part of org.xml.sax.Attributes the readers use. */
public final class Attributes {
    private final List<String> names = new ArrayList<>();
    private final List<String> values = new ArrayList<>();

    void add(String qName, String value) {
        names.add(qName);
        values.add(value);
    }

    public int getLength() {
        return names.size();
    }

    public String getQName(int i) {
        return names.get(i);
    }

    public String getLocalName(int i) {
        String q = names.get(i);
        return q.substring(q.indexOf(':') + 1);
    }

    public String getValue(int i) {
        return values.get(i);
    }

    public String getValue(String qName) {
        int i = names.indexOf(qName);
        return i < 0 ? null : values.get(i);
    }
}
