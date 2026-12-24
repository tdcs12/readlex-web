package io.github.meszarosatilla.readlex.core.sax;

/** Receiver of XML events (stands in for org.xml.sax.helpers.DefaultHandler, which browsers do not have). */
public class DefaultHandler {
    public void startElement(String uri, String localName, String qName, Attributes a) {
    }

    public void endElement(String uri, String localName, String qName) {
    }

    public void characters(char[] ch, int start, int length) {
    }
}
