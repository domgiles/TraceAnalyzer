package com.dom.traceanalyzer.collect;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.*;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import org.w3c.dom.Document;
import org.w3c.dom.Element;

/**
 * The saved databases, in databases.xml. Saved passwords are encrypted with a key kept beside it, which keeps them out of sight
 * but not from anyone who can read both files.
 */
public final class Databases {
    private static final int NONCE = 12;
    private final Path file, key;
    private final List<Database> list = new ArrayList<>();

    public Databases(Path folder) {
        file = folder.resolve("databases.xml");
        key = folder.resolve("databases.key");
    }

    public List<Database> list() {
        return List.copyOf(list);
    }

    public void load() throws IOException {
        list.clear();
        if (!Files.exists(file)) return;
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            var entries = factory.newDocumentBuilder().parse(file.toFile()).getElementsByTagName("Database");
            for (int i = 0; i < entries.getLength(); i++) {
                Element entry = (Element) entries.item(i);
                list.add(new Database(text(entry, "DisplayName"), text(entry, "ConnectString"), text(entry, "Username"), reveal(text(entry, "Password"))));
            }
        } catch (javax.xml.parsers.ParserConfigurationException | org.xml.sax.SAXException e) {
            throw new IOException(file.getFileName() + " can\u2019t be read: " + e.getMessage(), e);
        }
    }
    private static String text(Element entry, String name) {
        var found = entry.getElementsByTagName(name);
        return found.getLength() == 0 ? "" : found.item(0).getTextContent().strip();
    }

    /** Adds a database, or replaces the one with its name. */
    public void put(Database database) throws IOException {
        List<Database> before = List.copyOf(list);
        int at = 0;
        while (at < list.size() && !list.get(at).name().equals(database.name())) at++;
        if (at < list.size()) list.set(at, database);
        else list.add(database);
        try {
            save();
        } catch (IOException e) {
            list.clear();
            list.addAll(before);
            throw e;
        }
    }
    public void remove(Database database) throws IOException {
        if (list.remove(database)) save();
    }

    private void save() throws IOException {
        try {
            Document document = DocumentBuilderFactory.newInstance().newDocumentBuilder().newDocument();
            Element root = document.createElement("TraceAnalyzer");
            document.appendChild(root);
            for (Database each : list) {
                Element entry = document.createElement("Database");
                root.appendChild(entry);
                add(entry, "DisplayName", each.name());
                add(entry, "ConnectString", each.connect());
                add(entry, "Username", each.user());
                if (each.password() != null) add(entry, "Password", hide(each.password()));
            }
            Transformer transformer = TransformerFactory.newInstance().newTransformer();
            transformer.setOutputProperty(OutputKeys.INDENT, "yes");
            Files.createDirectories(file.getParent());
            Path written = Files.createTempFile(file.getParent(), "databases", ".tmp"); // Only its owner can read a temporary file.
            try (OutputStream out = Files.newOutputStream(written)) {
                transformer.transform(new DOMSource(document), new StreamResult(out));
            }
            Files.move(written, file, StandardCopyOption.REPLACE_EXISTING);
        } catch (javax.xml.parsers.ParserConfigurationException | javax.xml.transform.TransformerException e) {
            throw new IOException(e);
        }
    }
    private static void add(Element entry, String name, String value) {
        Element child = entry.getOwnerDocument().createElement(name);
        child.setTextContent(value);
        entry.appendChild(child);
    }

    private String hide(String password) throws IOException {
        if (password.startsWith("env(")) return password;
        try {
            byte[] nonce = new byte[NONCE];
            new SecureRandom().nextBytes(nonce);
            byte[] sealed = cipher(Cipher.ENCRYPT_MODE, nonce).doFinal(password.getBytes(StandardCharsets.UTF_8));
            byte[] all = Arrays.copyOf(nonce, NONCE + sealed.length);
            System.arraycopy(sealed, 0, all, NONCE, sealed.length);
            return "enc(" + Base64.getEncoder().encodeToString(all) + ")";
        } catch (GeneralSecurityException e) {
            throw new IOException(e);
        }
    }
    /** Null when there isn't one, or it can't be read any more, so it's asked for again. */
    private String reveal(String stored) {
        if (stored.isEmpty()) return null;
        if (!stored.startsWith("enc(") || !stored.endsWith(")")) return stored;
        try {
            byte[] all = Base64.getDecoder().decode(stored.substring(4, stored.length() - 1));
            return new String(cipher(Cipher.DECRYPT_MODE, Arrays.copyOf(all, NONCE)).doFinal(all, NONCE, all.length - NONCE), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException | IOException | IllegalArgumentException e) {
            return null;
        }
    }
    private Cipher cipher(int mode, byte[] nonce) throws GeneralSecurityException, IOException {
        if (!Files.exists(key)) {
            if (mode == Cipher.DECRYPT_MODE) throw new NoSuchFileException(key.toString());
            byte[] fresh = new byte[16];
            new SecureRandom().nextBytes(fresh);
            Files.createDirectories(key.getParent());
            Path written = Files.createTempFile(key.getParent(), "databases", ".tmp");
            Files.write(written, fresh);
            Files.move(written, key);
            if (Files.getFileAttributeView(key, PosixFileAttributeView.class) != null) Files.setPosixFilePermissions(key, PosixFilePermissions.fromString("rw-------"));
        }
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode, new SecretKeySpec(Files.readAllBytes(key), "AES"), new GCMParameterSpec(128, nonce));
        return cipher;
    }
}
