package com.idleo.controlplane.markets.internal;

import java.io.InputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

/**
 * Reads the names out of each sanctions list's official XML (ADR 0066), one entry at a time, so a 30 MB file is never held
 * whole: OFAC's {@code sdnEntry}, the UN's {@code INDIVIDUAL} and {@code ENTITY}, the EU's {@code sanctionEntity}, each with
 * its aliases. Ships and aircraft aren't anyone we could pay, so they're left out.
 */
final class SanctionsFiles {

    enum ListName {
        OFAC_SDN("ofac-sdn", "OFAC SDN"),
        UN("un", "UN Security Council"),
        EU("eu", "EU");

        final String code;
        final String title;

        ListName(String code, String title) {
            this.code = code;
            this.title = title;
        }

        static String titleOf(String code) {
            for (var list : values()) {
                if (list.code.equals(code)) {
                    return list.title;
                }
            }
            return code;
        }
    }

    /** One name on a list, an alias included. */
    record Listed(String entryRef, String name, boolean person) {}

    private SanctionsFiles() {}

    static List<Listed> read(ListName list, InputStream xml) {
        var factory = XMLInputFactory.newFactory();
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        factory.setProperty(XMLInputFactory.IS_COALESCING, true);
        try {
            var reader = factory.createXMLStreamReader(xml);
            return switch (list) {
                case OFAC_SDN -> ofac(reader);
                case UN -> un(reader);
                case EU -> eu(reader);
            };
        } catch (XMLStreamException e) {
            throw new IllegalStateException("the file isn't " + list.title + "'s list: " + e.getMessage(), e);
        }
    }

    private static List<Listed> ofac(XMLStreamReader reader) throws XMLStreamException {
        var all = new ArrayList<Listed>();
        var path = new ArrayDeque<String>();
        String ref = "";
        String type = "";
        String first = "";
        String last = "";
        var names = new ArrayList<String>();
        while (reader.hasNext()) {
            switch (reader.next()) {
                case XMLStreamConstants.START_ELEMENT -> {
                    var element = reader.getLocalName();
                    if (element.equals("sdnEntry")) {
                        ref = "";
                        type = "";
                        names.clear();
                    }
                    if (element.equals("sdnEntry") || element.equals("aka")) {
                        first = "";
                        last = "";
                    }
                    path.push(element);
                }
                case XMLStreamConstants.CHARACTERS -> {
                    var text = reader.getText().strip();
                    if (text.isEmpty() || path.size() < 2) {
                        continue;
                    }
                    var element = path.peek();
                    var parent = path.stream().skip(1).findFirst().orElse("");
                    boolean named = parent.equals("sdnEntry") || parent.equals("aka");
                    if (element.equals("uid") && parent.equals("sdnEntry")) {
                        ref = text;
                    } else if (element.equals("sdnType")) {
                        type = text;
                    } else if (named && element.equals("firstName")) {
                        first = text;
                    } else if (named && element.equals("lastName")) {
                        last = text;
                        // The entry's own name is whole here, before its aliases; an alias's first name may follow.
                        if (parent.equals("sdnEntry")) {
                            names.add(joined(first, last));
                        }
                    }
                }
                case XMLStreamConstants.END_ELEMENT -> {
                    var element = path.pop();
                    if (element.equals("aka")) {
                        names.add(joined(first, last));
                    } else if (element.equals("sdnEntry") && (type.equals("Individual") || type.equals("Entity"))) {
                        add(all, ref, names, type.equals("Individual"));
                    }
                }
                default -> {}
            }
        }
        return all;
    }

    private static List<Listed> un(XMLStreamReader reader) throws XMLStreamException {
        var all = new ArrayList<Listed>();
        var path = new ArrayDeque<String>();
        String ref = "";
        var parts = new ArrayList<String>();
        var names = new ArrayList<String>();
        while (reader.hasNext()) {
            switch (reader.next()) {
                case XMLStreamConstants.START_ELEMENT -> {
                    var element = reader.getLocalName();
                    if (element.equals("INDIVIDUAL") || element.equals("ENTITY")) {
                        ref = "";
                        parts.clear();
                        names.clear();
                    }
                    path.push(element);
                }
                case XMLStreamConstants.CHARACTERS -> {
                    var text = reader.getText().strip();
                    if (text.isEmpty() || path.isEmpty()) {
                        continue;
                    }
                    switch (path.peek()) {
                        case "REFERENCE_NUMBER" -> ref = text;
                        case "FIRST_NAME", "SECOND_NAME", "THIRD_NAME", "FOURTH_NAME" -> parts.add(text);
                        case "ALIAS_NAME" -> names.add(text);
                        default -> {}
                    }
                }
                case XMLStreamConstants.END_ELEMENT -> {
                    var element = path.pop();
                    if (element.equals("INDIVIDUAL") || element.equals("ENTITY")) {
                        names.addFirst(String.join(" ", parts));
                        add(all, ref, names, element.equals("INDIVIDUAL"));
                    }
                }
                default -> {}
            }
        }
        return all;
    }

    private static List<Listed> eu(XMLStreamReader reader) throws XMLStreamException {
        var all = new ArrayList<Listed>();
        String ref = "";
        boolean person = false;
        var names = new ArrayList<String>();
        while (reader.hasNext()) {
            int event = reader.next();
            if (event == XMLStreamConstants.START_ELEMENT) {
                switch (reader.getLocalName()) {
                    case "sanctionEntity" -> {
                        ref = attribute(reader, "euReferenceNumber");
                        if (ref.isEmpty()) {
                            ref = attribute(reader, "logicalId");
                        }
                        names.clear();
                    }
                    case "subjectType" -> person = attribute(reader, "code").equals("person");
                    case "nameAlias" -> names.add(attribute(reader, "wholeName"));
                    default -> {}
                }
            } else if (event == XMLStreamConstants.END_ELEMENT
                    && reader.getLocalName().equals("sanctionEntity")) {
                add(all, ref, names, person);
            }
        }
        return all;
    }

    private static void add(List<Listed> all, String ref, List<String> names, boolean person) {
        for (var name : names.stream().distinct().toList()) {
            if (!ref.isBlank() && !name.isBlank()) {
                all.add(new Listed(ref, name, person));
            }
        }
    }

    private static String joined(String first, String last) {
        return Stream.of(first, last).filter(part -> !part.isBlank()).collect(Collectors.joining(" "));
    }

    private static String attribute(XMLStreamReader reader, String name) {
        var value = reader.getAttributeValue(null, name);
        return value == null ? "" : value.strip();
    }
}
