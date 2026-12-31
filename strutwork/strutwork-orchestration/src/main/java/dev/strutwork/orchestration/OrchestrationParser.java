package dev.strutwork.orchestration;

import dev.strutwork.orchestration.Orchestration.Call;
import dev.strutwork.orchestration.Orchestration.Chain;
import dev.strutwork.orchestration.Orchestration.Compensation;
import dev.strutwork.orchestration.Orchestration.Mapping;
import dev.strutwork.orchestration.Orchestration.Node;
import dev.strutwork.orchestration.Orchestration.Parallel;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.validation.Schema;
import javax.xml.validation.SchemaFactory;
import org.w3c.dom.Element;
import org.xml.sax.ErrorHandler;
import org.xml.sax.SAXParseException;

/** Reads orchestration XML, validated against the bundled XSD. DTDs and external entities are refused. */
public final class OrchestrationParser {

    private final DocumentBuilderFactory factory;

    public OrchestrationParser() {
        try {
            SchemaFactory schemas = SchemaFactory.newInstance(XMLConstants.W3C_XML_SCHEMA_NS_URI);
            Schema schema = schemas.newSchema(OrchestrationParser.class.getResource("/dev/strutwork/orchestration/orchestration.xsd"));
            factory = DocumentBuilderFactory.newInstance();
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            factory.setNamespaceAware(true);
            factory.setSchema(schema);
        } catch (Exception e) {
            throw new IllegalStateException("Orchestration schema could not be loaded", e);
        }
    }

    /** @param name used in error messages only */
    public Orchestration parse(InputStream xml, String name) {
        Element root;
        try {
            DocumentBuilder builder = factory.newDocumentBuilder();
            builder.setErrorHandler(new Strict());
            root = builder.parse(xml).getDocumentElement();
        } catch (Exception e) {
            throw new IllegalStateException("Invalid orchestration " + name + ": " + e.getMessage(), e);
        }
        Set<String> ids = new HashSet<>();
        List<Element> parts = children(root);
        return new Orchestration(root.getAttribute("service"), new Chain(nodes(parts.get(0), ids, name)), mappings(parts.get(1)));
    }

    private static List<Node> nodes(Element parent, Set<String> ids, String name) {
        List<Node> result = new ArrayList<>();
        for (Element element : children(parent)) {
            result.add(switch (element.getLocalName()) {
                case "chain" -> new Chain(nodes(element, ids, name));
                case "parallel" -> new Parallel(nodes(element, ids, name));
                default -> call(element, ids, name);
            });
        }
        return List.copyOf(result);
    }

    private static Call call(Element element, Set<String> ids, String name) {
        String id = element.getAttribute("id");
        if (!ids.add(id)) {
            throw new IllegalStateException("Invalid orchestration " + name + ": step id '" + id + "' is used twice");
        }
        Compensation compensation = children(element).stream().filter(e -> e.getLocalName().equals("compensate")).findFirst()
                .map(e -> new Compensation(e.getAttribute("service"), mappings(e))).orElse(null);
        return new Call(id, element.getAttribute("service"), element.getAttribute("protocol"), attribute(element, "target"),
                attribute(element, "key"), flag(element, "optional"), flag(element, "idempotent"), mappings(element), compensation);
    }

    private static List<Mapping> mappings(Element parent) {
        return children(parent).stream().filter(e -> e.getLocalName().equals("map")).map(e -> {
            Mapping mapping = new Mapping(e.getAttribute("to"), attribute(e, "from"), attribute(e, "value"));
            if ((mapping.from() == null) == (mapping.value() == null)) {
                throw new IllegalStateException("Mapping to '" + mapping.to() + "' needs exactly one of 'from' and 'value'");
            }
            return mapping;
        }).toList();
    }

    private static List<Element> children(Element parent) {
        List<Element> result = new ArrayList<>();
        for (org.w3c.dom.Node n = parent.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element element) {
                result.add(element);
            }
        }
        return result;
    }

    private static boolean flag(Element element, String name) {
        String value = element.getAttribute(name);
        return value.equals("true") || value.equals("1");
    }

    private static String attribute(Element element, String name) {
        return element.hasAttribute(name) ? element.getAttribute(name) : null;
    }

    private static final class Strict implements ErrorHandler {
        @Override
        public void warning(SAXParseException e) throws SAXParseException {
            throw e;
        }

        @Override
        public void error(SAXParseException e) throws SAXParseException {
            throw e;
        }

        @Override
        public void fatalError(SAXParseException e) throws SAXParseException {
            throw e;
        }
    }
}
