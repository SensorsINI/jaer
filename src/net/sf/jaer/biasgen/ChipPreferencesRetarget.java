package net.sf.jaer.biasgen;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.logging.Logger;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import net.sf.jaer.chip.Chip;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;

/**
 * Makes a chip settings file load into the chip that is open, when the file was
 * saved for a related chip class.
 * <p>
 * Java Preferences import writes into the node path stored in the file. A file
 * saved for chip class SciDVS therefore does not change the settings of a
 * SciDVSFX10 camera, which keeps its own node, and vice versa. Older files also
 * carry keys prefixed with the chip name (e.g. {@code SciDVS.AddressedIPotCF.OnBn.BitValueFine})
 * that the current code no longer reads.
 * <p>
 * {@link #retarget} rewrites the file in memory before import: the chip node
 * under {@code /jaer/chips} is renamed to the open chip's node when the two chip
 * classes are related (one extends the other), and keys prefixed with either
 * chip name lose the prefix. A bare key already present wins over a prefixed
 * one. Files in the older per-package layout (one node per Java package,
 * keys prefixed with the chip name) are moved into the chip's node the same
 * way. Files for unrelated chips are passed through unchanged.
 */
public final class ChipPreferencesRetarget {

    private static final Logger log = Logger.getLogger("net.sf.jaer");

    private ChipPreferencesRetarget() {
    }

    /**
     * True if a settings file for chip node {@code fileChipName} can be loaded
     * into {@code chip}: same class, or one class extends the other (looked up
     * in the chip's package).
     */
    public static boolean isCompatibleChipNode(Chip chip, String fileChipName) {
        if (chip == null || fileChipName == null) {
            return false;
        }
        Class<?> target = chip.getClass();
        if (target.getSimpleName().equals(fileChipName)) {
            return true;
        }
        for (Class<?> c = target.getSuperclass(); c != null; c = c.getSuperclass()) {
            if (c.getSimpleName().equals(fileChipName)) {
                return true;
            }
        }
        try {
            Class<?> other = Class.forName(target.getPackageName() + "." + fileChipName);
            return target.isAssignableFrom(other) || other.isAssignableFrom(target);
        } catch (ClassNotFoundException | LinkageError e) {
            return false;
        }
    }

    /**
     * Returns a stream of the settings file rewritten for {@code chip}, or the
     * original bytes when nothing needs to change or the file cannot be parsed
     * (the normal import then reports the error).
     */
    public static InputStream retarget(InputStream is, Chip chip) throws java.io.IOException {
        byte[] bytes = is.readAllBytes();
        if (chip == null) {
            return new ByteArrayInputStream(bytes);
        }
        try {
            byte[] out = retargetBytes(bytes, chip);
            return new ByteArrayInputStream(out != null ? out : bytes);
        } catch (Exception e) {
            log.warning("could not inspect settings file for chip retargeting, importing unchanged: " + e);
            return new ByteArrayInputStream(bytes);
        }
    }

    /** @return rewritten bytes, or null if unchanged */
    static byte[] retargetBytes(byte[] bytes, Chip chip) throws Exception {
        DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
        f.setValidating(false);
        f.setNamespaceAware(false);
        f.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
        DocumentBuilder b = f.newDocumentBuilder();
        b.setEntityResolver((publicId, systemId) -> new InputSource(new StringReader("")));
        Document doc = b.parse(new ByteArrayInputStream(bytes));

        Element root = firstChild(doc.getDocumentElement(), "root");
        if (root == null) {
            return null;
        }
        String targetPath = chip.getPrefs().absolutePath(); // e.g. /jaer/chips/SciDVSFX10
        String chipsPath = "/jaer/chips/";
        if (!targetPath.startsWith(chipsPath) || targetPath.indexOf('/', chipsPath.length()) >= 0) {
            return null;
        }
        String targetName = targetPath.substring(chipsPath.length());

        boolean changed = moveFromPackageNode(root, chip, targetName);
        Element jaer = childNode(root, "jaer");
        Element chips = jaer == null ? null : childNode(jaer, "chips");
        for (Element node : chips == null ? new ArrayList<Element>() : childNodes(chips)) {
            String fileName = node.getAttribute("name");
            if (!isCompatibleChipNode(chip, fileName)) {
                continue;
            }
            if (!fileName.equals(targetName)) {
                if (childNode(chips, targetName) != null) {
                    log.warning("settings file has nodes for both " + fileName + " and " + targetName + "; using " + targetName);
                    continue;
                }
                node.setAttribute("name", targetName);
                log.info("settings file for chip " + fileName + " loaded into chip " + targetName);
                changed = true;
            }
            changed |= stripPrefixes(node, fileName, targetName, chip.getClass().getSimpleName());
        }
        if (!changed) {
            return null;
        }
        Transformer t = TransformerFactory.newInstance().newTransformer();
        t.setOutputProperty(OutputKeys.DOCTYPE_SYSTEM, "http://java.sun.com/dtd/preferences.dtd");
        t.setOutputProperty(OutputKeys.ENCODING, "UTF-8");
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        t.transform(new DOMSource(doc), new StreamResult(bos));
        return bos.toByteArray();
    }

    /**
     * Older files keep all chips of a Java package in one node (e.g.
     * {@code /eu/seebetter/ini/chips/davis}) with keys prefixed by the chip
     * name. Entries prefixed with a chip name related to {@code chip} are moved,
     * without the prefix, into {@code /jaer/chips/<targetName>}.
     */
    private static boolean moveFromPackageNode(Element root, Chip chip, String targetName) {
        Element pkg = root;
        for (String seg : chip.getClass().getPackageName().split("\\.")) {
            pkg = childNode(pkg, seg);
            if (pkg == null) {
                return false;
            }
        }
        Element pkgMap = firstChild(pkg, "map");
        if (pkgMap == null) {
            return false;
        }
        List<Element> moved = new ArrayList<>();
        for (Node n = pkgMap.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element && "entry".equals(n.getNodeName())) {
                String key = ((Element) n).getAttribute("key");
                int dot = key.indexOf('.');
                if (dot > 0 && dot < key.length() - 1 && isCompatibleChipNode(chip, key.substring(0, dot))) {
                    moved.add((Element) n);
                }
            }
        }
        if (moved.isEmpty()) {
            return false;
        }
        Element target = ensureNode(ensureNode(ensureNode(root, "jaer"), "chips"), targetName);
        Element targetMap = firstChild(target, "map");
        Set<String> keys = new HashSet<>();
        for (Node n = targetMap.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element) {
                keys.add(((Element) n).getAttribute("key"));
            }
        }
        int count = 0;
        for (Element e : moved) {
            pkgMap.removeChild(e);
            String bare = e.getAttribute("key").substring(e.getAttribute("key").indexOf('.') + 1);
            if (keys.add(bare)) {
                e.setAttribute("key", bare);
                targetMap.appendChild(e);
                count++;
            }
        }
        log.info("settings file in the older per-package layout: " + count + " keys loaded into chip " + targetName);
        return true;
    }

    private static Element ensureNode(Element parent, String name) {
        Element e = childNode(parent, name);
        if (e == null) {
            Document d = parent.getOwnerDocument();
            e = d.createElement("node");
            e.setAttribute("name", name);
            e.appendChild(d.createElement("map"));
            parent.appendChild(e);
        } else if (firstChild(e, "map") == null) {
            e.insertBefore(e.getOwnerDocument().createElement("map"), e.getFirstChild());
        }
        return e;
    }

    private static boolean stripPrefixes(Element node, String... names) {
        Element map = firstChild(node, "map");
        if (map == null) {
            return false;
        }
        List<Element> entries = new ArrayList<>();
        Set<String> keys = new HashSet<>();
        for (Node n = map.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element && "entry".equals(n.getNodeName())) {
                entries.add((Element) n);
                keys.add(((Element) n).getAttribute("key"));
            }
        }
        Set<String> prefixes = new HashSet<>();
        for (String s : names) {
            if (s != null && !s.isEmpty()) {
                prefixes.add(s + ".");
            }
        }
        int stripped = 0, dropped = 0;
        for (Element e : entries) {
            String key = e.getAttribute("key");
            for (String p : prefixes) {
                if (key.startsWith(p) && key.length() > p.length()) {
                    String bare = key.substring(p.length());
                    if (keys.contains(bare)) {
                        map.removeChild(e);
                        dropped++;
                    } else {
                        e.setAttribute("key", bare);
                        keys.add(bare);
                        stripped++;
                    }
                    break;
                }
            }
        }
        if (stripped + dropped > 0) {
            log.info("settings file: removed chip-name prefix from " + stripped + " keys"
                    + (dropped > 0 ? ", skipped " + dropped + " prefixed duplicates" : ""));
        }
        return stripped + dropped > 0;
    }

    private static Element firstChild(Element parent, String tag) {
        for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element && tag.equals(n.getNodeName())) {
                return (Element) n;
            }
        }
        return null;
    }

    private static Element childNode(Element parent, String name) {
        for (Element e : childNodes(parent)) {
            if (name.equals(e.getAttribute("name"))) {
                return e;
            }
        }
        return null;
    }

    private static List<Element> childNodes(Element parent) {
        List<Element> l = new ArrayList<>();
        NodeList nl = parent.getChildNodes();
        for (int i = 0; i < nl.getLength(); i++) {
            Node n = nl.item(i);
            if (n instanceof Element && "node".equals(n.getNodeName())) {
                l.add((Element) n);
            }
        }
        return l;
    }
}
